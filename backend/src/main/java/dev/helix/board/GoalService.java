package dev.helix.board;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import dev.helix.agentkit.HomeObjectStore;
import dev.helix.gitlab.GitlabIssueClient;
import dev.helix.worker.AgentPresence;
import dev.helix.gitlab.GitlabIssueClient.OpenedIssue;
import dev.helix.gitlab.GitlabIssueException;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class GoalService {

	private final GitlabIssueClient gitlab;

	private final ManagerAnalysis managers;

	private final MockRuntime runtime;

	private final AgentPresence presence;

	private final HomeObjectStore objects;

	public GoalService(GitlabIssueClient gitlab, ManagerAnalysis managers, MockRuntime runtime, AgentPresence presence,
			HomeObjectStore objects) {
		this.gitlab = gitlab;
		this.managers = managers;
		this.runtime = runtime;
		this.presence = presence;
		this.objects = objects;
	}

	public GoalView start(String token, ProjectEntity project, int iid, String goal) {
		String text = goal == null || goal.isBlank() ? "做到测试通过" : goal.strip();
		try {
			gitlab.addLabel(token, project.getGitHost(), project.getGitOwner(), project.getGitRepo(), iid, ProposalDraft.AI);
			managers.analyze(token, project, iid, withManaged(token, project, iid), text);
		}
		catch (GitlabIssueException exception) {
			throw failed(exception);
		}
		return view(token, project, iid);
	}

	public GoalView status(String token, ProjectEntity project, int iid) {
		return view(token, project, iid);
	}

	public void stop(String token, ProjectEntity project, int iid) {
		try {
			gitlab.removeLabel(token, project.getGitHost(), project.getGitOwner(), project.getGitRepo(), iid, ProposalDraft.AI);
		}
		catch (GitlabIssueException exception) {
			throw failed(exception);
		}
	}

	public GoalView confirm(String token, ProjectEntity project, int iid, String decision) {
		return confirm(token, project, iid, decision, List.of());
	}

	public GoalView confirm(String token, ProjectEntity project, int iid, String decision, List<AttachedFile> files) {
		String text = decision == null || decision.isBlank() ? "人已确认，继续。" : decision.strip();
		List<AttachedFile> attached = accept(files);
		try {
			gitlab.removeLabel(token, project.getGitHost(), project.getGitOwner(), project.getGitRepo(), iid, ProposalDraft.HITL);
			gitlab.addLabel(token, project.getGitHost(), project.getGitOwner(), project.getGitRepo(), iid, ProposalDraft.AI);
		}
		catch (GitlabIssueException exception) {
			throw failed(exception);
		}
		List<String> labels = new ArrayList<>(labels(token, project, iid));
		labels.remove(ProposalDraft.HITL);
		if (!labels.contains(ProposalDraft.AI)) {
			labels.add(ProposalDraft.AI);
		}
		managers.analyze(token, project, iid, labels, "人已确认：" + text, attached);
		return view(token, project, iid);
	}

	private List<AttachedFile> accept(List<AttachedFile> files) {
		if (files == null || files.isEmpty()) {
			return List.of();
		}
		List<AttachedFile> accepted = new ArrayList<>();
		for (AttachedFile file : files) {
			if (file == null || file.path() == null || file.path().isBlank()) {
				continue;
			}
			String path = objects == null ? file.path().strip() : objects.requireOwned(file.path());
			String name = file.name() == null || file.name().isBlank() ? "附件" : file.name().strip();
			accepted.add(new AttachedFile(path, name));
		}
		return List.copyOf(accepted);
	}

	public GoalView release(String token, ProjectEntity project, int iid) {
		try {
			gitlab.removeLabel(token, project.getGitHost(), project.getGitOwner(), project.getGitRepo(), iid, ProposalDraft.HITL);
		}
		catch (GitlabIssueException exception) {
			throw failed(exception);
		}
		return view(token, project, iid);
	}

	private GoalView view(String token, ProjectEntity project, int iid) {
		List<String> labels = labels(token, project, iid);
		// 只有打了托管/人机标签才算进入目标模式。单独点开某个 agent 跑一轮不算委托，
		// 否则前端会把进度页当成已开启，挡掉「委托开发」。
		if (!labels.contains(ProposalDraft.AI) && !labels.contains(ProposalDraft.HITL)) {
			return new GoalView("idle", "");
		}
		if (labels.contains(ProposalDraft.HITL)) {
			return new GoalView("confirm", "交给你确认。");
		}
		Optional<AgentPresence.Run> live = presence.running(iid);
		if (live.isPresent()) {
			return new GoalView("turn", "有 agent 正在做。");
		}
		if (project.getId() != null) {
			Optional<MockRuntime.Lease> busy = runtime.running(project.getId(), iid);
			if (busy.isPresent()) {
				return new GoalView("turn", busy.get().tag() + " 正在做。");
			}
		}
		return new GoalView("turn", "manager 正在看 issue 和 MR，决定下一步派谁。");
	}

	private List<String> withManaged(String token, ProjectEntity project, int iid) {
		List<String> labels = new ArrayList<>(labels(token, project, iid));
		if (!labels.contains(ProposalDraft.AI)) {
			labels.add(ProposalDraft.AI);
		}
		return labels;
	}

	private List<String> labels(String token, ProjectEntity project, int iid) {
		try {
			for (OpenedIssue issue : gitlab.opened(token, project.getGitHost(), project.getGitOwner(), project.getGitRepo())) {
				if (issue.iid() == iid) {
					return issue.labels() == null ? List.of() : issue.labels();
				}
			}
		}
		catch (GitlabIssueException exception) {
			return List.of();
		}
		return List.of();
	}

	private static ResponseStatusException failed(GitlabIssueException exception) {
		int status = exception.status();
		if (status == 401 || status == 403) {
			return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "GitLab 身份无效。");
		}
		if (status == 404) {
			return new ResponseStatusException(HttpStatus.NOT_FOUND, "没有这个 issue。");
		}
		return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "GitLab 没有接受这次调度。");
	}

	public record GoalView(String phase, String note) {
	}

	public record AttachedFile(String path, String name) {
	}

}
