package dev.helix.worker;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import dev.helix.board.BoardFile;

/** 编辑器对话开始前拉这张 issue 的原文，放进系统上下文。 */
final class DeskIssue {

	private static final int DESCRIPTION = 12000;

	private static final int COMMENT = 2000;

	private static final int COMMENTS = 30;

	private static final JsonMapper JSON = new JsonMapper();

	private DeskIssue() {
	}

	static String load(String server, String workerId, int issue) {
		return load(server, workerId, issue, null);
	}

	static String load(String server, String workerId, int issue, Path workspace) {
		if (issue <= 0) {
			return "";
		}
		String raw = server == null || server.isBlank() ? "" : get(WorkerProcess.deskOrigin(server)
				+ "/api/workers/" + (workerId == null || workerId.isBlank() ? "worker-local" : workerId.strip())
				+ "/issues/" + issue, null);
		String fromServer = present(raw);
		if (!fromServer.isBlank() && !fromServer.contains("描述：\n没有")) {
			return withWorkspace(withTitle(fromServer, raw, workspace, issue), workspace, issue);
		}
		String fromGit = gitlab(workspace, issue);
		String text = fromGit.isBlank() ? fromServer : fromGit;
		if (text.isBlank() || text.contains("描述：\n没有")) {
			String local = workspaceFacts(workspace, issue);
			if (!local.isBlank()) {
				text = local;
			}
		}
		return withWorkspace(text, workspace, issue);
	}

	private static String withTitle(String snapshot, String raw, Path workspace, int issue) {
		if (snapshot == null || !snapshot.contains("标题：没有")) {
			return snapshot;
		}
		String title = "";
		try {
			title = JSON.readTree(raw).path("title").asString("");
		}
		catch (RuntimeException exception) {
			title = "";
		}
		if (title.isBlank()) {
			title = gitlabTitle(workspace, issue);
		}
		if (title.isBlank()) {
			return snapshot;
		}
		return snapshot.replaceFirst("标题：没有",
				java.util.regex.Matcher.quoteReplacement("标题：" + title.strip()));
	}

	private static String gitlabTitle(Path workspace, int issue) {
		if (workspace == null) {
			return "";
		}
		String remote = remote(workspace);
		String token = token();
		int slash = remote.indexOf('/');
		if (remote.isBlank() || token.isBlank() || slash <= 0) {
			return "";
		}
		String origin = "https://" + remote.substring(0, slash);
		String project = URLEncoder.encode(remote.substring(slash + 1), StandardCharsets.UTF_8);
		String body = get(origin + "/api/v4/projects/" + project + "/issues/" + issue, token);
		if (body.isBlank()) {
			return "";
		}
		try {
			return JSON.readTree(body).path("title").asString("");
		}
		catch (RuntimeException exception) {
			return "";
		}
	}

	private static String workspaceFacts(Path workspace, int issue) {
		if (workspace == null || !Files.isDirectory(workspace)) {
			return "";
		}
		StringBuilder text = new StringBuilder();
		boolean found = false;
		for (String name : List.of("issue" + issue + "_description.md", "issue" + issue + "_description_final.md")) {
			Path file = workspace.resolve(name);
			if (!Files.isRegularFile(file)) {
				continue;
			}
			try {
				String body = Files.readString(file).strip();
				if (body.isBlank()) {
					continue;
				}
				if (body.length() > DESCRIPTION) {
					body = body.substring(0, DESCRIPTION) + "\n…后面还有，文件里是全文。";
				}
				if (!found) {
					text.append("接口这一轮没有读到 issue #").append(issue)
							.append(" 的原文。下面是这张 issue 留在工作区里的材料。\n");
					found = true;
				}
				text.append('\n').append(name).append("：\n").append(body).append('\n');
			}
			catch (Exception exception) {
				// 读不到就跳过这一份，其它材料还在。
			}
		}
		if (!found) {
			return "";
		}
		text.append("\ndebugEnv：").append(debugEnv(workspace, issue).isBlank() ? "没有" : debugEnv(workspace, issue))
				.append('\n');
		Path environment = workspace.resolve("ENVIRONMENT.md");
		if (Files.isRegularFile(environment)) {
			try {
				String body = Files.readString(environment).strip();
				if (body.length() > 4000) {
					body = body.substring(0, 4000) + "\n…后面还有，文件里是全文。";
				}
				if (!body.isBlank()) {
					text.append("\nENVIRONMENT.md：\n").append(body).append('\n');
				}
			}
			catch (Exception exception) {
				// 环境说明读不到时，提示词里仍要求模型自己去读。
			}
		}
		return text.toString().strip();
	}

	private static String gitlab(Path workspace, int issue) {
		if (workspace == null) {
			return "";
		}
		String remote = remote(workspace);
		String token = token();
		if (remote.isBlank() || token.isBlank()) {
			return "";
		}
		int slash = remote.indexOf('/');
		if (slash <= 0 || slash == remote.length() - 1) {
			return "";
		}
		String origin = "https://" + remote.substring(0, slash);
		String project = URLEncoder.encode(remote.substring(slash + 1), StandardCharsets.UTF_8);
		String issueUrl = origin + "/api/v4/projects/" + project + "/issues/" + issue;
		String issueBody = get(issueUrl, token);
		if (issueBody.isBlank()) {
			return "";
		}
		JsonNode detail;
		try {
			detail = JSON.readTree(issueBody);
		}
		catch (RuntimeException exception) {
			return "";
		}
		String notes = get(issueUrl + "/notes?per_page=100&sort=desc&order_by=created_at", token);
		String payload = "{\"title\":" + JSON.writeValueAsString(detail.path("title").asString(""))
				+ ",\"state\":" + JSON.writeValueAsString(detail.path("state").asString(""))
				+ ",\"webUrl\":" + JSON.writeValueAsString(detail.path("web_url").asString(""))
				+ ",\"description\":" + JSON.writeValueAsString(detail.path("description").asString(""))
				+ ",\"labels\":" + (detail.path("labels").isArray() ? detail.path("labels").toString() : "[]")
				+ ",\"comments\":" + comments(notes)
				+ ",\"mrs\":" + related(issueUrl, token, remote)
				+ ",\"debugEnv\":" + JSON.writeValueAsString(debugEnv(workspace, issue)) + "}";
		return present(payload);
	}

	private static String related(String issueUrl, String token, String remote) {
		String body = get(issueUrl + "/related_merge_requests", token);
		if (body.isBlank()) {
			body = get(issueUrl + "/closed_by", token);
		}
		if (body.isBlank()) {
			return "[]";
		}
		try {
			JsonNode list = JSON.readTree(body);
			if (!list.isArray()) {
				return "[]";
			}
			String repo = remote.contains("/") ? remote.substring(remote.indexOf('/') + 1) : remote;
			StringBuilder out = new StringBuilder("[");
			int kept = 0;
			for (JsonNode mr : list) {
				if (kept >= 8) {
					break;
				}
				if (kept > 0) {
					out.append(',');
				}
				out.append("{\"repo\":").append(JSON.writeValueAsString(repo))
						.append(",\"iid\":").append(mr.path("iid").asInt())
						.append(",\"title\":").append(JSON.writeValueAsString(mr.path("title").asString("")))
						.append(",\"state\":").append(JSON.writeValueAsString(mr.path("state").asString("")))
						.append(",\"sourceBranch\":").append(JSON.writeValueAsString(mr.path("source_branch").asString("")))
						.append(",\"sha\":").append(JSON.writeValueAsString(mr.path("sha").asString("")))
						.append(",\"changes\":0}");
				kept++;
			}
			out.append(']');
			return out.toString();
		}
		catch (RuntimeException exception) {
			return "[]";
		}
	}

	private static String debugEnv(Path workspace, int issue) {
		if (workspace == null) {
			return "";
		}
		Path board = workspace.resolve("board.yaml");
		if (!Files.isRegularFile(board)) {
			return "";
		}
		try {
			return BoardFile.parse(Files.readString(board)).debugEnvOf(issue);
		}
		catch (Exception exception) {
			return "";
		}
	}

	private static String withWorkspace(String text, Path workspace, int issue) {
		if (text == null || text.isBlank() || workspace == null) {
			return text == null ? "" : text;
		}
		StringBuilder extra = new StringBuilder(text);
		String branch = branch(workspace);
		if (!branch.isBlank()) {
			extra.append("\n当前分支：").append(branch);
		}
		if (text.contains("debugEnv：没有")) {
			String env = debugEnv(workspace, issue);
			if (!env.isBlank()) {
				int at = extra.indexOf("debugEnv：没有");
				if (at >= 0) {
					extra.replace(at, at + "debugEnv：没有".length(), "debugEnv：" + env);
				}
			}
		}
		return extra.toString();
	}

	private static String branch(Path workspace) {
		String text = git(workspace, "rev-parse", "--abbrev-ref", "HEAD");
		return text.startsWith("error:") || text.startsWith("fatal:") ? "" : text;
	}

	private static String git(Path workspace, String... args) {
		try {
			List<String> command = new ArrayList<>();
			command.add("git");
			command.add("-C");
			command.add(workspace.toString());
			command.addAll(List.of(args));
			Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
			if (!process.waitFor(3, TimeUnit.SECONDS)) {
				process.destroyForcibly();
				return "";
			}
			if (process.exitValue() != 0) {
				return "";
			}
			return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
		}
		catch (Exception exception) {
			if (exception instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
			return "";
		}
	}

	private static String comments(String notes) {
		if (notes == null || notes.isBlank()) {
			return "[]";
		}
		try {
			JsonNode list = JSON.readTree(notes);
			if (!list.isArray()) {
				return "[]";
			}
			List<JsonNode> kept = new ArrayList<>();
			for (JsonNode note : list) {
				if (note.path("system").asBoolean(false)) {
					continue;
				}
				kept.add(note);
				if (kept.size() == COMMENTS) {
					break;
				}
			}
			StringBuilder body = new StringBuilder("[");
			for (int index = kept.size() - 1; index >= 0; index--) {
				JsonNode note = kept.get(index);
				if (body.length() > 1) {
					body.append(',');
				}
				body.append("{\"id\":").append(note.path("id").asLong())
						.append(",\"body\":").append(JSON.writeValueAsString(note.path("body").asString(""))).append('}');
			}
			body.append(']');
			return body.toString();
		}
		catch (RuntimeException exception) {
			return "[]";
		}
	}

	static String remote(Path workspace) {
		try {
			String text = git(workspace, "remote", "get-url", "origin");
			if (text.isBlank() || text.startsWith("error:")) {
				String names = git(workspace, "remote");
				String first = names.lines().map(String::strip).filter(name -> !name.isBlank()).findFirst().orElse("");
				text = first.isBlank() ? "" : git(workspace, "remote", "get-url", first);
			}
			if (text.isBlank() || text.startsWith("error:")) {
				return "";
			}
			if (text.endsWith(".git")) {
				text = text.substring(0, text.length() - 4);
			}
			if (text.startsWith("git@") && text.contains(":")) {
				text = text.substring(4).replace(':', '/');
			}
			else if (text.startsWith("https://")) {
				text = text.substring("https://".length());
			}
			else if (text.startsWith("http://")) {
				text = text.substring("http://".length());
			}
			int slash = text.indexOf('/');
			return slash > 0 ? text : "";
		}
		catch (Exception exception) {
			if (exception instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
			return "";
		}
	}

	private static String token() {
		String token = System.getenv("GITLAB_TOKEN");
		if (token == null || token.isBlank()) {
			token = System.getenv("GITLAB_AGENT_TOKEN");
		}
		return token == null ? "" : token.strip();
	}

	private static String get(String url, String token) {
		HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(8)).GET();
		if (token != null && !token.isBlank()) {
			builder.header("Authorization", "Bearer " + token);
		}
		try {
			HttpResponse<String> response = HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() != 200 || response.body() == null || response.body().isBlank() || "{}".equals(response.body().strip())) {
				return "";
			}
			return response.body();
		}
		catch (Exception exception) {
			if (exception instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
			return "";
		}
	}

	static String present(String body) {
		JsonNode issue;
		try {
			issue = JSON.readTree(body);
		}
		catch (RuntimeException exception) {
			return "";
		}
		StringBuilder text = new StringBuilder();
		line(text, "标题", issue.path("title").asString(""));
		if (!issue.path("state").asString("").isBlank()) {
			line(text, "状态", issue.path("state").asString(""));
		}
		String link = issue.path("webUrl").asString("");
		if (link.isBlank()) {
			link = issue.path("web_url").asString("");
		}
		if (!link.isBlank()) {
			line(text, "链接", link);
		}
		List<String> labels = new ArrayList<>();
		for (JsonNode label : issue.path("labels")) {
			if (!label.asString("").isBlank()) {
				labels.add(label.asString(""));
			}
		}
		line(text, "标签", String.join(" ", labels));
		line(text, "debugEnv", issue.path("debugEnv").asString(""));
		String description = issue.path("description").asString("");
		if (description.length() > DESCRIPTION) {
			description = description.substring(0, DESCRIPTION) + "\n…描述后面还有，接口里是全文。";
		}
		text.append("描述：\n").append(description.isBlank() ? "没有" : description.strip()).append("\n\n");
		text.append("关联 MR：\n");
		if (!issue.path("mrs").isArray() || issue.path("mrs").isEmpty()) {
			text.append("没有\n");
		}
		else {
			for (JsonNode mr : issue.path("mrs")) {
				text.append("- ").append(mr.path("repo").asString("")).append('!').append(mr.path("iid").asInt())
						.append(' ').append(mr.path("state").asString(""))
						.append(" sha=").append(mr.path("sha").asString(""))
						.append(" changes=").append(mr.path("changes").asInt());
				if (!mr.path("title").asString("").isBlank()) {
					text.append(' ').append(mr.path("title").asString(""));
				}
				if (!mr.path("sourceBranch").asString("").isBlank()) {
					text.append(" branch=").append(mr.path("sourceBranch").asString(""));
				}
				text.append('\n');
			}
		}
		text.append('\n');
		JsonNode comments = issue.path("comments");
		int size = comments.isArray() ? comments.size() : 0;
		int from = Math.max(0, size - COMMENTS);
		text.append("评论：\n");
		if (size == 0) {
			text.append("没有\n");
		}
		else {
			if (from > 0) {
				text.append("更早还有 ").append(from).append(" 条，这里只放最新 ").append(COMMENTS).append(" 条。\n");
			}
			for (int index = from; index < size; index++) {
				JsonNode comment = comments.get(index);
				String note = comment.path("body").asString("");
				if (note.length() > COMMENT) {
					note = note.substring(0, COMMENT) + "…";
				}
				text.append("- #").append(comment.path("id").asLong()).append('\n').append(note.strip()).append("\n\n");
			}
		}
		return text.toString().strip();
	}

	private static void line(StringBuilder text, String name, String value) {
		text.append(name).append("：").append(value == null || value.isBlank() ? "没有" : value.strip()).append('\n');
	}
}
