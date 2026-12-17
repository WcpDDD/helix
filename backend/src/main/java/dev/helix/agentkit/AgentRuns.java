package dev.helix.agentkit;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 对外主 agent 请求。发起后立刻返回编号，调用方再来取状态，或者盯着事件流。
 */
public final class AgentRuns {

	private final JsonMapper json = new JsonMapper();

	private final ConcurrentMap<String, Run> runs = new ConcurrentHashMap<>();

	public AskView start(String text, Runner runner) {
		String prompt = text == null ? "" : text.strip();
		if (prompt.isEmpty()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "要说一句让这个 agent 做的事。");
		}
		Run run = new Run(UUID.randomUUID().toString());
		runs.put(run.id, run);
		try {
			runner.start(run.id, run);
		}
		catch (RuntimeException exception) {
			run.fail(message(exception));
			throw exception;
		}
		return run.view();
	}

	public AskView find(String id) {
		Run run = runs.get(key(id));
		return run == null ? null : run.view();
	}

	public void stream(String id, OutputStream out) throws IOException {
		Run run = runs.get(key(id));
		if (run == null) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "没有这个请求。");
		}
		run.stream(json, out);
	}

	public void replay(AskView view, OutputStream out) throws IOException {
		write(out, frame(json, "snapshot", view));
		write(out, frame(json, "done", view));
	}

	public static AskView fromSaved(String id, String messagesJson) {
		JsonMapper json = new JsonMapper();
		JsonNode messages;
		try {
			messages = json.readTree(messagesJson == null || messagesJson.isBlank() ? "[]" : messagesJson);
		}
		catch (RuntimeException exception) {
			return new AskView(id, "failed", "会话没有读出来。", List.of());
		}
		if (messages == null || !messages.isArray() || messages.isEmpty()) {
			return new AskView(id, "failed", "没有结果。", List.of());
		}
		JsonNode last = null;
		for (JsonNode message : messages) {
			if ("assistant".equals(message.path("role").asText(""))) {
				last = message;
			}
		}
		if (last == null) {
			return new AskView(id, "failed", "没有结果。", List.of());
		}
		String status = last.path("status").asText("");
		String text = last.path("text").asText("");
		boolean interrupted = "running".equals(status);
		if (interrupted) {
			status = "failed";
			if (text.isBlank()) {
				text = "这轮中断了。";
			}
		}
		if (!"failed".equals(status) && !"done".equals(status)) {
			status = "failed";
		}
		List<AskTool> tools = new ArrayList<>();
		JsonNode listed = last.get("tools");
		if (listed != null && listed.isArray()) {
			for (JsonNode tool : listed) {
				String toolStatus = tool.path("status").asText("done");
				if (interrupted && "running".equals(toolStatus)) {
					toolStatus = "failed";
				}
				tools.add(new AskTool(tool.path("name").asText(""), toolStatus));
			}
		}
		return new AskView(id, status, text, List.copyOf(tools));
	}

	private static String key(String id) {
		String value = id == null ? "" : id.strip();
		if (value.isEmpty()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "没有这个请求。");
		}
		return value;
	}

	private static String message(RuntimeException exception) {
		if (exception instanceof ResponseStatusException status) {
			String reason = status.getReason();
			if (reason != null && !reason.isBlank()) {
				return reason;
			}
		}
		String text = exception.getMessage();
		return text == null || text.isBlank() ? "没有完成。" : text;
	}

	private static String frame(JsonMapper json, String name, Object body) {
		return "event: " + name + "\ndata: " + json.writeValueAsString(body) + "\n\n";
	}

	private static void write(OutputStream out, String frame) throws IOException {
		out.write(frame.getBytes(StandardCharsets.UTF_8));
		out.flush();
	}

	public interface Runner {

		void start(String id, Sink sink);

	}

	public interface Sink {

		void text(String chunk);

		void tool(String name, String status);

		void finish(String status, String text, List<AskTool> tools);

	}

	public record AskTool(String name, String status) {
	}

	public record AskView(String id, String status, String text, List<AskTool> tools) {
	}

	private final class Run implements Sink {

		private final String id;

		private final ReentrantLock lock = new ReentrantLock();

		private final List<AskTool> tools = new ArrayList<>();

		private final List<Ear> ears = new ArrayList<>();

		private String status = "running";

		private String text = "";

		private boolean closed;

		private Run(String id) {
			this.id = id;
		}

		private AskView view() {
			lock.lock();
			try {
				return snapshot();
			}
			finally {
				lock.unlock();
			}
		}

		private AskView snapshot() {
			return new AskView(id, status, text, List.copyOf(tools));
		}

		@Override
		public void text(String chunk) {
			if (chunk == null || chunk.isEmpty()) {
				return;
			}
			lock.lock();
			try {
				if (closed) {
					return;
				}
				text = text + chunk;
				push("text", java.util.Map.of("text", chunk), false);
			}
			finally {
				lock.unlock();
			}
		}

		@Override
		public void tool(String name, String toolStatus) {
			String shown = name == null ? "" : name.strip();
			if (shown.isEmpty()) {
				return;
			}
			String next = toolStatus == null || toolStatus.isBlank() ? "running" : toolStatus;
			lock.lock();
			try {
				if (closed) {
					return;
				}
				int index = -1;
				for (int i = 0; i < tools.size(); i++) {
					if (shown.equals(tools.get(i).name()) && "running".equals(tools.get(i).status())) {
						index = i;
						break;
					}
				}
				AskTool tool = new AskTool(shown, next);
				if (index >= 0) {
					tools.set(index, tool);
				}
				else {
					tools.add(tool);
				}
				push("tool", java.util.Map.of("name", shown, "status", next), false);
			}
			finally {
				lock.unlock();
			}
		}

		@Override
		public void finish(String next, String full, List<AskTool> done) {
			lock.lock();
			try {
				settle(next, full, done);
			}
			finally {
				lock.unlock();
			}
		}

		private void fail(String reason) {
			lock.lock();
			try {
				settle("failed", reason, null);
			}
			finally {
				lock.unlock();
			}
		}

		private void settle(String next, String full, List<AskTool> done) {
			if (closed) {
				return;
			}
			if (full != null && !full.isBlank() && (text.isBlank() || full.length() >= text.length())) {
				text = full;
			}
			if ("failed".equals(next) && text.isBlank() && full != null && !full.isBlank()) {
				text = full;
			}
			status = "failed".equals(next) ? "failed" : "done";
			if (done != null) {
				tools.clear();
				tools.addAll(done);
			}
			else {
				for (int i = 0; i < tools.size(); i++) {
					if ("running".equals(tools.get(i).status())) {
						tools.set(i, new AskTool(tools.get(i).name(), "failed".equals(status) ? "failed" : "done"));
					}
				}
			}
			closed = true;
			push("done", snapshot(), true);
		}

		private void push(String name, Object body, boolean end) {
			String frame = frame(json, name, body);
			for (Ear ear : ears) {
				ear.push(frame, end);
			}
		}

		private void stream(JsonMapper mapper, OutputStream out) throws IOException {
			Ear ear = new Ear();
			String first;
			boolean ended;
			AskView current;
			lock.lock();
			try {
				current = snapshot();
				first = frame(mapper, "snapshot", current);
				ended = closed;
				if (!ended) {
					ears.add(ear);
				}
			}
			finally {
				lock.unlock();
			}
			try {
				write(out, first);
				if (ended) {
					write(out, frame(mapper, "done", current));
					return;
				}
				while (true) {
					Ear.Frame next = ear.poll();
					if (next == null) {
						write(out, ": ping\n\n");
						continue;
					}
					write(out, next.body());
					if (next.end()) {
						return;
					}
				}
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
			}
			finally {
				ear.close();
				lock.lock();
				try {
					ears.remove(ear);
				}
				finally {
					lock.unlock();
				}
			}
		}

	}

	private static final class Ear {

		private final ReentrantLock lock = new ReentrantLock();

		private final Condition arrived = lock.newCondition();

		private final ArrayDeque<Frame> frames = new ArrayDeque<>();

		private boolean closed;

		private void push(String body, boolean end) {
			lock.lock();
			try {
				if (closed) {
					return;
				}
				frames.add(new Frame(body, end));
				arrived.signalAll();
			}
			finally {
				lock.unlock();
			}
		}

		private Frame poll() throws InterruptedException {
			lock.lock();
			try {
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
				while (frames.isEmpty() && !closed) {
					long left = deadline - System.nanoTime();
					if (left <= 0) {
						return null;
					}
					arrived.awaitNanos(left);
				}
				return frames.poll();
			}
			finally {
				lock.unlock();
			}
		}

		private void close() {
			lock.lock();
			try {
				closed = true;
				arrived.signalAll();
			}
			finally {
				lock.unlock();
			}
		}

		private record Frame(String body, boolean end) {
		}

	}

}
