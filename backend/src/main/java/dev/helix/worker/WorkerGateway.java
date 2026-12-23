package dev.helix.worker;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

import com.sun.net.httpserver.HttpExchange;

public final class WorkerGateway {

	private WorkerGateway() {
	}

	public static void handle(HttpExchange exchange, WorkerSessions sessions) throws IOException {
		handle(exchange, sessions, null, null);
	}

	public static void handle(HttpExchange exchange, WorkerSessions sessions, CodeDesk code) throws IOException {
		handle(exchange, sessions, code, null);
	}

	public static void handle(HttpExchange exchange, WorkerSessions sessions, CodeDesk code, DeskBoard desk)
			throws IOException {
		handle(exchange, sessions, code, desk, null);
	}

	public static void handle(HttpExchange exchange, WorkerSessions sessions, CodeDesk code, DeskBoard desk,
			IssueHold hold) throws IOException {
		String method = exchange.getRequestMethod();
		String path = exchange.getRequestURI().getPath();
		try {
			if (hold != null && "/workspaces".equals(path) && "GET".equals(method)) {
				reply(exchange, hold.list());
				return;
			}
			if (hold != null && path.startsWith("/workspaces/") && path.endsWith("/release") && "POST".equals(method)) {
				exchange.getRequestBody().readAllBytes();
				String[] bits = path.split("/");
				if (bits.length != 4) {
					write(exchange, 404, "{\"detail\":\"没有这个接口。\"}");
					return;
				}
				reply(exchange, hold.release(Integer.parseInt(bits[2])));
				return;
			}
			if ("/sessions".equals(path)) {
				if (!"POST".equals(method)) {
					write(exchange, 405, "");
					return;
				}
				String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				reply(exchange, sessions.accept(request));
				return;
			}
			String[] bits = path.split("/");
			if (bits.length < 3 || !"sessions".equals(bits[1])) {
				write(exchange, 404, "{\"detail\":\"没有这个接口。\"}");
				return;
			}
			int issue = Integer.parseInt(bits[2]);
			if (bits.length == 4 && "code".equals(bits[3]) && "POST".equals(method)) {
				if (code == null) {
					write(exchange, 503, "{\"detail\":\"" + CodeDesk.ABSENT + "\"}");
					return;
				}
				String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				reply(exchange, code.open(issue, base(request)));
				return;
			}
			if (bits.length == 4 && "spec".equals(bits[3])) {
				if ("GET".equals(method)) {
					reply(exchange, sessions.spec(issue));
					return;
				}
				if ("PUT".equals(method)) {
					String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
					reply(exchange, sessions.saveSpec(issue, request));
					return;
				}
				write(exchange, 405, "");
				return;
			}
			if (bits.length >= 4 && "desk".equals(bits[3])) {
				desk(exchange, desk, issue, bits, method);
				return;
			}
			String agent = agent(exchange);
			if (bits.length == 4 && "work-sessions".equals(bits[3]) && "GET".equals(method)) {
				reply(exchange, sessions.workSessions(issue, agent));
				return;
			}
			if (bits.length == 4 && "work-sessions".equals(bits[3]) && "POST".equals(method)) {
				exchange.getRequestBody().readAllBytes();
				reply(exchange, sessions.openWork(issue, agent));
				return;
			}
			if (bits.length == 4 && "stop".equals(bits[3]) && "POST".equals(method)) {
				exchange.getRequestBody().readAllBytes();
				reply(exchange, sessions.stop(issue, agent));
				return;
			}
			if (bits.length == 4 && "messages".equals(bits[3]) && "POST".equals(method)) {
				String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				reply(exchange, sessions.send(issue, agent, request));
				return;
			}
			if (bits.length == 4 && "conversations".equals(bits[3]) && "GET".equals(method)) {
				Long cursor;
				try {
					cursor = before(exchange);
				}
				catch (NumberFormatException exception) {
					write(exchange, 400, "{\"detail\":\"对话位置不对。\"}");
					return;
				}
				reply(exchange, sessions.list(issue, agent, cursor));
				return;
			}
			if (bits.length == 5 && "conversations".equals(bits[3]) && "GET".equals(method)) {
				reply(exchange, sessions.content(issue, agent, Long.parseLong(bits[4])));
				return;
			}
			if (bits.length == 6 && "conversations".equals(bits[3]) && "stream".equals(bits[5]) && "GET".equals(method)) {
				WorkerSessions.Result probe = sessions.content(issue, agent, Long.parseLong(bits[4]));
				if (probe.status() != 200) {
					reply(exchange, probe);
					return;
				}
				stream(exchange, sessions, issue, agent, Long.parseLong(bits[4]));
				return;
			}
			if (bits.length == 4 && "files".equals(bits[3]) && "GET".equals(method)) {
				reply(exchange, sessions.file(issue, agent, query(exchange, "path")));
				return;
			}
			write(exchange, 405, "");
		}
		catch (NumberFormatException exception) {
			write(exchange, 400, "{\"detail\":\"issue 编号不对。\"}");
		}
		catch (WorkspaceException exception) {
			write(exchange, 404, "{\"detail\":\"" + escape(exception.getMessage()) + "\"}");
		}
		catch (RuntimeException exception) {
			write(exchange, 503, "{\"detail\":\"对话没有读到。\"}");
		}
	}

	private static void desk(HttpExchange exchange, DeskBoard desk, int issue, String[] bits, String method)
			throws IOException {
		if (desk == null) {
			write(exchange, 503, "{\"detail\":\"编辑器会话没有起来。\"}");
			return;
		}
		if (bits.length == 4 && "GET".equals(method)) {
			reply(exchange, desk.list(issue));
			return;
		}
		if (bits.length == 4 && "POST".equals(method)) {
			exchange.getRequestBody().readAllBytes();
			reply(exchange, desk.create(issue));
			return;
		}
		if (bits.length < 5 || !DeskBoard.chatId(bits[4])) {
			write(exchange, 400, "{\"detail\":\"对话编号不对。\"}");
			return;
		}
		String id = bits[4];
		if (bits.length == 5 && "GET".equals(method)) {
			reply(exchange, desk.get(issue, id));
			return;
		}
		if (bits.length == 5 && "DELETE".equals(method)) {
			reply(exchange, desk.delete(issue, id));
			return;
		}
		if (bits.length == 6 && "rename".equals(bits[5]) && "POST".equals(method)) {
			String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			reply(exchange, desk.rename(issue, id, request));
			return;
		}
		if (bits.length == 6 && "messages".equals(bits[5]) && "POST".equals(method)) {
			String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			reply(exchange, desk.send(issue, id, request));
			return;
		}
		if (bits.length == 6 && "stop".equals(bits[5]) && "POST".equals(method)) {
			exchange.getRequestBody().readAllBytes();
			reply(exchange, desk.stop(issue, id));
			return;
		}
		if (bits.length == 7 && "messages".equals(bits[5]) && "GET".equals(method)) {
			reply(exchange, desk.content(issue, id, Long.parseLong(bits[6])));
			return;
		}
		if (bits.length == 8 && "messages".equals(bits[5]) && "stream".equals(bits[7]) && "GET".equals(method)) {
			long seq = Long.parseLong(bits[6]);
			WorkerSessions.Result probe = desk.content(issue, id, seq);
			if (probe.status() != 200) {
				reply(exchange, probe);
				return;
			}
			exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
			exchange.getResponseHeaders().set("Cache-Control", "no-cache");
			exchange.sendResponseHeaders(200, 0);
			try (OutputStream out = exchange.getResponseBody()) {
				desk.writeStream(issue, id, seq, out);
			}
			return;
		}
		write(exchange, 405, "");
	}

	private static void stream(HttpExchange exchange, WorkerSessions sessions, int issue, String agent, long seq) throws IOException {
		exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
		exchange.getResponseHeaders().set("Cache-Control", "no-cache");
		exchange.sendResponseHeaders(200, 0);
		try (OutputStream out = exchange.getResponseBody()) {
			sessions.stream(issue, agent, seq, out);
		}
	}

	private static String base(String request) {
		String marker = "\"base\"";
		int key = request.indexOf(marker);
		if (key < 0) {
			return "";
		}
		int colon = request.indexOf(':', key + marker.length());
		int quote = request.indexOf('"', colon + 1);
		int end = request.indexOf('"', quote + 1);
		if (colon < 0 || quote < 0 || end < 0) {
			return "";
		}
		return request.substring(quote + 1, end);
	}

	private static String agent(HttpExchange exchange) {
		String value = query(exchange, "agent");
		return value == null ? "" : value;
	}

	private static Long before(HttpExchange exchange) {
		String value = query(exchange, "before");
		if (value == null || value.isBlank()) {
			return null;
		}
		return Long.valueOf(value);
	}

	private static String query(HttpExchange exchange, String name) {
		String raw = exchange.getRequestURI().getRawQuery();
		if (raw == null) {
			return null;
		}
		for (String pair : raw.split("&")) {
			int mark = pair.indexOf('=');
			String key = mark < 0 ? pair : pair.substring(0, mark);
			if (!name.equals(URLDecoder.decode(key, StandardCharsets.UTF_8))) {
				continue;
			}
			String value = mark < 0 ? "" : pair.substring(mark + 1);
			return URLDecoder.decode(value, StandardCharsets.UTF_8);
		}
		return null;
	}

	private static void reply(HttpExchange exchange, WorkerSessions.Result result) throws IOException {
		byte[] body = result.body().getBytes(StandardCharsets.UTF_8);
		String type = result.body().isBlank() ? "text/plain; charset=utf-8" : "application/json; charset=utf-8";
		exchange.getResponseHeaders().set("Content-Type", type);
		exchange.sendResponseHeaders(result.status(), body.length);
		exchange.getResponseBody().write(body);
		exchange.close();
	}

	private static void write(HttpExchange exchange, int status, String body) throws IOException {
		reply(exchange, new WorkerSessions.Result(status, body));
	}

	private static String escape(String message) {
		String text = message == null || message.isBlank() ? "对话没有读到。" : message;
		return text.replace("\\", "\\\\").replace("\"", "\\\"");
	}

}
