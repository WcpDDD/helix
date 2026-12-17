package dev.helix.board;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import dev.helix.gitlab.GitlabIssueClient;
import dev.helix.gitlab.GitlabIssueException;
import dev.helix.gitlab.IssueStatusText;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class TaskStatusService {

	private final IssueRepository issues;

	private final ProjectRepository projects;

	private final GitlabIssueClient gitlab;

	private final WorkspaceBoard boards;

	private final ReleasePlanStore releases;

	private final IssueListCache issueLists;

	private final SpecArchive specArchive;

	public TaskStatusService(IssueRepository issues, ProjectRepository projects, GitlabIssueClient gitlab,
			WorkspaceBoard boards, ReleasePlanStore releases, IssueListCache issueLists, SpecArchive specArchive) {
		this.issues = issues;
		this.projects = projects;
		this.gitlab = gitlab;
		this.boards = boards;
		this.releases = releases;
		this.issueLists = issueLists;
		this.specArchive = specArchive;
	}

	@Transactional
	public void align(String accessToken) {
		try {
			Map<ProjectEntity, List<IssueEntity>> mains = mainsByProject();
			for (Map.Entry<ProjectEntity, List<IssueEntity>> entry : mains.entrySet()) {
				ProjectEntity project = entry.getKey();
				List<IssueEntity> group = entry.getValue();
				List<Integer> numbers = group.stream().map(IssueEntity::getGitIssueNumber).toList();
				Map<Integer, GitlabIssueClient.IssueHead> remote = gitlab.heads(accessToken, project.getGitHost(),
						project.getGitOwner(), project.getGitRepo(), numbers);
				for (IssueEntity main : group) {
					GitlabIssueClient.IssueHead head = remote.get(main.getGitIssueNumber());
					if (head == null) {
						continue;
					}
					adoptIfDeclared(main, head);
				}
			}
		}
		catch (GitlabIssueException exception) {
			// 读不到主 issue 时保留库里的副本，下次再对齐。
		}
	}

	@Transactional
	public Transition transition(String accessToken, long projectId, int number, String requested, String releaseOn,
			List<String> owners, String triggeredBy) {
		if (!IssueStatusText.STATUSES.contains(requested)) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		}
		LocalDate release = "待上线池".equals(requested) ? releaseDate(releaseOn) : null;
		if (boards.current(projectId).isChild(number)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		ProjectEntity project = projects.findById(projectId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		if (release != null) {
			releases.save(project, number, release, triggeredBy);
		}
		List<String> people = people(owners, false);
		if (people != null) {
			String creator = boards.current(projectId).authorOf(number);
			boards.record(project, number, creator.isBlank() ? cachedAuthor(projectId, number) : null, people,
					triggeredBy);
		}
		if ("已上线".equals(requested)) {
			specArchive.publish(project, number, triggeredBy);
		}
		GitlabIssueClient.IssueDetail detail = load(accessToken, project, number);
		String current = detail.description() == null ? "" : detail.description();
		String declared = IssueStatusText.stageOf(current);
		String stage = IssueStatusText.stageFor(requested, declared == null ? "" : declared);
		String next = IssueStatusText.withStatus(current, requested, stage);
		String label = IssueStatusText.labelFor(requested);
		List<String> remove = IssueStatusText.statusLabelsToRemove(detail.labels(), label);
		boolean close = "已关闭".equals(requested) || "已驳回".equals(requested) || "已上线".equals(requested);
		try {
			gitlab.writeStatus(accessToken, project.getGitHost(), project.getGitOwner(), project.getGitRepo(), number,
					next, label, remove, close);
		}
		catch (GitlabIssueException exception) {
			if (exception.status() == 401 || exception.status() == 403) {
				throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
			}
			return followIssue(accessToken, project, number);
		}
		issues.findInProject(projectId, number).ifPresent(main -> adopt(main, requested, stage));
		issueLists.revise(projectId, number, next, labelsAfter(detail.labels(), label, remove), close);
		return new Transition(requested, stage, true, release == null ? null : release.toString());
	}

	public Transition markShipped(String accessToken, long projectId, int number) {
		if (boards.current(projectId).isChild(number)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		ProjectEntity project = projects.findById(projectId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		String requested = "已上线";
		String stage = "上线";
		GitlabIssueClient.IssueDetail detail = load(accessToken, project, number);
		String current = detail.description() == null ? "" : detail.description();
		String next = IssueStatusText.withStatus(current, requested, stage);
		List<String> remove = IssueStatusText.statusLabelsToRemove(detail.labels(), null);
		try {
			gitlab.writeStatus(accessToken, project.getGitHost(), project.getGitOwner(), project.getGitRepo(), number,
					next, null, remove, true);
		}
		catch (GitlabIssueException exception) {
			if (exception.status() == 401 || exception.status() == 403) {
				throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
			}
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "没有标成已上线。");
		}
		issues.findInProject(projectId, number).ifPresent(main -> adopt(main, requested, stage));
		issueLists.revise(projectId, number, next, labelsAfter(detail.labels(), null, remove), true);
		return new Transition(requested, stage, true, null);
	}

	public String schedule(long projectId, int number, String releaseOn, String triggeredBy) {
		LocalDate release = releaseDate(releaseOn);
		if (boards.current(projectId).isChild(number)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		ProjectEntity project = projects.findById(projectId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		releases.save(project, number, release, triggeredBy);
		return release.toString();
	}

	private Transition followIssue(String accessToken, ProjectEntity project, int number) {
		GitlabIssueClient.IssueDetail detail = load(accessToken, project, number);
		String description = detail.description() == null ? "" : detail.description();
		String issueStatus = IssueStatusText.from(detail.labels(), null, description);
		if (issueStatus == null) {
			return new Transition("提案中", "提案", false, null);
		}
		String stage = IssueStatusText.stageMatching(description, issueStatus, "");
		return new Transition(issueStatus, stage, false, null);
	}

	private String cachedAuthor(long projectId, int number) {
		List<GitlabIssueClient.IssueHead> heads = issueLists.get(projectId);
		if (heads == null) {
			return "";
		}
		for (GitlabIssueClient.IssueHead head : heads) {
			if (head.iid() == number && head.author() != null && !head.author().isBlank()) {
				return head.author();
			}
		}
		return "";
	}

	public List<String> assignOwners(String accessToken, long projectId, int number, List<String> owners,
			String triggeredBy) {
		List<String> people = people(owners, true);
		if (boards.current(projectId).isChild(number)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		ProjectEntity project = projects.findById(projectId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		String creator = boards.current(projectId).authorOf(number);
		boards.record(project, number, creator.isBlank() ? cachedAuthor(projectId, number) : null, people, triggeredBy);
		return people;
	}

	private static List<String> people(List<String> raw, boolean allowEmpty) {
		if (raw == null) {
			if (allowEmpty) {
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "要给出负责人。");
			}
			return null;
		}
		List<String> names = new ArrayList<>();
		for (String item : raw) {
			if (item == null) {
				continue;
			}
			String name = item.strip();
			if (name.isEmpty() || name.indexOf('\n') >= 0 || name.indexOf('\r') >= 0) {
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "负责人名字不对。");
			}
			if (!names.contains(name)) {
				names.add(name);
			}
		}
		if (names.isEmpty() && !allowEmpty) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "要选负责人。");
		}
		return names;
	}

	private static LocalDate releaseDate(String raw) {
		if (raw == null || !raw.matches("\\d{4}-\\d{2}-\\d{2}")) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "进入待上线池需要发布日期。");
		}
		try {
			return LocalDate.parse(raw);
		}
		catch (DateTimeParseException exception) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "发布日期不对。");
		}
	}

	private static List<String> labelsAfter(List<String> current, String add, List<String> remove) {
		LinkedHashSet<String> labels = new LinkedHashSet<>();
		if (current != null) {
			labels.addAll(current);
		}
		if (remove != null) {
			labels.removeAll(remove);
		}
		if (add != null && !add.isBlank()) {
			labels.add(add);
		}
		return List.copyOf(labels);
	}

	private void adoptIfDeclared(IssueEntity main, GitlabIssueClient.IssueHead head) {
		String description = head.description() == null ? "" : head.description();
		String issueStatus = IssueStatusText.from(head.labels(), head.state(), description);
		if (issueStatus == null) {
			return;
		}
		String stage = IssueStatusText.stageMatching(description, issueStatus, main.getTask().getRollupStage());
		if (issueStatus.equals(main.getStatus()) && stage.equals(main.getStage())
				&& issueStatus.equals(main.getTask().getRollupStatus()) && stage.equals(main.getTask().getRollupStage())) {
			return;
		}
		adopt(main, issueStatus, stage);
	}

	private void adopt(IssueEntity main, String status, String stage) {
		main.adoptStatus(status, stage);
		main.getTask().adopt(status, stage);
	}

	private Map<ProjectEntity, List<IssueEntity>> mainsByProject() {
		Map<ProjectEntity, List<IssueEntity>> mains = new LinkedHashMap<>();
		for (IssueEntity issue : issues.findAll()) {
			if (boards.current(issue.getProject().getId()).isChild(issue.getGitIssueNumber())) {
				continue;
			}
			mains.computeIfAbsent(issue.getProject(), ignored -> new ArrayList<>()).add(issue);
		}
		return mains;
	}

	private GitlabIssueClient.IssueDetail load(String accessToken, ProjectEntity project, int number) {
		try {
			GitlabIssueClient.IssueDetail detail = gitlab.detail(accessToken, project.getGitHost(), project.getGitOwner(),
					project.getGitRepo(), number);
			if (detail == null) {
				return new GitlabIssueClient.IssueDetail("", List.of());
			}
			return detail;
		}
		catch (GitlabIssueException exception) {
			if (exception.status() == 401 || exception.status() == 403) {
				throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
			}
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
		}
	}

	public record Transition(String status, String stage, boolean synced, String releaseOn) {
	}

}
