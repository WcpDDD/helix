package dev.helix.worker;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import dev.helix.agentkit.AgentKitRuntime.RunSink;

import io.agentkit.api.execution.ExecutionChunk;
import io.agentkit.api.execution.ExecutionEvent;
import io.agentkit.api.execution.ExecutionPhase;

/** 编辑器里的多会话对话。每一路会话独立，执行仍在这张 issue 的工作区里。 */
public final class DeskBoard {

	private static final Pattern CHAT_ID = Pattern
			.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

	private static final int LISTENER_QUEUE = 256;

	private static final String OVERFLOW = "event: overflow\ndata: {}\n\n";

	private final Path root;

	private final String model;

	private final Runner runner;

	private final JsonMapper json = new JsonMapper();

	private final Map<Integer, IssueDesk> desks = new ConcurrentHashMap<>();

	public DeskBoard(Path root, String model, Runner runner) {
		this.root = root.toAbsolutePath().normalize();
		this.model = model == null ? "" : model.strip();
		this.runner = runner;
	}

	public WorkerSessions.Result list(int issue) {
		IssueDesk desk = desk(issue);
		if (desk == null) {
			return missing();
		}
		synchronized (desk.lock) {
			ObjectNode payload = json.createObjectNode();
			payload.put("model", model);
			payload.put("issue", issue);
			payload.put("workspace", "issue-" + issue);
			ArrayNode chats = payload.putArray("chats");
			for (Chat chat : desk.chats) {
				chats.add(summary(chat));
			}
			return new WorkerSessions.Result(200, json.writeValueAsString(payload));
		}
	}

	public WorkerSessions.Result create(int issue) {
		IssueDesk desk = desk(issue);
		if (desk == null) {
			return missing();
		}
		synchronized (desk.lock) {
			Chat chat = new Chat();
			chat.id = UUID.randomUUID().toString();
			chat.title = "新对话";
			chat.threadId = UUID.randomUUID().toString();
			chat.updatedAt = System.currentTimeMillis();
			chat.messages = json.createArrayNode();
			desk.chats.add(0, chat);
			save(issue, desk);
			return new WorkerSessions.Result(200, json.writeValueAsString(detail(chat)));
		}
	}

	public WorkerSessions.Result get(int issue, String id) {
		IssueDesk desk = desk(issue);
		if (desk == null) {
			return missing();
		}
		synchronized (desk.lock) {
			Chat chat = find(desk, id);
			if (chat == null) {
				return new WorkerSessions.Result(404, detail("这条对话没有。"));
			}
			return new WorkerSessions.Result(200, json.writeValueAsString(detail(chat)));
		}
	}

	public WorkerSessions.Result rename(int issue, String id, String body) {
		IssueDesk desk = desk(issue);
		if (desk == null) {
			return missing();
		}
		String title = "";
		try {
			JsonNode request = body == null || body.isBlank() ? json.createObjectNode() : json.readTree(body);
			title = request.path("title").asString("").strip();
		}
		catch (RuntimeException exception) {
			return new WorkerSessions.Result(400, detail("消息格式不对。"));
		}
		if (title.isEmpty()) {
			return new WorkerSessions.Result(400, detail("对话名称不能空。"));
		}
		if (title.length() > 40) {
			title = title.substring(0, 40);
		}
		synchronized (desk.lock) {
			Chat chat = find(desk, id);
			if (chat == null) {
				return new WorkerSessions.Result(404, detail("这条对话没有。"));
			}
			chat.title = title;
			chat.updatedAt = System.currentTimeMillis();
			save(issue, desk);
			return new WorkerSessions.Result(200, json.writeValueAsString(summary(chat)));
		}
	}

	public WorkerSessions.Result delete(int issue, String id) {
		IssueDesk desk = desk(issue);
		if (desk == null) {
			return missing();
		}
		String thread = null;
		synchronized (desk.lock) {
			Chat chat = find(desk, id);
			if (chat == null) {
				return new WorkerSessions.Result(404, detail("这条对话没有。"));
			}
			if (chat.busy) {
				thread = chat.threadId;
				chat.busy = false;
			}
			desk.chats.remove(chat);
			save(issue, desk);
		}
		if (thread != null) {
			runner.cancel(thread);
		}
		return new WorkerSessions.Result(200, "{\"deleted\":true}");
	}

	public WorkerSessions.Result send(int issue, String id, String body) {
		IssueDesk desk = desk(issue);
		if (desk == null) {
			return missing();
		}
		JsonNode request;
		try {
			request = body == null || body.isBlank() ? json.createObjectNode() : json.readTree(body);
		}
		catch (RuntimeException exception) {
			return new WorkerSessions.Result(400, detail("消息格式不对。"));
		}
		String text = request.path("text").asString("").strip();
		if (text.isEmpty()) {
			return new WorkerSessions.Result(400, detail("要说一句让这个 agent 做的事。"));
		}
		String mode = request.path("mode").asString("agent").strip();
		String context = request.path("context").asString("").strip();
		Chat chat;
		long assistant;
		String thread;
		synchronized (desk.lock) {
			chat = find(desk, id);
			if (chat == null) {
				return new WorkerSessions.Result(404, detail("这条对话没有。"));
			}
			if (chat.busy) {
				return new WorkerSessions.Result(409, detail("上一轮还在进行。"));
			}
			chat.busy = true;
			if ("新对话".equals(chat.title) || chat.title == null || chat.title.isBlank()) {
				chat.title = clip(text, 24);
			}
			assistant = appendPair(chat, text, context);
			chat.updatedAt = System.currentTimeMillis();
			thread = chat.threadId;
			save(issue, desk);
		}
		String prompt = text;
		if (!context.isEmpty()) {
			prompt = text + "\n\n" + context;
		}
		if ("ask".equals(mode)) {
			prompt = "这一轮只回答和查看，不要改文件，不要执行会改动工作区的命令。\n\n" + prompt;
		}
		Path workspace = workspace(issue);
		List<java.net.URI> files = attachments(workspace, request.path("files"));
		if (!files.isEmpty()) {
			StringBuilder listed = new StringBuilder("\n\n用户附上了这些工作区文件：\n");
			for (java.net.URI file : files) {
				listed.append("- ").append(workspace.relativize(Path.of(file))).append('\n');
			}
			prompt = prompt + listed;
		}
		try {
			runner.start(thread, prompt, workspace, new TurnSink(issue, chat.id, assistant), files);
		}
		catch (RuntimeException exception) {
			finish(issue, chat.id, assistant, "failed", safe(exception.getMessage()));
		}
		synchronized (desk.lock) {
			ObjectNode payload = json.createObjectNode();
			payload.set("user", copy(message(chat, assistant - 1)));
			payload.set("assistant", copy(message(chat, assistant)));
			payload.put("title", chat.title);
			return new WorkerSessions.Result(200, json.writeValueAsString(payload));
		}
	}

	public void release(int issue) {
		desk(issue);
		IssueDesk desk = desks.remove(issue);
		if (desk != null) {
			synchronized (desk.lock) {
				for (Chat chat : desk.chats) {
					if (chat.busy && chat.threadId != null && !chat.threadId.isBlank()) {
						runner.cancel(chat.threadId);
					}
					chat.busy = false;
				}
			}
		}
		IssueWorkspace.deleteTree(file(issue));
	}

	public WorkerSessions.Result stop(int issue, String id) {
		IssueDesk desk = desk(issue);
		if (desk == null) {
			return missing();
		}
		String thread = null;
		synchronized (desk.lock) {
			Chat chat = find(desk, id);
			if (chat == null || !chat.busy) {
				return new WorkerSessions.Result(409, detail("这一轮没有在进行。"));
			}
			thread = chat.threadId;
			ObjectNode running = null;
			for (JsonNode node : chat.messages) {
				if ("assistant".equals(node.path("role").asString("")) && "running".equals(node.path("status").asString(""))
						&& node instanceof ObjectNode message) {
					running = message;
				}
			}
			if (running != null) {
				if (joined(running, "text").isEmpty()) {
					appendText(chat, running, "text", "这轮被终止了。");
				}
				running.put("status", "failed");
				publish(chat, running.path("seq").asLong(), "done", statusNode("failed"));
			}
			chat.busy = false;
			chat.updatedAt = System.currentTimeMillis();
			save(issue, desk);
		}
		if (thread != null && !thread.isBlank()) {
			runner.cancel(thread);
			synchronized (desk.lock) {
				Chat chat = find(desk, id);
				if (chat != null) {
					chat.threadId = UUID.randomUUID().toString();
					save(issue, desk);
				}
			}
		}
		return new WorkerSessions.Result(200, "{\"stopped\":true}");
	}

	public WorkerSessions.Result content(int issue, String id, long seq) {
		IssueDesk desk = desk(issue);
		if (desk == null) {
			return missing();
		}
		synchronized (desk.lock) {
			Chat chat = find(desk, id);
			if (chat == null) {
				return new WorkerSessions.Result(404, detail("这条对话没有。"));
			}
			ObjectNode message = message(chat, seq);
			if (message == null) {
				return new WorkerSessions.Result(404, detail("这条对话没有。"));
			}
			return new WorkerSessions.Result(200, json.writeValueAsString(copy(message)));
		}
	}

	public void writeStream(int issue, String id, long seq, OutputStream out) throws IOException {
		IssueDesk desk = desk(issue);
		if (desk == null) {
			throw new WorkspaceException("这张 issue 还没有工作区。");
		}
		BlockingQueue<String> queue = new LinkedBlockingQueue<>(LISTENER_QUEUE);
		String snapshot;
		boolean live;
		Chat chat;
		synchronized (desk.lock) {
			chat = find(desk, id);
			if (chat == null) {
				throw new WorkspaceException("这条对话没有。");
			}
			ObjectNode message = message(chat, seq);
			if (message == null) {
				throw new WorkspaceException("这条对话没有。");
			}
			snapshot = frame("snapshot", copy(message));
			live = "running".equals(message.path("status").asString(""));
			if (live) {
				chat.listeners.computeIfAbsent(seq, key -> new ArrayList<>()).add(queue);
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
			synchronized (desk.lock) {
				List<BlockingQueue<String>> queues = chat.listeners.get(seq);
				if (queues != null) {
					queues.remove(queue);
				}
			}
		}
	}

	static boolean chatId(String id) {
		return id != null && CHAT_ID.matcher(id).matches();
	}

	private IssueDesk desk(int issue) {
		if (issue <= 0 || workspace(issue) == null) {
			return null;
		}
		return desks.computeIfAbsent(issue, this::load);
	}

	private Path workspace(int issue) {
		Path space = root.resolve("issue-" + issue).normalize();
		if (!space.startsWith(root) || !Files.exists(space.resolve(".git"))) {
			return null;
		}
		return space;
	}

	private IssueDesk load(int issue) {
		IssueDesk desk = new IssueDesk();
		Path file = file(issue);
		if (!Files.isRegularFile(file)) {
			return desk;
		}
		try {
			JsonNode tree = json.readTree(Files.readString(file));
			for (JsonNode node : tree.path("chats")) {
				if (!(node instanceof ObjectNode source)) {
					continue;
				}
				Chat chat = new Chat();
				chat.id = source.path("id").asString("");
				chat.title = source.path("title").asString("新对话");
				chat.threadId = source.path("threadId").asString("");
				if (chat.threadId.isBlank()) {
					chat.threadId = UUID.randomUUID().toString();
				}
				chat.updatedAt = source.path("updatedAt").asLong();
				chat.messages = source.path("messages") instanceof ArrayNode messages ? messages : json.createArrayNode();
				for (JsonNode message : chat.messages) {
					if ("running".equals(message.path("status").asString("")) && message instanceof ObjectNode item) {
						item.put("status", "failed");
					}
				}
				if (!chat.id.isBlank()) {
					desk.chats.add(chat);
				}
			}
		}
		catch (IOException | RuntimeException exception) {
			return new IssueDesk();
		}
		return desk;
	}

	private void save(int issue, IssueDesk desk) {
		try {
			Path file = file(issue);
			Files.createDirectories(file.getParent());
			ObjectNode payload = json.createObjectNode();
			ArrayNode chats = payload.putArray("chats");
			for (Chat chat : desk.chats) {
				ObjectNode item = chats.addObject();
				item.put("id", chat.id);
				item.put("title", chat.title);
				item.put("threadId", chat.threadId);
				item.put("updatedAt", chat.updatedAt);
				item.set("messages", chat.messages);
			}
			Path temp = file.resolveSibling(file.getFileName() + ".tmp");
			Files.writeString(temp, json.writeValueAsString(payload));
			Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		}
		catch (IOException exception) {
			System.out.println("编辑器会话没有写上");
		}
	}

	private Path file(int issue) {
		return root.resolve("desk-chats").resolve("issue-" + issue + ".json");
	}

	private ObjectNode summary(Chat chat) {
		ObjectNode item = json.createObjectNode();
		item.put("id", chat.id);
		item.put("title", chat.title == null || chat.title.isBlank() ? "新对话" : chat.title);
		item.put("updatedAt", chat.updatedAt);
		item.put("busy", chat.busy);
		item.put("count", chat.messages.size());
		return item;
	}

	private ObjectNode detail(Chat chat) {
		ObjectNode item = summary(chat);
		ArrayNode messages = item.putArray("messages");
		for (JsonNode message : chat.messages) {
			messages.add(copy(message));
		}
		return item;
	}

	private long appendPair(Chat chat, String text, String context) {
		long userSeq = chat.nextSeq();
		ObjectNode user = chat.messages.addObject();
		user.put("seq", userSeq);
		user.put("role", "user");
		user.put("status", "done");
		user.put("createdAt", System.currentTimeMillis());
		ArrayNode parts = user.putArray("parts");
		ObjectNode textPart = parts.addObject();
		textPart.put("kind", "text");
		textPart.put("text", text);
		if (context != null && !context.isBlank()) {
			ObjectNode note = parts.addObject();
			note.put("kind", "context");
			note.put("text", context);
		}
		long assistant = userSeq + 1;
		ObjectNode reply = chat.messages.addObject();
		reply.put("seq", assistant);
		reply.put("role", "assistant");
		reply.put("status", "running");
		reply.put("createdAt", System.currentTimeMillis());
		reply.putArray("parts");
		return assistant;
	}

	private void applyChunk(int issue, String chatId, long seq, ExecutionChunk chunk) {
		if (chunk == null) {
			return;
		}
		IssueDesk desk = desks.get(issue);
		if (desk == null) {
			return;
		}
		synchronized (desk.lock) {
			Chat chat = find(desk, chatId);
			if (chat == null) {
				return;
			}
			ObjectNode message = running(chat, seq);
			if (message == null) {
				return;
			}
			if (chunk.reasoning() != null && !chunk.reasoning().isEmpty()) {
				appendText(chat, message, "thinking", chunk.reasoning());
			}
			if (chunk.text() != null && !chunk.text().isEmpty()) {
				appendText(chat, message, "text", chunk.text());
			}
		}
	}

	private void applyEvent(int issue, String chatId, long seq, ExecutionEvent event) {
		if (event == null) {
			return;
		}
		if (event instanceof ExecutionEvent.ToolStarted started) {
			toolStarted(issue, chatId, seq, started);
			return;
		}
		if (event instanceof ExecutionEvent.ToolFinished finished) {
			toolFinished(issue, chatId, seq, finished);
			return;
		}
		if (event instanceof ExecutionEvent.TurnFinished finished) {
			turnText(issue, chatId, seq, finished.assistantText());
			return;
		}
		if (event instanceof ExecutionEvent.MaxTurnsReached) {
			finish(issue, chatId, seq, "failed", "已经到达轮次上限。");
			return;
		}
		if (event instanceof ExecutionEvent.RunEnded ended) {
			String status = ended.phase() == ExecutionPhase.COMPLETED ? "done" : "failed";
			String detail = ended.phase() == ExecutionPhase.COMPLETED ? null : ended.failureMessage();
			if ((detail == null || detail.isBlank()) && ended.assistantText() != null && !ended.assistantText().isBlank()) {
				turnText(issue, chatId, seq, ended.assistantText());
			}
			finish(issue, chatId, seq, status, detail);
		}
	}

	private void toolStarted(int issue, String chatId, long seq, ExecutionEvent.ToolStarted started) {
		IssueDesk desk = desks.get(issue);
		if (desk == null) {
			return;
		}
		synchronized (desk.lock) {
			Chat chat = find(desk, chatId);
			if (chat == null) {
				return;
			}
			ObjectNode message = running(chat, seq);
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
			publish(chat, seq, "tool", tool);
			save(issue, desk);
		}
	}

	private void toolFinished(int issue, String chatId, long seq, ExecutionEvent.ToolFinished finished) {
		IssueDesk desk = desks.get(issue);
		if (desk == null) {
			return;
		}
		synchronized (desk.lock) {
			Chat chat = find(desk, chatId);
			if (chat == null) {
				return;
			}
			ObjectNode message = running(chat, seq);
			if (message == null) {
				return;
			}
			String id = finished.toolCallId() == null ? "" : finished.toolCallId();
			for (JsonNode part : parts(message)) {
				if ("tool".equals(part.path("kind").asString("")) && id.equals(part.path("id").asString(""))) {
					ObjectNode tool = (ObjectNode) part;
					tool.put("status", "done");
					tool.put("observation", finished.observation() == null ? "" : finished.observation());
					publish(chat, seq, "tool", tool);
					break;
				}
			}
			save(issue, desk);
		}
	}

	private void turnText(int issue, String chatId, long seq, String assistantText) {
		if (assistantText == null || assistantText.isBlank()) {
			return;
		}
		IssueDesk desk = desks.get(issue);
		if (desk == null) {
			return;
		}
		synchronized (desk.lock) {
			Chat chat = find(desk, chatId);
			if (chat == null) {
				return;
			}
			ObjectNode message = running(chat, seq);
			if (message == null) {
				return;
			}
			String current = joined(message, "text");
			if (assistantText.equals(current)) {
				return;
			}
			if (current.isEmpty()) {
				appendText(chat, message, "text", assistantText);
			}
			else if (assistantText.startsWith(current)) {
				String extra = assistantText.substring(current.length());
				if (!extra.isEmpty()) {
					appendText(chat, message, "text", extra);
				}
			}
			save(issue, desk);
		}
	}

	private void finish(int issue, String chatId, long seq, String status, String detail) {
		IssueDesk desk = desks.get(issue);
		if (desk == null) {
			return;
		}
		synchronized (desk.lock) {
			Chat chat = find(desk, chatId);
			if (chat == null) {
				return;
			}
			ObjectNode message = message(chat, seq);
			if (message == null || !"running".equals(message.path("status").asString(""))) {
				chat.busy = false;
				return;
			}
			if (detail != null && !detail.isBlank() && joined(message, "text").isEmpty()) {
				appendText(chat, message, "text", safe(detail));
			}
			message.put("status", status);
			chat.busy = false;
			chat.updatedAt = System.currentTimeMillis();
			publish(chat, seq, "done", statusNode(status));
			save(issue, desk);
		}
	}

	private void appendText(Chat chat, ObjectNode message, String kind, String delta) {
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
		publish(chat, message.path("seq").asLong(), kind, payload);
	}

	private static ObjectNode openText(ArrayNode parts, String kind) {
		for (int i = parts.size() - 1; i >= 0; i--) {
			JsonNode prev = parts.get(i);
			String prevKind = prev.path("kind").asString("");
			if ("tool".equals(prevKind) || "file".equals(prevKind) || "context".equals(prevKind)) {
				return null;
			}
			if (kind.equals(prevKind) && prev instanceof ObjectNode node) {
				return node;
			}
		}
		return null;
	}

	private void publish(Chat chat, long seq, String event, JsonNode data) {
		List<BlockingQueue<String>> queues = chat.listeners.get(seq);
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
	}

	private String frame(String event, JsonNode data) {
		return "event: " + event + "\ndata: " + json.writeValueAsString(data) + "\n\n";
	}

	private ObjectNode statusNode(String status) {
		ObjectNode node = json.createObjectNode();
		node.put("status", status);
		return node;
	}

	private static Chat find(IssueDesk desk, String id) {
		if (id == null) {
			return null;
		}
		for (Chat chat : desk.chats) {
			if (id.equals(chat.id)) {
				return chat;
			}
		}
		return null;
	}

	private static ObjectNode message(Chat chat, long seq) {
		for (JsonNode node : chat.messages) {
			if (node.path("seq").asLong() == seq && node instanceof ObjectNode message) {
				return message;
			}
		}
		return null;
	}

	private static ObjectNode running(Chat chat, long seq) {
		ObjectNode message = message(chat, seq);
		if (message == null || !"running".equals(message.path("status").asString(""))) {
			return null;
		}
		return message;
	}

	private ObjectNode copy(JsonNode node) {
		if (node == null) {
			return json.createObjectNode();
		}
		return (ObjectNode) node.deepCopy();
	}

	private static ArrayNode parts(ObjectNode message) {
		JsonNode parts = message.get("parts");
		if (parts instanceof ArrayNode array) {
			return array;
		}
		return message.putArray("parts");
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

	private static String clip(String text, int limit) {
		String stripped = text == null ? "" : text.strip().replaceAll("\\s+", " ");
		return stripped.length() <= limit ? stripped : stripped.substring(0, limit);
	}

	private static String safe(String message) {
		if (message == null || message.isBlank()) {
			return "这轮没有开始。";
		}
		String lower = message.toLowerCase();
		if (message.contains("还没配")) {
			return message.length() > 180 ? message.substring(0, 180) : message;
		}
		if (lower.contains("glpat-") || lower.contains("bearer ") || lower.contains("api_key")
				|| message.contains("Authorization")) {
			return "这轮没有开始。";
		}
		return message.length() > 180 ? message.substring(0, 180) : message;
	}

	private static void write(OutputStream out, String frame) throws IOException {
		out.write(frame.getBytes(StandardCharsets.UTF_8));
		out.flush();
	}

	private static WorkerSessions.Result missing() {
		return new WorkerSessions.Result(404, detail("这张 issue 还没有工作区。"));
	}

	private static String detail(String message) {
		return "{\"detail\":\"" + message.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
	}

	public interface Runner {
		void start(String threadId, String message, Path workspace, RunSink sink);

		default void start(String threadId, String message, Path workspace, RunSink sink, java.util.List<java.net.URI> files) {
			start(threadId, message, workspace, sink);
		}

		void cancel(String threadId);
	}

	private static java.util.List<java.net.URI> attachments(Path workspace, JsonNode files) {
		java.util.List<java.net.URI> attached = new java.util.ArrayList<>();
		if (workspace == null || files == null || !files.isArray()) {
			return attached;
		}
		Path root = workspace.toAbsolutePath().normalize();
		for (JsonNode file : files) {
			String relative = file.path("path").asString("").replace('\\', '/').strip();
			if (relative.isEmpty() || relative.startsWith("/") || relative.contains("..")) {
				continue;
			}
			Path resolved = root.resolve(relative).normalize();
			if (!resolved.startsWith(root) || !java.nio.file.Files.isRegularFile(resolved)) {
				continue;
			}
			attached.add(resolved.toUri());
		}
		return attached;
	}

	private final class TurnSink implements RunSink {
		private final int issue;
		private final String chatId;
		private final long seq;

		private TurnSink(int issue, String chatId, long seq) {
			this.issue = issue;
			this.chatId = chatId;
			this.seq = seq;
		}

		@Override
		public void onEvent(ExecutionEvent event) {
			applyEvent(issue, chatId, seq, event);
		}

		@Override
		public void onChunk(ExecutionChunk chunk) {
			applyChunk(issue, chatId, seq, chunk);
		}

		@Override
		public void onClosed(String status, String detail) {
			finish(issue, chatId, seq, status == null ? "failed" : status, detail);
		}
	}

	private static final class IssueDesk {
		private final Object lock = new Object();
		private final List<Chat> chats = new ArrayList<>();
	}

	private static final class Chat {
		private String id;
		private String title;
		private String threadId;
		private long updatedAt;
		private boolean busy;
		private ArrayNode messages;
		private final Map<Long, List<BlockingQueue<String>>> listeners = new ConcurrentHashMap<>();

		private long nextSeq() {
			long max = 0;
			for (JsonNode node : messages) {
				max = Math.max(max, node.path("seq").asLong());
			}
			return max + 1;
		}
	}
}
