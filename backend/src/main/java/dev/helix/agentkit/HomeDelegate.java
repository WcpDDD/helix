package dev.helix.agentkit;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import dev.helix.board.AgentEntity;
import dev.helix.board.AgentRepository;
import dev.helix.board.AgentSkillEntity;
import dev.helix.board.ProjectEntity;
import dev.helix.board.ProjectRepository;
import dev.helix.mcp.McpIntake;
import dev.helix.mcp.McpIntake.CreatedProposal;
import dev.helix.mcp.McpIntake.HitlView;
import dev.helix.mcp.McpIntake.IssuePage;
import dev.helix.mcp.McpIntake.IssueRow;
import dev.helix.wecom.WecomContext;
import dev.helix.work.ProjectWorkspaces;

import io.agentkit.api.env.Workspace;
import io.agentkit.api.tools.Tool;
import io.agentkit.api.tools.ToolParam;
import io.agentkit.execution.tools.AnnotatedToolFacade;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public class HomeDelegate {

	private static final String DESK = "服务台";

	private final AgentRepository agents;

	private final ProjectRepository projects;

	private final ProjectWorkspaces workspaces;

	private final AgentKitRuntime hands;

	private final McpIntake helix;

	private final WecomContext archive;

	private final JsonMapper json = new JsonMapper();

	private final ConcurrentHashMap<String, Set<String>> permitted = new ConcurrentHashMap<>();

	private final ConcurrentHashMap<String, Map<String, String>> variables = new ConcurrentHashMap<>();

	private final ConcurrentHashMap<String, String> callers = new ConcurrentHashMap<>();

	private final ConcurrentHashMap<String, List<URI>> attached = new ConcurrentHashMap<>();

	public HomeDelegate(AgentRepository agents, ProjectRepository projects, ProjectWorkspaces workspaces, AgentKitRuntime hands,
			McpIntake helix, WecomContext archive) {
		this.agents = agents;
		this.projects = projects;
		this.workspaces = workspaces;
		this.hands = hands;
		this.helix = helix;
		this.archive = archive;
	}

	public AnnotatedToolFacade tools() {
		return AnnotatedToolFacade.from(this);
	}

	public void permit(Path workspace, List<String> names) {
		if (workspace == null) {
			return;
		}
		permitted.put(workspace.toAbsolutePath().normalize().toString(), Set.copyOf(names));
	}

	public void variables(Path workspace, Map<String, String> env) {
		if (workspace == null) {
			return;
		}
		variables.put(workspace.toAbsolutePath().normalize().toString(), env == null ? Map.of() : Map.copyOf(env));
	}

	/** 这轮随消息带上的附件，优先于模型另填的 uri。 */
	public void bind(Path workspace, List<URI> files) {
		if (workspace == null) {
			return;
		}
		String key = workspace.toAbsolutePath().normalize().toString();
		if (files == null || files.isEmpty()) {
			attached.remove(key);
			return;
		}
		attached.put(key, List.copyOf(files));
	}

	public void caller(Path workspace, String userId) {
		if (workspace == null) {
			return;
		}
		String id = userId == null ? "" : userId.strip();
		if (!id.isEmpty()) {
			callers.put(workspace.toAbsolutePath().normalize().toString(), id);
		}
	}

	@Tool(name = "wecom_archive", description = "查企微会话存档。群的桶是 room: 加群 id。每条结果带发送人身份、time 和 seq。"
			+ "查窗口之前的更早消息：beforeTime 和 beforeSeq 填已知最早一条的坐标。查某个坐标之后：afterTime 和 afterSeq。"
			+ "sender 是发送人的企微 id，text 是内容里的词，不需要就留空。limit 是条数，1 到 30，不写是 5。")
	public String archive(Workspace workspace, @ToolParam(description = "桶，群是 room:群id") String bucket,
			@ToolParam(description = "只查这个 time 毫秒之前，和 beforeSeq 一起用。不写是 0", required = false) String beforeTime,
			@ToolParam(description = "和 beforeTime 一起的 seq。不写是 0", required = false) String beforeSeq,
			@ToolParam(description = "只查这个 time 毫秒之后，和 afterSeq 一起用。不写是 0", required = false) String afterTime,
			@ToolParam(description = "和 afterTime 一起的 seq。不写是 0", required = false) String afterSeq,
			@ToolParam(description = "只看这个发送人的企微 id，不写就是所有人", required = false) String sender,
			@ToolParam(description = "内容里要包含的文字，不写就是不筛", required = false) String text,
			@ToolParam(description = "条数，1 到 30，不写是 5", required = false) String limit) {
		if (archive == null) {
			return "会话存档还没接上。";
		}
		return archive.query(bucket, number(afterTime), number(afterSeq), number(beforeTime), number(beforeSeq), sender, text,
				(int) number(limit));
	}

	private static long number(String raw) {
		if (raw == null || raw.isBlank()) {
			return 0;
		}
		try {
			return Long.parseLong(raw.strip());
		}
		catch (NumberFormatException exception) {
			return 0;
		}
	}

	@Tool(name = "delegate", description = "把任务交给当前项目里的一个 agent，并返回它的结果。这个 agent 看不到当前对话，也没有 wecom_archive，context 要带上它需要的前情，包括企微群里的原文、谁说的、哪个群。消息里带的附件会跟着一起传过去，这轮带了附件就不用填 uri。")
	public String delegate(Workspace workspace, @ToolParam(description = "agent 的名字，必须来自可用名单") String agent,
			@ToolParam(description = "交给这个 agent 的任务") String task,
			@ToolParam(description = "这个 agent 没有之前的对话。写上完成任务需要的前情：用户原话、已经做过的事、失败原因、关键结果。") String context,
			@ToolParam(description = "用户附件的 URI，没有就留空", required = false) String uri) {
		String wanted = agent == null ? "" : agent.strip();
		String brief = task == null ? "" : task.strip();
		if (wanted.isEmpty()) {
			return "要指定 agent 的名字。";
		}
		if (brief.isEmpty()) {
			return "要写清交给它的任务。";
		}
		ProjectEntity project = project(workspace);
		if (project == null) {
			return "没有对上当前项目。";
		}
		Set<String> allowed = permitted.get(Path.of(workspace.root()).toAbsolutePath().normalize().toString());
		AgentEntity match = null;
		List<String> names = new ArrayList<>();
		for (AgentEntity candidate : agents.findWithSkills(project.getId())) {
			if (!"global".equals(candidate.getScope())) {
				continue;
			}
			if (allowed != null && !allowed.contains(candidate.getName())) {
				continue;
			}
			names.add(candidate.getName());
			if (candidate.getName().equals(wanted)) {
				match = candidate;
			}
		}
		if (match == null) {
			return names.isEmpty() ? "当前项目还没有 agent。" : "没有这个 agent。可用的是：" + String.join("、", names);
		}
		String prompt = match.getBody() == null || match.getBody().isBlank() ? "你是" + match.getName() + "。" : match.getBody();
		List<String> skills = new ArrayList<>();
		for (AgentSkillEntity skill : match.getSkills()) {
			if (skill.getSkillPath() != null && !skill.getSkillPath().isBlank()) {
				skills.add(skill.getSkillPath());
			}
		}
		List<URI> files;
		try {
			files = filesFor(attached.get(key(workspace)), uri);
		}
		catch (IllegalArgumentException exception) {
			return "附件地址不对。";
		}
		try {
			String key = Path.of(workspace.root()).toAbsolutePath().normalize().toString();
			Map<String, String> env = variables.getOrDefault(key, Map.of());
			String caller = callers.getOrDefault(key, "home");
			AgentKitRuntime.RunResult result = hands.execute(prompt, caller, handed(brief, context), Path.of(workspace.root()), env, skills, files);
			if (result.text() != null && !result.text().isBlank()) {
				return result.text();
			}
			if (result.failure() != null && !result.failure().isBlank()) {
				return "没有完成。";
			}
			return "没有得出结果。";
		}
		catch (RuntimeException exception) {
			return "没有完成。";
		}
	}

	public static List<URI> filesFor(List<URI> attached, String uri) {
		if (attached != null && !attached.isEmpty()) {
			return List.copyOf(attached);
		}
		if (uri == null || uri.isBlank()) {
			return List.of();
		}
		return List.of(URI.create(uri.strip()));
	}

	private static String handed(String task, String context) {
		String prior = context == null ? "" : context.strip();
		if (prior.isEmpty()) {
			return task;
		}
		return "上下文：\n" + prior + "\n\n任务：\n" + task;
	}

	@Tool(name = "submit_proposal", description = "在 Helix 创建一个需求或缺陷任务，建好就交给 proposal agent 写详细方案。"
			+ "kind 只能是 feature（需求）或 bug（缺陷）。title 用一句话概括。"
			+ "fields_json 是 JSON 对象：feature 的键是 背景、核心用户故事、业务交互流程、做什么、怎么做、预期效果、交互边界；"
			+ "bug 的键是 复现步骤、期望行为、实际行为、环境、影响面。键用这些中文名，值写具体内容，不能空。")
	public String submit(Workspace workspace,
			@ToolParam(description = "feature 是需求，bug 是缺陷") String kind,
			@ToolParam(description = "任务标题，一句话") String title,
			@ToolParam(description = "字段 JSON 对象，键用中文字段名，值不能空") String fieldsJson) {
		ProjectEntity project = project(workspace);
		if (project == null) {
			return "没有对上当前项目。";
		}
		Map<String, String> fields = new LinkedHashMap<>();
		if (fieldsJson != null && !fieldsJson.isBlank()) {
			try {
				JsonNode node = json.readTree(fieldsJson);
				if (!node.isObject()) {
					return "fields_json 要是 JSON 对象。";
				}
				for (Map.Entry<String, JsonNode> field : node.properties()) {
					fields.put(field.getKey(), field.getValue().asText(""));
				}
			}
			catch (RuntimeException exception) {
				return "fields_json 解析不开：" + readable(exception);
			}
		}
		String caller = callers.get(key(workspace));
		String author = caller == null || caller.isBlank() ? DESK : caller;
		try {
			CreatedProposal created = helix.proposal(kind, title, fields, author, DESK + ":" + author);
			StringBuilder text = new StringBuilder();
			text.append("已创建 #").append(created.issue()).append("（").append(created.kind()).append("），交给 proposal 写详细方案。");
			if (!created.url().isBlank()) {
				text.append("\n").append(created.url());
			}
			return text.toString();
		}
		catch (IllegalArgumentException exception) {
			return exception.getMessage() == null ? "没有建成。" : exception.getMessage();
		}
		catch (ResponseStatusException exception) {
			return reason(exception, "没有建成。");
		}
	}

	@Tool(name = "list_project_issues", description = "列出当前项目的任务，返回每条的编号、标题、状态和标签。"
			+ "state 不写是 opened（打开的），也可以是 closed 或 all。limit 是返回条数，1 到 100，不写是 50。")
	public String list(Workspace workspace,
			@ToolParam(description = "opened、closed 或 all，不写就是 opened", required = false) String state,
			@ToolParam(description = "返回条数 1 到 100，不写是 50", required = false) String limit) {
		ProjectEntity project = project(workspace);
		if (project == null) {
			return "没有对上当前项目。";
		}
		Integer cap = null;
		if (limit != null && !limit.isBlank()) {
			try {
				cap = Integer.valueOf(limit.strip());
			}
			catch (NumberFormatException exception) {
				return "limit 要是 1 到 100 的整数。";
			}
		}
		try {
			IssuePage page = helix.issuePage(state, cap);
			if (page.issues().isEmpty()) {
				return "没有查到任务。";
			}
			StringBuilder text = new StringBuilder();
			for (IssueRow row : page.issues()) {
				text.append('#').append(row.issue()).append(" [").append(row.state()).append("] ").append(row.title());
				if (!row.labels().isEmpty()) {
					text.append("（").append(String.join("、", row.labels())).append("）");
				}
				text.append('\n');
			}
			return text.toString().stripTrailing();
		}
		catch (ResponseStatusException exception) {
			return reason(exception, "没有查到。");
		}
	}

	@Tool(name = "issue_progress", description = "查一个任务编号的当前进度：处在什么阶段、有没有在等人确认、"
			+ "等确认时 manager 提的问题是什么、当前在位的 agent 有哪些。")
	public String progress(Workspace workspace,
			@ToolParam(description = "任务编号，如 240") String issue) {
		ProjectEntity project = project(workspace);
		if (project == null) {
			return "没有对上当前项目。";
		}
		int number;
		try {
			number = Integer.parseInt(issue == null ? "" : issue.strip());
		}
		catch (NumberFormatException exception) {
			return "任务编号要是整数。";
		}
		try {
			HitlView view = helix.hitlView(number);
			StringBuilder text = new StringBuilder();
			text.append("任务 #").append(number).append(" 当前阶段：").append(view.phase()).append("。");
			if (view.note() != null && !view.note().isBlank()) {
				text.append(view.note());
			}
			text.append('\n');
			if (view.hitl()) {
				text.append("正在等人确认。manager 提的问题：\n").append(view.ask().isBlank() ? "（没有取到提问内容）" : view.ask())
						.append('\n');
				text.append("确认后会交给 manager 继续。");
			}
			else {
				text.append("没有在等人确认。");
			}
			if (!view.agents().isEmpty()) {
				text.append("\n在位的 agent：");
				for (var seat : view.agents()) {
					text.append(seat.name())
							.append(seat.tag() == null || seat.tag().isBlank() ? "" : "（" + seat.tag() + "）")
							.append(seat.assigned() ? "" : "（未在位）").append('、');
				}
				text.setLength(text.length() - 1);
			}
			return text.toString();
		}
		catch (ResponseStatusException exception) {
			return reason(exception, "没有查到。");
		}
	}

	@Tool(name = "hitl_reply", description = "回复一个正在等人确认的任务，把人的决定交给 manager 继续。"
			+ "只对处于「等人确认」的任务有效。reply 写人对这次确认的决定，不能空。")
	public String reply(Workspace workspace,
			@ToolParam(description = "任务编号，如 240") String issue,
			@ToolParam(description = "人对这次确认的决定") String reply) {
		ProjectEntity project = project(workspace);
		if (project == null) {
			return "没有对上当前项目。";
		}
		int number;
		try {
			number = Integer.parseInt(issue == null ? "" : issue.strip());
		}
		catch (NumberFormatException exception) {
			return "任务编号要是整数。";
		}
		String text = reply == null ? "" : reply.strip();
		if (text.isEmpty()) {
			return "reply 要写对这次确认的回复。";
		}
		try {
			helix.hitlAnswer(number, text);
			return "已回复 #" + number + "：" + text;
		}
		catch (ResponseStatusException exception) {
			return reason(exception, "没有回复成。");
		}
	}

	private static String key(Workspace workspace) {
		return workspace == null || workspace.root() == null ? "" : Path.of(workspace.root()).toAbsolutePath().normalize().toString();
	}

	private static String reason(ResponseStatusException exception, String fallback) {
		String message = exception.getReason();
		return message == null || message.isBlank() ? fallback : message;
	}

	private static String readable(RuntimeException exception) {
		String message = exception.getMessage();
		return message == null || message.isBlank() ? "出错了。" : message;
	}

	private ProjectEntity project(Workspace workspace) {
		if (workspace == null || workspace.root() == null || workspace.root().isBlank()) {
			return null;
		}
		Path root = Path.of(workspace.root()).toAbsolutePath().normalize();
		for (ProjectEntity project : projects.findAll()) {
			Path opened = workspaces.opened(project);
			if (opened != null && opened.toAbsolutePath().normalize().equals(root)) {
				return project;
			}
		}
		return null;
	}

}
