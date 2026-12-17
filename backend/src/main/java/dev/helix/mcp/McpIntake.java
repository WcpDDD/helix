package dev.helix.mcp;

import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import dev.helix.auth.GitlabGitEnv;
import dev.helix.board.CurrentProject;
import dev.helix.board.GoalService;
import dev.helix.board.GoalService.GoalView;
import dev.helix.board.ProjectEntity;
import dev.helix.board.TaskCreateService;
import dev.helix.worker.AgentSessionService;
import dev.helix.worker.AgentSessionService.IssueAgentView;
import dev.helix.config.HelixProperties;
import dev.helix.gitlab.GitlabIssueClient;
import dev.helix.gitlab.GitlabIssueClient.CreatedIssue;
import dev.helix.gitlab.GitlabIssueClient.IssueHead;
import dev.helix.gitlab.GitlabIssueException;

import dev.helix.agentkit.MainAsks;

import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class McpIntake implements McpExchange.Calls {

	private final TaskCreateService tasks;

	private final GoalService goals;

	private final GitlabIssueClient gitlab;

	private final AgentSessionService sessions;

	private final CurrentProject projects;

	private final HelixProperties properties;

	private final MainAsks main;

	private final JsonMapper json = new JsonMapper();

	public McpIntake(TaskCreateService tasks, GoalService goals, GitlabIssueClient gitlab, AgentSessionService sessions,
			CurrentProject projects, HelixProperties properties, @Lazy MainAsks main) {
		this.tasks = tasks;
		this.goals = goals;
		this.gitlab = gitlab;
		this.sessions = sessions;
		this.projects = projects;
		this.properties = properties;
		this.main = main;
	}

	@Override
	public String askAgent(String text) {
		return json.writeValueAsString(main.ask(text));
	}

	@Override
	public String agentResult(String id) {
		return json.writeValueAsString(main.status(id));
	}

	public IssuePage issuePage(String state, Integer limit) {
		String wanted = state == null || state.isBlank() ? "opened" : state.strip();
		if (!wanted.equals("opened") && !wanted.equals("closed") && !wanted.equals("all")) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "state 只能是 opened、closed 或 all。");
		}
		int cap = limit == null ? 50 : limit;
		if (cap < 1 || cap > 100) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit 要是 1 到 100 的整数。");
		}
		ProjectEntity project = projects.resolve(null);
		List<IssueHead> heads;
		try {
			heads = gitlab.issues(token(), project.getGitHost(), project.getGitOwner(), project.getGitRepo());
		}
		catch (GitlabIssueException exception) {
			throw failed(exception);
		}
		List<IssueRow> issues = new java.util.ArrayList<>();
		for (IssueHead head : heads) {
			if (!"all".equals(wanted) && (head.state() == null || !head.state().equals(wanted))) {
				continue;
			}
			if (issues.size() >= cap) {
				break;
			}
			issues.add(new IssueRow(head.iid(), head.title() == null ? "" : head.title(),
					head.state() == null ? "" : head.state(), head.author() == null ? "" : head.author(),
					head.labels() == null ? List.of() : List.copyOf(head.labels()), issueUrl(project, head.iid())));
		}
		return new IssuePage(List.copyOf(issues));
	}

	public ScheduledGoal scheduled(int issue, String goal) {
		if (issue <= 0) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "issue 要是 GitLab issue 编号。");
		}
		String text = goal == null ? "" : goal.strip();
		if (text.isEmpty()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "goal 要写这一轮要达成的目标。");
		}
		ProjectEntity project = projects.resolve(null);
		GoalView view = goals.start(token(), project, issue, text);
		return new ScheduledGoal(issue, text, view.phase(), view.note() == null ? "" : view.note());
	}

	public CreatedProposal proposal(String kind, String title, Map<String, String> fields, String author) {
		return proposal(kind, title, fields, author, author);
	}

	public CreatedProposal proposal(String kind, String title, Map<String, String> fields, String author,
			String triggeredBy) {
		String normalized = kind(kind);
		ProjectEntity project = projects.resolve(null);
		CreatedIssue created = tasks.create(token(), project, title, normalized, fields == null ? Map.of() : fields,
				java.util.List.of(), true, author, triggeredBy);
		String url = created.webUrl() == null ? "" : created.webUrl();
		return new CreatedProposal(created.iid(), normalized, url);
	}

	@Override
	public String listIssues(String state, int limit) {
		return json.writeValueAsString(issuePage(state, limit));
	}

	@Override
	public String scheduleGoal(int issue, String goal) {
		ScheduledGoal done = scheduled(issue, goal);
		return "已给 #" + done.issue() + " 调度目标：" + done.goal() + "。\n当前：" + done.phase()
				+ (done.note().isBlank() ? "" : "，" + done.note());
	}

	public HitlView hitlView(int issue) {
		if (issue <= 0) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "issue 要是 GitLab issue 编号。");
		}
		ProjectEntity project = projects.resolve(null);
		GoalView view = goals.status(token(), project, issue);
		boolean waiting = "confirm".equals(view.phase());
		return new HitlView(issue, waiting, view.phase(), view.note() == null ? "" : view.note(),
				waiting ? ask(project, issue) : "", agents(project, issue));
	}

	public HitlAnswer hitlAnswer(int issue, String reply) {
		if (issue <= 0) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "issue 要是 GitLab issue 编号。");
		}
		String text = reply == null ? "" : reply.strip();
		if (text.isEmpty()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "reply 要写对这次确认的回复。");
		}
		ProjectEntity project = projects.resolve(null);
		GoalView current = goals.status(token(), project, issue);
		if (!"confirm".equals(current.phase())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "这个 issue 现在没有等人确认。");
		}
		GoalView view = goals.confirm(token(), project, issue, text);
		return new HitlAnswer(issue, text, view.phase(), view.note() == null ? "" : view.note());
	}

	@Override
	public String hitlStatus(int issue) {
		return json.writeValueAsString(hitlView(issue));
	}

	@Override
	public String hitlReply(int issue, String reply) {
		HitlAnswer done = hitlAnswer(issue, reply);
		return "已回复 #" + done.issue() + "：" + done.reply() + "。\n当前：" + done.phase()
				+ (done.note().isBlank() ? "" : "，" + done.note());
	}

	@Override
	public String submit(String kind, String title, Map<String, String> fields) {
		CreatedProposal created = proposal(kind, title, fields, "mcp");
		String lead = "feature".equals(created.kind()) ? "需求" : "缺陷";
		return "已创建" + lead + " #" + created.issue() + "，并交给 proposal 写方案。"
				+ (created.url().isBlank() ? "" : "\n" + created.url());
	}

	static String kind(String raw) {
		String value = raw == null ? "" : raw.strip();
		if ("feature".equals(value) || "需求".equals(value) || "requirement".equalsIgnoreCase(value)) {
			return "feature";
		}
		if ("bug".equalsIgnoreCase(value) || "缺陷".equals(value)) {
			return "bug";
		}
		throw new IllegalArgumentException("kind 只能是 feature（需求）或 bug（缺陷）。需求要填："
				+ String.join("、", ProposalFields.feature()) + "。缺陷要填：" + String.join("、", ProposalFields.bug()) + "。");
	}

	private String ask(ProjectEntity project, int issue) {
		try {
			IssueAgentView manager = manager(project, issue);
			if (manager == null) {
				return "";
			}
			JsonNode page = json.readTree(sessions.conversations(project.getId(), issue, manager.name(), null));
			long seq = -1;
			for (JsonNode message : page.path("messages")) {
				if ("assistant".equals(message.path("role").asText("")) && !message.path("preview").asText("").isBlank()) {
					seq = message.path("seq").asLong(-1);
				}
			}
			if (seq < 0) {
				return "";
			}
			JsonNode full = json.readTree(sessions.conversation(project.getId(), issue, manager.name(), seq));
			StringBuilder text = new StringBuilder();
			for (JsonNode part : full.path("parts")) {
				if (!"text".equals(part.path("kind").asText(""))) {
					continue;
				}
				String line = part.path("text").asText("").strip();
				if (line.isEmpty()) {
					continue;
				}
				if (!text.isEmpty()) {
					text.append('\n');
				}
				text.append(line);
			}
			return text.toString();
		}
		catch (RuntimeException exception) {
			return "";
		}
	}

	private List<HitlAgent> agents(ProjectEntity project, int issue) {
		try {
			List<HitlAgent> listed = new java.util.ArrayList<>();
			for (IssueAgentView seat : sessions.roster(project.getId(), issue, "")) {
				listed.add(new HitlAgent(seat.name(), seat.tag(), seat.assigned(), seat.alive()));
			}
			return List.copyOf(listed);
		}
		catch (RuntimeException exception) {
			return List.of();
		}
	}

	private IssueAgentView manager(ProjectEntity project, int issue) {
		for (IssueAgentView seat : sessions.roster(project.getId(), issue, "")) {
			if ("manager".equals(seat.tag()) && seat.assigned()) {
				return seat;
			}
		}
		return null;
	}

	private static String issueUrl(ProjectEntity project, int number) {
		String host = project.getGitHost() == null ? "" : project.getGitHost().strip();
		while (host.endsWith("/")) {
			host = host.substring(0, host.length() - 1);
		}
		if (!host.startsWith("http://") && !host.startsWith("https://")) {
			host = "https://" + host;
		}
		return host + "/" + project.getGitOwner() + "/" + project.getGitRepo() + "/-/issues/" + number;
	}

	private static ResponseStatusException failed(GitlabIssueException exception) {
		int status = exception.status();
		if (status == 401 || status == 403) {
			return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "GitLab 身份无效。");
		}
		return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "issue 列表没有读到。");
	}

	private String token() {
		String configured = GitlabGitEnv.offline(properties, null);
		if (configured.isBlank()) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "没有配置内部的 GitLab 令牌。");
		}
		return configured;
	}

	public record IssuePage(List<IssueRow> issues) {
	}

	public record IssueRow(int issue, String title, String state, String author, List<String> labels, String url) {
	}

	public record ScheduledGoal(int issue, String goal, String phase, String note) {
	}

	public record CreatedProposal(int issue, String kind, String url) {
	}

	public record HitlView(int issue, boolean hitl, String phase, String note, String ask, List<HitlAgent> agents) {
	}

	public record HitlAgent(String name, String tag, boolean assigned, boolean alive) {
	}

	public record HitlAnswer(int issue, String reply, String phase, String note) {
	}

}
