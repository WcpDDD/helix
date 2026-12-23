package dev.helix.worker;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** 一张 issue 在这个 worker 上占着的工作区和会话。 */
public final class IssueHold {

	private final Path root;

	private final Map<String, String> environment;

	private final WorkerSessions sessions;

	private final CodeDesk code;

	private final DeskBoard desk;

	public IssueHold(Path root, Map<String, String> environment, WorkerSessions sessions, CodeDesk code, DeskBoard desk) {
		this.root = root;
		this.environment = environment == null ? Map.of() : environment;
		this.sessions = sessions;
		this.code = code;
		this.desk = desk;
	}

	public WorkerSessions.Result list() {
		List<Integer> issues = IssueWorkspace.list(root);
		StringBuilder body = new StringBuilder("{\"workspaces\":[");
		for (int index = 0; index < issues.size(); index++) {
			if (index > 0) {
				body.append(',');
			}
			int issue = issues.get(index);
			body.append("{\"issue\":").append(issue).append(",\"name\":\"issue-").append(issue).append("\"}");
		}
		body.append("]}");
		return new WorkerSessions.Result(200, body.toString());
	}

	public WorkerSessions.Result release(int issue) {
		if (issue <= 0) {
			return new WorkerSessions.Result(400, "{\"detail\":\"issue 编号不对。\"}");
		}
		try {
			if (sessions != null) {
				sessions.release(issue);
			}
			if (desk != null) {
				desk.release(issue);
			}
			if (code != null) {
				code.release(issue);
			}
			boolean released = IssueWorkspace.release(root, issue, environment);
			return new WorkerSessions.Result(200, "{\"issue\":" + issue + ",\"released\":" + released + "}");
		}
		catch (WorkspaceException exception) {
			String detail = exception.getMessage() == null ? "工作区没有释放。" : exception.getMessage();
			return new WorkerSessions.Result(503, "{\"detail\":\"" + detail.replace("\"", "") + "\"}");
		}
	}

}
