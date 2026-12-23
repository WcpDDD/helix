package dev.helix.worker;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import dev.helix.agentkit.AgentKitRuntime.RunSink;

import io.agentkit.api.AgentSystemBase;
import io.agentkit.api.execution.ExecutionChunk;
import io.agentkit.api.execution.ExecutionEvent;
import io.agentkit.api.execution.ExecutionPhase;

public final class ConversationBoard {

	static final int PAGE = 10;

	private static final int LISTENER_QUEUE = 256;

	private static final String OVERFLOW = "event: overflow\ndata: {}\n\n";

	private final Path root;

	private final Map<String, String> environment;

	private final Runner runner;

	private final JsonMapper json = new JsonMapper();

	private final Map<String, IssueTalk> talks = new ConcurrentHashMap<>();

	public ConversationBoard(Path root, Map<String, String> environment, Runner runner) {
		this.root = root;
		this.environment = environment == null ? Map.of() : environment;
		this.runner = runner;
	}

	public List<WorkerSessions.Run> running() {
		List<WorkerSessions.Run> runs = new ArrayList<>();
		for (IssueTalk talk : talks.values()) {
			synchronized (talk.lock) {
				if (talk.busy) {
					runs.add(new WorkerSessions.Run(talk.issueNumber, talk.agentId));
				}
			}
		}
		return List.copyOf(runs);
	}

	public WorkerSessions.Result open(int issueNumber) {
		return open(issueNumber, "");
	}

	public WorkerSessions.Result open(int issueNumber, String agentId) {
		IssueTalk talk = talk(issueNumber, agentId);
		synchronized (talk.lock) {
			if (!talk.messages.isEmpty() || talk.busy) {
				return ready(issueNumber);
			}
		}
		IssueWorkspace.open(root, issueNumber, environment);
		return ready(issueNumber);
	}

	public WorkerSessions.Result send(int issueNumber, String body) {
		return send(issueNumber, "", body);
	}

	public WorkerSessions.Result send(int issueNumber, String agentId, String body) {
		JsonNode request;
		try {
			request = body == null || body.isBlank() ? json.createObjectNode() : json.readTree(body);
		}
		catch (RuntimeException exception) {
			return new WorkerSessions.Result(400, detail("消息格式不对。"));
		}
		String text = request.path("text").asString("").strip();
		List<Attachment> files = attachments(request);
		if (text.isEmpty() && files.isEmpty()) {
			return new WorkerSessions.Result(400, detail("要说一句让这个 agent 做的事。"));
		}
		if (text.isEmpty()) {
			text = "请看这些附件。";
		}
		IssueTalk talk = talk(issueNumber, agentId);
		synchronized (talk.lock) {
			if (talk.busy) {
				return new WorkerSessions.Result(409, detail("上一轮还在进行。"));
			}
			talk.busy = true;
		}
		Path workspace;
		List<URI> remote = new ArrayList<>();
		try {
			workspace = IssueWorkspace.open(root, issueNumber, environment);
			for (Attachment file : files) {
				if (remote(file.path())) {
					remote.add(URI.create(file.path()));
					continue;
				}
				Path resolved = resolve(workspace, file.path());
				if (!Files.isRegularFile(resolved)) {
					throw new WorkspaceException("附件不在工作区里。");
				}
			}
		}
		catch (RuntimeException exception) {
			synchronized (talk.lock) {
				talk.busy = false;
			}
			String message = exception.getMessage() == null ? "消息没有送出去。" : exception.getMessage();
			int status = exception instanceof WorkspaceException || exception instanceof IllegalArgumentException ? 400 : 503;
			return new WorkerSessions.Result(status, detail(message));
		}
		long assistant = appendPair(talk, text, files);
		String prompt = text;
		if (!files.isEmpty()) {
			StringBuilder lines = new StringBuilder();
			for (Attachment file : files) {
				lines.append("- ").append(file.path()).append('\n');
			}
			prompt = text + "\n\n附件：\n" + lines.toString().strip();
		}
		try {
			start(talk, issueNumber, assistant, prompt, workspace, AgentProfile.read(request), userEnv(request), remote);
		}
		catch (RuntimeException ignored) {
			// 失败已经写进这条回复。
		}
		ObjectNode user = message(talk, assistant - 1);
		ObjectNode reply = message(talk, assistant);
		ObjectNode payload = json.createObjectNode();
		payload.set("user", copy(user));
		payload.set("assistant", copy(reply));
		return new WorkerSessions.Result(200, json.writeValueAsString(payload));
	}

	public void release(int issueNumber) {
		List<String> keys = new ArrayList<>();
		for (Map.Entry<String, IssueTalk> entry : talks.entrySet()) {
			if (entry.getValue().issueNumber == issueNumber) {
				keys.add(entry.getKey());
			}
		}
		for (String key : keys) {
			IssueTalk talk = talks.get(key);
			if (talk == null) {
				continue;
			}
			synchronized (talk.lock) {
				if (talk.busy) {
					String thread = null;
					ensureCurrent(talk);
					thread = current(talk).threadId;
					talk.busy = false;
					if (thread != null && !thread.isBlank()) {
						runner.cancel(thread);
					}
				}
			}
			talks.remove(key, talk);
		}
		IssueWorkspace.deleteTree(root.resolve("conversations").resolve("issue-" + issueNumber + ".json"));
		IssueWorkspace.deleteTree(root.resolve("conversations").resolve("issue-" + issueNumber));
	}

	public WorkerSessions.Result stop(int issueNumber, String agentId) {
		String name = agentId == null ? "" : agentId;
		IssueTalk talk = talks.get(issueNumber + ":" + name);
		if (talk == null) {
			return new WorkerSessions.Result(409, "{\"detail\":\"这一轮没有在进行。\"}");
		}
		String thread = null;
		synchronized (talk.lock) {
			if (!talk.busy) {
				return new WorkerSessions.Result(409, "{\"detail\":\"这一轮没有在进行。\"}");
			}
			ensureCurrent(talk);
			thread = current(talk).threadId;
			ObjectNode running = null;
			for (JsonNode node : talk.messages) {
				if ("assistant".equals(node.path("role").asString("")) && "running".equals(node.path("status").asString(""))
						&& node instanceof ObjectNode message) {
					running = message;
				}
			}
			if (running != null) {
				if (joined(running, "text").isEmpty()) {
					appendText(talk, running, "text", "这轮被终止了。");
				}
				running.put("status", "failed");
				publish(talk, running.path("seq").asLong(), "done", statusNode("failed"));
			}
			talk.busy = false;
			save(talk);
		}
		if (thread != null && !thread.isBlank()) {
			runner.cancel(thread);
		}
		return new WorkerSessions.Result(200, "{\"stopped\":true}");
	}

	public WorkerSessions.Result workSessions(int issueNumber, String agentId) {
		IssueTalk talk = talk(issueNumber, agentId);
		synchronized (talk.lock) {
			boolean changed = ensureCurrent(talk);
			if (changed) {
				save(talk);
			}
			return new WorkerSessions.Result(200, json.writeValueAsString(sessionsPayload(talk, null)));
		}
	}

	public WorkerSessions.Result openWork(int issueNumber, String agentId) {
		String name = agentId == null ? "" : agentId.strip();
		if (name.isEmpty()) {
			return new WorkerSessions.Result(400, detail("这条会话不能新开。"));
		}
		if ("manager".equals(name)) {
			return new WorkerSessions.Result(400, detail("manager 仍用原来的会话。"));
		}
		IssueTalk talk = talk(issueNumber, name);
		synchronized (talk.lock) {
			if (talk.busy) {
				return new WorkerSessions.Result(409, detail("上一轮还在进行。"));
			}
			ensureCurrent(talk);
			WorkSession current = current(talk);
			boolean used = false;
			for (JsonNode node : talk.messages) {
				if (current.id.equals(node.path("sessionId").asString(""))) {
					used = true;
					break;
				}
			}
			WorkSession opened = current;
			if (used) {
				for (WorkSession session : talk.sessions) {
					session.current = false;
				}
				opened = new WorkSession();
				opened.id = nextSessionId(talk);
				opened.threadId = UUID.randomUUID().toString();
				opened.openedAt = System.currentTimeMillis();
				opened.current = true;
				talk.sessions.add(opened);
			}
			else if (opened.threadId == null || opened.threadId.isBlank()) {
				opened.threadId = UUID.randomUUID().toString();
			}
			save(talk);
			return new WorkerSessions.Result(200, json.writeValueAsString(sessionsPayload(talk, opened.id)));
		}
	}

	public WorkerSessions.Result list(int issueNumber, Long before) {
		return list(issueNumber, "", before);
	}

	public WorkerSessions.Result list(int issueNumber, String agentId, Long before) {
		IssueTalk talk = talk(issueNumber, agentId);
		synchronized (talk.lock) {
			List<ObjectNode> eligible = new ArrayList<>();
			for (JsonNode node : talk.messages) {
				long seq = node.path("seq").asLong();
				if (before == null || seq < before) {
					eligible.add((ObjectNode) node);
				}
			}
			boolean hasMore = eligible.size() > PAGE;
			List<ObjectNode> page = hasMore ? eligible.subList(eligible.size() - PAGE, eligible.size()) : eligible;
			ArrayNode messages = json.createArrayNode();
			for (ObjectNode message : page) {
				ObjectNode item = json.createObjectNode();
				item.put("seq", message.path("seq").asLong());
				item.put("role", message.path("role").asString(""));
				item.put("status", message.path("status").asString(""));
				item.put("createdAt", message.path("createdAt").asLong());
				String sessionId = message.path("sessionId").asString("").strip();
				if (!sessionId.isEmpty()) {
					item.put("sessionId", sessionId);
				}
				item.put("preview", preview(message));
				messages.add(item);
			}
			ObjectNode payload = json.createObjectNode();
			payload.set("messages", messages);
			payload.put("hasMore", hasMore);
			return new WorkerSessions.Result(200, json.writeValueAsString(payload));
		}
	}

	public WorkerSessions.Result content(int issueNumber, long seq) {
		return content(issueNumber, "", seq);
	}

	public WorkerSessions.Result content(int issueNumber, String agentId, long seq) {
		IssueTalk talk = talk(issueNumber, agentId);
		synchronized (talk.lock) {
			ObjectNode message = message(talk, seq);
			if (message == null) {
				return new WorkerSessions.Result(404, detail("这条对话没有。"));
			}
			return new WorkerSessions.Result(200, json.writeValueAsString(copy(message)));
		}
	}

	public WorkerSessions.Result file(int issueNumber, String path) {
		return file(issueNumber, "", path);
	}

	public WorkerSessions.Result file(int issueNumber, String agentId, String path) {
		if (path == null || path.isBlank()) {
			return new WorkerSessions.Result(400, detail("附件路径不对。"));
		}
		try {
			Path workspace = IssueWorkspace.open(root, issueNumber, environment);
			Path file = resolve(workspace, path.strip());
			if (!Files.isRegularFile(file)) {
				return new WorkerSessions.Result(404, detail("附件不在工作区里。"));
			}
			byte[] bytes = Files.readAllBytes(file);
			boolean binary = false;
			int length = Math.min(bytes.length, 256 * 1024);
			for (int i = 0; i < length; i++) {
				if (bytes[i] == 0) {
					binary = true;
					break;
				}
			}
			ObjectNode payload = json.createObjectNode();
			payload.put("path", path.strip());
			payload.put("name", file.getFileName().toString());
			payload.put("binary", binary);
			if (binary) {
				payload.put("text", "");
			}
			else {
				String text = new String(bytes, 0, length, StandardCharsets.UTF_8);
				if (bytes.length > length) {
					text = text + "\n\n文件后面还有内容，这里只打开了前面一部分。";
				}
				payload.put("text", text);
			}
			return new WorkerSessions.Result(200, json.writeValueAsString(payload));
		}
		catch (WorkspaceException exception) {
			return new WorkerSessions.Result(400, detail(exception.getMessage()));
		}
		catch (IOException exception) {
			return new WorkerSessions.Result(404, detail("附件没有打开。"));
		}
	}

	public void writeStream(int issueNumber, long seq, OutputStream out) throws IOException {
		writeStream(issueNumber, "", seq, out);
	}

	public void writeStream(int issueNumber, String agentId, long seq, OutputStream out) throws IOException {
		IssueTalk talk = talk(issueNumber, agentId);
		BlockingQueue<String> queue = new LinkedBlockingQueue<>(LISTENER_QUEUE);
		String snapshot;
		boolean live;
		synchronized (talk.lock) {
			ObjectNode message = message(talk, seq);
			if (message == null) {
				throw new WorkspaceException("这条对话没有。");
			}
			snapshot = frame("snapshot", copy(message));
			live = "running".equals(message.path("status").asString(""));
			if (live) {
				talk.listeners.computeIfAbsent(seq, key -> new ArrayList<>()).add(queue);
			}
		}
		try {
			write(out, snapshot);
			if (!live) {
				write(out, frame("done", statusNode("done")));
				return;
			}
			while (true) {
				String next;
				try {
					next = queue.poll(15, TimeUnit.SECONDS);
				}
				catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
					return;
				}
				if (next == null) {
					write(out, ": ping\n\n");
					continue;
				}
				if (next.startsWith("event: overflow")) {
					return;
				}
				write(out, next);
				if (next.startsWith("event: done")) {
					return;
				}
			}
		}
		finally {
			synchronized (talk.lock) {
				List<BlockingQueue<String>> queues = talk.listeners.get(seq);
				if (queues != null) {
					queues.remove(queue);
				}
			}
		}
	}

	private void start(IssueTalk talk, int issueNumber, long assistant, String prompt, Path workspace, AgentProfile profile,
			Map<String, String> userEnv, List<URI> files) {
		String threadId;
		synchronized (talk.lock) {
			ensureCurrent(talk);
			WorkSession session = current(talk);
			if (session.threadId == null || session.threadId.isBlank()) {
				session.threadId = UUID.randomUUID().toString();
				save(talk);
			}
			threadId = session.threadId;
		}
		AgentProfile turn = profile == null ? new AgentProfile("", List.of()) : profile;
		Map<String, String> env = new LinkedHashMap<>(IssueWorkspace.gitlab(environment));
		if (userEnv != null) {
			env.putAll(userEnv);
		}
		try {
			runner.start(threadId, prompt, workspace, Map.copyOf(env), new TurnSink(issueNumber, talk.agentId, assistant),
					turn.resolve(workspace), files == null ? List.of() : files);
		}
		catch (RuntimeException exception) {
			finish(issueNumber, talk.agentId, assistant, "failed", safe(exception.getMessage()));
			throw exception;
		}
	}

	private long appendPair(IssueTalk talk, String text, List<Attachment> files) {
		synchronized (talk.lock) {
			ensureCurrent(talk);
			String sessionId = current(talk).id;
			long userSeq = nextSeq(talk);
			ObjectNode user = talk.messages.addObject();
			user.put("seq", userSeq);
			user.put("role", "user");
			user.put("status", "done");
			user.put("createdAt", System.currentTimeMillis());
			user.put("sessionId", sessionId);
			ArrayNode parts = user.putArray("parts");
			ObjectNode textPart = parts.addObject();
			textPart.put("kind", "text");
			textPart.put("text", text);
			for (Attachment file : files) {
				addFile(parts, file.path(), file.name());
			}
			long assistant = userSeq + 1;
			ObjectNode reply = talk.messages.addObject();
			reply.put("seq", assistant);
			reply.put("role", "assistant");
			reply.put("status", "running");
			reply.put("createdAt", System.currentTimeMillis());
			reply.put("sessionId", sessionId);
			reply.putArray("parts");
			save(talk);
			return assistant;
		}
	}

	private void applyChunk(int issueNumber, String agentId, long seq, ExecutionChunk chunk) {
		if (chunk == null) {
			return;
		}
		IssueTalk talk = talk(issueNumber, agentId);
		synchronized (talk.lock) {
			ObjectNode message = running(talk, seq);
			if (message == null) {
				return;
			}
			if (chunk.reasoning() != null && !chunk.reasoning().isEmpty()) {
				appendText(talk, message, "thinking", chunk.reasoning());
			}
			if (chunk.text() != null && !chunk.text().isEmpty()) {
				appendText(talk, message, "text", chunk.text());
			}
			remember(talk, false);
		}
	}

	private void applyEvent(int issueNumber, String agentId, long seq, ExecutionEvent event) {
		if (event == null) {
			return;
		}
		if (event instanceof ExecutionEvent.ToolStarted started) {
			toolStarted(issueNumber, agentId, seq, started);
			return;
		}
		if (event instanceof ExecutionEvent.ToolFinished finished) {
			toolFinished(issueNumber, agentId, seq, finished);
			return;
		}
		if (event instanceof ExecutionEvent.TurnFinished finished) {
			turnText(issueNumber, agentId, seq, finished.assistantText());
			return;
		}
		if (event instanceof ExecutionEvent.MaxTurnsReached) {
			finish(issueNumber, agentId, seq, "failed", "已经到达轮次上限。");
			return;
		}
		if (event instanceof ExecutionEvent.RunEnded ended) {
			String status = ended.phase() == ExecutionPhase.COMPLETED ? "done" : "failed";
			String detail = ended.phase() == ExecutionPhase.COMPLETED ? null : ended.failureMessage();
			if ((detail == null || detail.isBlank()) && ended.assistantText() != null && !ended.assistantText().isBlank()) {
				turnText(issueNumber, agentId, seq, ended.assistantText());
			}
			finish(issueNumber, agentId, seq, status, detail);
		}
	}

	private void toolStarted(int issueNumber, String agentId, long seq, ExecutionEvent.ToolStarted started) {
		IssueTalk talk = talk(issueNumber, agentId);
		synchronized (talk.lock) {
			ObjectNode message = running(talk, seq);
			if (message == null) {
				return;
			}
			ArrayNode parts = parts(message);
			ObjectNode tool = parts.addObject();
			tool.put("kind", "tool");
			tool.put("id", started.toolCallId() == null ? "" : started.toolCallId());
			tool.put("name", started.name() == null ? "" : started.name());
			tool.put("arguments", started.arguments() == null ? "" : started.arguments());
			tool.put("status", "running");
			publish(talk, seq, "tool", tool);
			String path = toolPath(started.name(), started.arguments());
			if (path != null) {
				addFile(parts, path);
				publish(talk, seq, "file", parts.get(parts.size() - 1));
			}
			save(talk);
		}
	}

	private void toolFinished(int issueNumber, String agentId, long seq, ExecutionEvent.ToolFinished finished) {
		IssueTalk talk = talk(issueNumber, agentId);
		synchronized (talk.lock) {
			ObjectNode message = running(talk, seq);
			if (message == null) {
				return;
			}
			String id = finished.toolCallId() == null ? "" : finished.toolCallId();
			for (JsonNode part : parts(message)) {
				if ("tool".equals(part.path("kind").asString("")) && id.equals(part.path("id").asString(""))) {
					ObjectNode tool = (ObjectNode) part;
					tool.put("status", "done");
					tool.put("observation", finished.observation() == null ? "" : finished.observation());
					publish(talk, seq, "tool", tool);
					break;
				}
			}
			save(talk);
		}
	}

	private void turnText(int issueNumber, String agentId, long seq, String assistantText) {
		if (assistantText == null || assistantText.isBlank()) {
			return;
		}
		IssueTalk talk = talk(issueNumber, agentId);
		synchronized (talk.lock) {
			ObjectNode message = running(talk, seq);
			if (message == null) {
				return;
			}
			String current = joined(message, "text");
			if (assistantText.equals(current)) {
				return;
			}
			String extra = assistantText.startsWith(current) ? assistantText.substring(current.length()) : "";
			if (current.isEmpty()) {
				appendText(talk, message, "text", assistantText);
			}
			else if (!extra.isEmpty()) {
				appendText(talk, message, "text", extra);
			}
			save(talk);
		}
	}

	private void finish(int issueNumber, String agentId, long seq, String status, String detail) {
		IssueTalk talk = talk(issueNumber, agentId);
		synchronized (talk.lock) {
			ObjectNode message = message(talk, seq);
			if (message == null || !"running".equals(message.path("status").asString(""))) {
				talk.busy = false;
				return;
			}
			if ("failed".equals(status) && contextFull(detail)) {
				appendText(talk, message, "text", contextFullNote(talk, seq, workspace(issueNumber)));
			}
			else if (detail != null && !detail.isBlank() && joined(message, "text").isEmpty()) {
				appendText(talk, message, "text", safe(detail));
			}
			message.put("status", status);
			talk.busy = false;
			publish(talk, seq, "done", statusNode(status));
			save(talk);
		}
	}

	private Path workspace(int issueNumber) {
		try {
			return IssueWorkspace.open(root, issueNumber, environment);
		}
		catch (RuntimeException exception) {
			return null;
		}
	}

	private String contextFullNote(IssueTalk talk, long assistantSeq, Path workspace) {
		ensureCurrent(talk);
		String thread = current(talk).threadId;
		String logical = thread == null || thread.isBlank() ? "没有" : AgentSystemBase.transcriptDir(null, thread);
		String absolute = "没有";
		if (workspace != null && thread != null && !thread.isBlank()) {
			absolute = AgentSystemBase.transcriptRoot(null, workspace).resolve(thread).toString();
		}
		String asked = clip(userText(talk, assistantSeq), 800);
		String done = clip(joined(message(talk, assistantSeq), "text"), 800);
		if (asked.isBlank()) {
			asked = "没有记下";
		}
		if (done.isBlank()) {
			done = "还没有写出正文";
		}
		return "上下文满了，这一会话停在这里。不要在这个会话上继续。\n\n"
				+ "这一轮接到的事：\n" + asked + "\n\n"
				+ "停下来之前已经做到：\n" + done + "\n\n"
				+ "记忆文件：" + logical + "\n"
				+ "绝对路径：" + absolute + "\n\n"
				+ "seg 目录下的 jsonl 是这一会话的原文。";
	}

	private static String userText(IssueTalk talk, long assistantSeq) {
		ObjectNode user = message(talk, assistantSeq - 1);
		if (user == null) {
			return "";
		}
		return joined(user, "text");
	}

	private static String clip(String text, int limit) {
		if (text == null) {
			return "";
		}
		String stripped = text.strip();
		if (stripped.length() <= limit) {
			return stripped;
		}
		return stripped.substring(0, limit);
	}

	static boolean contextFull(String message) {
		if (message == null || message.isBlank()) {
			return false;
		}
		String lower = message.toLowerCase();
		return lower.contains("context_length_exceeded")
				|| lower.contains("context length")
				|| lower.contains("maximum context length")
				|| lower.contains("context window")
				|| message.contains("超长")
				|| message.contains("上下文长度")
				|| message.contains("上下文已满");
	}

	private void appendText(IssueTalk talk, ObjectNode message, String kind, String delta) {
		ArrayNode parts = parts(message);
		ObjectNode target = openText(parts, kind);
		if (target != null) {
			target.put("text", target.path("text").asString("") + delta);
		}
		else {
			ObjectNode part = parts.addObject();
			part.put("kind", kind);
			part.put("text", delta);
		}
		ObjectNode payload = json.createObjectNode();
		payload.put("text", delta);
		publish(talk, message.path("seq").asLong(), kind, payload);
	}

	private static ObjectNode openText(ArrayNode parts, String kind) {
		for (int i = parts.size() - 1; i >= 0; i--) {
			JsonNode prev = parts.get(i);
			String prevKind = prev.path("kind").asString("");
			if ("tool".equals(prevKind) || "file".equals(prevKind)) {
				return null;
			}
			if (kind.equals(prevKind) && prev instanceof ObjectNode node) {
				return node;
			}
		}
		return null;
	}

	private ArrayNode pack(ArrayNode parts) {
		ArrayNode packed = json.createArrayNode();
		for (JsonNode part : parts) {
			String kind = part.path("kind").asString("");
			if ("text".equals(kind) || "thinking".equals(kind)) {
				ObjectNode target = openText(packed, kind);
				if (target != null) {
					target.put("text", target.path("text").asString("") + part.path("text").asString(""));
					continue;
				}
			}
			packed.add(part.deepCopy());
		}
		return packed;
	}

	private void remember(IssueTalk talk, boolean now) {
		long at = System.currentTimeMillis();
		if (!now && at - talk.savedAt < 1000) {
			talk.dirty = true;
			return;
		}
		save(talk);
		talk.savedAt = at;
		talk.dirty = false;
	}

	private void publish(IssueTalk talk, long seq, String event, JsonNode data) {
		List<BlockingQueue<String>> queues = talk.listeners.get(seq);
		if (queues == null) {
			return;
		}
		String frame = frame(event, data);
		Iterator<BlockingQueue<String>> pending = queues.iterator();
		while (pending.hasNext()) {
			BlockingQueue<String> queue = pending.next();
			if (queue.offer(frame)) {
				continue;
			}
			queue.clear();
			queue.offer(OVERFLOW);
			pending.remove();
		}
		if (queues.isEmpty()) {
			talk.listeners.remove(seq, queues);
		}
	}

	private String frame(String event, JsonNode data) {
		return "event: " + event + "\ndata: " + json.writeValueAsString(data) + "\n\n";
	}

	private ObjectNode statusNode(String status) {
		ObjectNode node = json.createObjectNode();
		node.put("status", status);
		return node;
	}

	private List<Attachment> attachments(JsonNode request) {
		List<Attachment> files = new ArrayList<>();
		JsonNode listed = request.get("files");
		if (listed == null || !listed.isArray()) {
			return files;
		}
		for (JsonNode item : listed) {
			if (item == null || item.isNull()) {
				continue;
			}
			if (item.isObject()) {
				String path = item.path("path").asString("").strip();
				if (path.isEmpty()) {
					path = item.path("url").asString("").strip();
				}
				if (path.isEmpty()) {
					continue;
				}
				String name = item.path("name").asString("").strip();
				files.add(new Attachment(path, name));
			}
			else {
				String path = item.asString("").strip();
				if (!path.isEmpty()) {
					files.add(new Attachment(path, ""));
				}
			}
		}
		return files;
	}

	private static boolean remote(String path) {
		return path.startsWith("https://") || path.startsWith("http://");
	}

	private record Attachment(String path, String name) {
	}

	private void addFile(ArrayNode parts, String path) {
		addFile(parts, path, "");
	}

	private void addFile(ArrayNode parts, String path, String name) {
		for (JsonNode part : parts) {
			if ("file".equals(part.path("kind").asString("")) && path.equals(part.path("path").asString(""))) {
				return;
			}
		}
		if (name == null || name.isBlank()) {
			name = path;
			int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
			if (slash >= 0 && slash < path.length() - 1) {
				name = path.substring(slash + 1);
			}
			int query = name.indexOf('?');
			if (query > 0) {
				name = name.substring(0, query);
			}
		}
		ObjectNode file = parts.addObject();
		file.put("kind", "file");
		file.put("name", name);
		file.put("path", path);
	}

	private String toolPath(String name, String arguments) {
		if (!"read".equals(name) && !"write".equals(name)) {
			return null;
		}
		if (arguments == null || arguments.isBlank()) {
			return null;
		}
		try {
			String path = json.readTree(arguments).path("path").asString("").strip();
			if (path.isEmpty() || path.startsWith("/") || path.contains("..")) {
				return null;
			}
			return path;
		}
		catch (RuntimeException exception) {
			return null;
		}
	}

	private static String joined(ObjectNode message, String kind) {
		StringBuilder text = new StringBuilder();
		for (JsonNode part : parts(message)) {
			if (kind.equals(part.path("kind").asString(""))) {
				text.append(part.path("text").asString(""));
			}
		}
		return text.toString();
	}

	private static String preview(ObjectNode message) {
		String thinking = "";
		String named = "";
		for (JsonNode part : parts(message)) {
			String kind = part.path("kind").asString("");
			if ("text".equals(kind)) {
				String text = squash(part.path("text").asString(""));
				if (!text.isEmpty()) {
					return clip(text);
				}
			}
			else if ("thinking".equals(kind) && thinking.isEmpty()) {
				thinking = squash(part.path("text").asString(""));
			}
			else if (named.isEmpty() && ("file".equals(kind) || "tool".equals(kind))) {
				named = part.path("name").asString("");
			}
		}
		if (!named.isEmpty()) {
			return clip(named);
		}
		return clip(thinking);
	}

	private static String squash(String text) {
		return text.strip().replaceAll("\\s+", " ");
	}

	private static String clip(String text) {
		return text.length() <= 80 ? text : text.substring(0, 80);
	}

	private ObjectNode copy(ObjectNode message) {
		ObjectNode copy = json.createObjectNode();
		copy.put("seq", message.path("seq").asLong());
		copy.put("role", message.path("role").asString(""));
		copy.put("status", message.path("status").asString(""));
		copy.put("createdAt", message.path("createdAt").asLong());
		String sessionId = message.path("sessionId").asString("").strip();
		if (!sessionId.isEmpty()) {
			copy.put("sessionId", sessionId);
		}
		copy.set("parts", message.get("parts").deepCopy());
		return copy;
	}

	private static ArrayNode parts(ObjectNode message) {
		return (ArrayNode) message.get("parts");
	}

	private ObjectNode running(IssueTalk talk, long seq) {
		ObjectNode message = message(talk, seq);
		if (message == null || !"running".equals(message.path("status").asString(""))) {
			return null;
		}
		return message;
	}

	private static ObjectNode message(IssueTalk talk, long seq) {
		for (JsonNode node : talk.messages) {
			if (node.path("seq").asLong() == seq) {
				return (ObjectNode) node;
			}
		}
		return null;
	}

	private static long nextSeq(IssueTalk talk) {
		if (talk.messages.isEmpty()) {
			return 1;
		}
		return talk.messages.get(talk.messages.size() - 1).path("seq").asLong() + 1;
	}

	private IssueTalk talk(int issueNumber, String agentId) {
		if (issueNumber <= 0) {
			throw new WorkspaceException("issue 编号不对。");
		}
		String name = agentId == null ? "" : agentId;
		return talks.computeIfAbsent(issueNumber + ":" + name, key -> load(issueNumber, name));
	}

	private IssueTalk load(int issueNumber, String agentId) {
		IssueTalk talk = new IssueTalk(issueNumber, agentId, json.createArrayNode());
		Path file = store(talk);
		if (!Files.isRegularFile(file)) {
			return talk;
		}
		try {
			JsonNode saved = json.readTree(Files.readString(file));
			JsonNode messages = saved;
			if (saved != null && saved.isObject()) {
				String threadId = saved.path("threadId").asString("").strip();
				talk.threadId = threadId.isEmpty() ? null : threadId;
				readSessions(talk, saved.get("sessions"));
				messages = saved.get("messages");
			}
			if (messages != null && messages.isArray()) {
				boolean repair = false;
				for (JsonNode node : messages) {
					if (node instanceof ObjectNode message && message.get("parts") instanceof ArrayNode parts) {
						if ("running".equals(message.path("status").asString(""))) {
							message.put("status", "failed");
							ObjectNode note = parts.addObject();
							note.put("kind", "text");
							note.put("text", "这轮在 worker 重启时中断了。");
							repair = true;
						}
						ArrayNode packed = pack(parts);
						if (packed.size() != parts.size()) {
							message.set("parts", packed);
							repair = true;
						}
						talk.messages.add(message);
					}
				}
				if (adoptLegacy(talk)) {
					repair = true;
				}
				if (repair) {
					save(talk);
					talk.savedAt = System.currentTimeMillis();
				}
			}
		}
		catch (RuntimeException | IOException exception) {
			System.out.println("会话记录没有读出来 " + issueNumber);
		}
		return talk;
	}

	private void save(IssueTalk talk) {
		Path file = store(talk);
		Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
		ObjectNode body = json.createObjectNode();
		WorkSession current = talk.sessions.isEmpty() ? null : current(talk);
		body.put("threadId", current == null || current.threadId == null ? "" : current.threadId);
		ArrayNode sessions = body.putArray("sessions");
		for (WorkSession session : talk.sessions) {
			ObjectNode item = sessions.addObject();
			item.put("id", session.id);
			item.put("threadId", session.threadId == null ? "" : session.threadId);
			item.put("openedAt", session.openedAt);
			item.put("current", session.current);
		}
		body.set("messages", talk.messages);
		try {
			Files.createDirectories(file.getParent());
			Files.writeString(temporary, json.writeValueAsString(body));
			Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		}
		catch (IOException exception) {
			System.out.println("会话记录没有写上 " + talk.issueNumber);
		}
	}

	private void readSessions(IssueTalk talk, JsonNode stored) {
		if (stored == null || !stored.isArray()) {
			return;
		}
		for (JsonNode node : stored) {
			String id = node.path("id").asString("").strip();
			if (id.isEmpty()) {
				continue;
			}
			WorkSession session = new WorkSession();
			session.id = id;
			String threadId = node.path("threadId").asString("").strip();
			session.threadId = threadId.isEmpty() ? null : threadId;
			session.openedAt = node.path("openedAt").asLong();
			session.current = node.path("current").asBoolean(false);
			talk.sessions.add(session);
		}
	}

	private boolean adoptLegacy(IssueTalk talk) {
		boolean created = false;
		if (talk.sessions.isEmpty() && (talk.threadId != null || !talk.messages.isEmpty())) {
			WorkSession session = new WorkSession();
			session.id = "s1";
			session.threadId = talk.threadId;
			session.openedAt = talk.messages.isEmpty()
					? System.currentTimeMillis()
					: talk.messages.get(0).path("createdAt").asLong(System.currentTimeMillis());
			session.current = true;
			talk.sessions.add(session);
			created = true;
		}
		if (talk.sessions.isEmpty()) {
			return false;
		}
		String fallback = current(talk).id;
		boolean stamped = false;
		for (JsonNode node : talk.messages) {
			if (node instanceof ObjectNode message && message.path("sessionId").asString("").isBlank()) {
				message.put("sessionId", fallback);
				stamped = true;
			}
		}
		return created || stamped;
	}

	private boolean ensureCurrent(IssueTalk talk) {
		if (!talk.sessions.isEmpty()) {
			current(talk);
			return false;
		}
		WorkSession session = new WorkSession();
		session.id = "s1";
		session.threadId = talk.threadId;
		session.openedAt = System.currentTimeMillis();
		session.current = true;
		talk.sessions.add(session);
		return true;
	}

	private static WorkSession current(IssueTalk talk) {
		for (WorkSession session : talk.sessions) {
			if (session.current && session.id != null && !session.id.isBlank()) {
				return session;
			}
		}
		WorkSession last = talk.sessions.get(talk.sessions.size() - 1);
		last.current = true;
		return last;
	}

	private static String nextSessionId(IssueTalk talk) {
		int max = 0;
		for (WorkSession session : talk.sessions) {
			if (session.id != null && session.id.length() > 1 && session.id.charAt(0) == 's') {
				try {
					max = Math.max(max, Integer.parseInt(session.id.substring(1)));
				}
				catch (NumberFormatException ignored) {
					// 非序号 id 不参与递增。
				}
			}
		}
		return "s" + (max + 1);
	}

	private ObjectNode sessionsPayload(IssueTalk talk, String opened) {
		ObjectNode body = json.createObjectNode();
		if (opened != null && !opened.isBlank()) {
			body.put("id", opened);
		}
		ArrayNode list = body.putArray("sessions");
		for (WorkSession session : talk.sessions) {
			ObjectNode item = list.addObject();
			item.put("id", session.id);
			item.put("openedAt", session.openedAt);
			item.put("current", session.current);
		}
		return body;
	}

	private Path store(IssueTalk talk) {
		if (talk.agentId == null || talk.agentId.isBlank()) {
			return root.resolve("conversations").resolve("issue-" + talk.issueNumber + ".json");
		}
		String file = talk.agentId.replace("/", "_").replace("\\", "_");
		return root.resolve("conversations").resolve("issue-" + talk.issueNumber).resolve("agent-" + file + ".json");
	}

	private static Path resolve(Path workspace, String path) {
		if (path.startsWith("/") || path.contains("..")) {
			throw new WorkspaceException("附件不在工作区里。");
		}
		Path file = workspace.resolve(path).normalize();
		if (!file.startsWith(workspace.toAbsolutePath().normalize())) {
			throw new WorkspaceException("附件不在工作区里。");
		}
		if (!Files.exists(file)) {
			throw new WorkspaceException("附件不在工作区里。");
		}
		return file;
	}

	private static WorkerSessions.Result ready(int issueNumber) {
		return new WorkerSessions.Result(200, "{\"id\":\"issue-" + issueNumber + "\"}");
	}

	private static String detail(String message) {
		String text = safe(message);
		return "{\"detail\":\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
	}

	private static Map<String, String> userEnv(JsonNode request) {
		JsonNode extra = request.get("userEnv");
		if (extra == null || !extra.isObject()) {
			return Map.of();
		}
		Map<String, String> env = new LinkedHashMap<>();
		for (Map.Entry<String, JsonNode> field : extra.properties()) {
			String key = field.getKey();
			if (!"LDAP_UID".equals(key) && !"LDAP_PASSWORD".equals(key)) {
				continue;
			}
			String value = field.getValue().asString("");
			if ("LDAP_UID".equals(key)) {
				value = value.strip();
			}
			if (!value.isBlank()) {
				env.put(key, value);
			}
		}
		return Map.copyOf(env);
	}

	private static String safe(String message) {
		if (message == null || message.isBlank()) {
			return "这轮没有开始。";
		}
		String lower = message.toLowerCase();
		if (message.contains("还没配")) {
			return message.length() > 180 ? message.substring(0, 180) : message;
		}
		if (lower.contains("glpat-") || lower.contains("bearer ") || lower.contains("api_key") || message.contains("Authorization")) {
			return "这轮没有开始。";
		}
		return message.length() > 180 ? message.substring(0, 180) : message;
	}

	private static void write(OutputStream out, String frame) throws IOException {
		out.write(frame.getBytes(StandardCharsets.UTF_8));
		out.flush();
	}

	private final class TurnSink implements RunSink {

		private final int issueNumber;

		private final String agentId;

		private final long seq;

		private TurnSink(int issueNumber, String agentId, long seq) {
			this.issueNumber = issueNumber;
			this.agentId = agentId;
			this.seq = seq;
		}

		@Override
		public void onEvent(ExecutionEvent event) {
			applyEvent(issueNumber, agentId, seq, event);
		}

		@Override
		public void onChunk(ExecutionChunk chunk) {
			applyChunk(issueNumber, agentId, seq, chunk);
		}

		@Override
		public void onClosed(String status, String detail) {
			finish(issueNumber, agentId, seq, status == null ? "failed" : status, detail);
		}
	}

	@FunctionalInterface
	public interface Runner {
		void start(String threadId, String message, Path workspace, Map<String, String> gitlabEnv, RunSink sink,
				AgentProfile profile);

		default void start(String threadId, String message, Path workspace, Map<String, String> gitlabEnv, RunSink sink,
				AgentProfile profile, List<URI> files) {
			start(threadId, message, workspace, gitlabEnv, sink, profile);
		}

		default void cancel(String threadId) {
		}
	}

	private static final class WorkSession {

		private String id;

		private String threadId;

		private long openedAt;

		private boolean current;
	}

	private static final class IssueTalk {

		private final int issueNumber;

		private final String agentId;

		private final Object lock = new Object();

		private final ArrayNode messages;

		private final Map<Long, List<BlockingQueue<String>>> listeners = new ConcurrentHashMap<>();

		private boolean busy;

		private boolean dirty;

		private long savedAt;

		private String threadId;

		private final List<WorkSession> sessions = new ArrayList<>();

		private IssueTalk(int issueNumber, String agentId, ArrayNode messages) {
			this.issueNumber = issueNumber;
			this.agentId = agentId;
			this.messages = messages;
		}
	}

}
