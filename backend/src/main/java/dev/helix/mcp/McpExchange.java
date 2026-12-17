package dev.helix.mcp;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Streamable HTTP 上的 MCP JSON-RPC。没有 id 的通知不回包。
 */
final class McpExchange {

	private static final JsonMapper JSON = new JsonMapper();

	private McpExchange() {
	}

	@FunctionalInterface
	interface Submit {

		String submit(String kind, String title, Map<String, String> fields);

	}

	interface Calls {

		String submit(String kind, String title, Map<String, String> fields);

		String listIssues(String state, int limit);

		String scheduleGoal(int issue, String goal);

		default String hitlStatus(int issue) {
			throw new IllegalStateException("hitl_status 没有接上。");
		}

		default String hitlReply(int issue, String reply) {
			throw new IllegalStateException("hitl_reply 没有接上。");
		}

		default String askAgent(String text) {
			throw new IllegalStateException("ask_agent 没有接上。");
		}

		default String agentResult(String id) {
			throw new IllegalStateException("agent_result 没有接上。");
		}

	}

	static JsonNode handle(JsonNode request, Submit submit) {
		return handle(request, new Calls() {

			@Override
			public String submit(String kind, String title, Map<String, String> fields) {
				return submit.submit(kind, title, fields);
			}

			@Override
			public String listIssues(String state, int limit) {
				throw new IllegalStateException("list_issues 没有接上。");
			}

			@Override
			public String scheduleGoal(int issue, String goal) {
				throw new IllegalStateException("schedule_goal 没有接上。");
			}

		});
	}

	static JsonNode handle(JsonNode request, Calls calls) {
		if (request == null || !request.isObject()) {
			return error(null, -32600, "请求不是 JSON 对象。");
		}
		JsonNode id = request.get("id");
		boolean notification = id == null || id.isNull();
		String method = text(request.get("method"));
		if (method.isEmpty()) {
			return error(id, -32600, "没有 method。");
		}
		if (method.startsWith("notifications/")) {
			return null;
		}
		if (notification) {
			return error(null, -32600, "请求没有 id。");
		}
		return switch (method) {
			case "initialize" -> result(id, initialize());
			case "ping" -> result(id, JSON.createObjectNode());
			case "tools/list" -> result(id, McpCatalog.tools());
			case "tools/call" -> result(id, call(request.get("params"), calls));
			default -> error(id, -32601, "没有这个方法。");
		};
	}

	private static ObjectNode initialize() {
		ObjectNode body = JSON.createObjectNode();
		body.put("protocolVersion", "2025-03-26");
		ObjectNode capabilities = body.putObject("capabilities");
		capabilities.putObject("tools");
		ObjectNode info = body.putObject("serverInfo");
		info.put("name", "helix");
		info.put("title", "Helix");
		info.put("version", "0.0.1");
		body.put("instructions", McpCatalog.instructions());
		return body;
	}

	private static ObjectNode call(JsonNode params, Calls calls) {
		String name = params == null ? "" : text(params.get("name"));
		JsonNode arguments = params == null ? null : params.get("arguments");
		if (arguments != null && !arguments.isNull() && !arguments.isObject()) {
			return toolError("arguments 要是对象。");
		}
		try {
			return switch (name) {
				case McpCatalog.LIST -> toolText(calls.listIssues(state(arguments), limit(arguments)), false);
				case McpCatalog.GOAL -> toolText(calls.scheduleGoal(issue(arguments), goal(arguments)), false);
				case McpCatalog.HITL -> toolText(calls.hitlStatus(issue(arguments)), false);
				case McpCatalog.REPLY -> toolText(calls.hitlReply(issue(arguments), reply(arguments)), false);
				case McpCatalog.TOOL -> toolText(calls.submit(kind(arguments), title(arguments), fields(arguments)), false);
				case McpCatalog.ASK -> toolText(calls.askAgent(prompt(arguments)), false);
				case McpCatalog.RESULT -> toolText(calls.agentResult(requestId(arguments)), false);
				default -> toolError("没有这个工具。可以用 list_issues、schedule_goal、hitl_status、hitl_reply、submit_task、ask_agent、agent_result。");
			};
		}
		catch (RuntimeException exception) {
			return toolText(failure(exception), true);
		}
	}

	private static String state(JsonNode arguments) {
		String value = arguments == null ? "" : text(arguments.get("state"));
		if (value.isEmpty()) {
			return "opened";
		}
		if (!value.equals("opened") && !value.equals("closed") && !value.equals("all")) {
			throw new IllegalArgumentException("state 只能是 opened、closed 或 all。");
		}
		return value;
	}

	private static int limit(JsonNode arguments) {
		if (arguments == null || arguments.get("limit") == null || arguments.get("limit").isNull()) {
			return 50;
		}
		JsonNode node = arguments.get("limit");
		if (!node.isIntegralNumber()) {
			throw new IllegalArgumentException("limit 要是 1 到 100 的整数。");
		}
		int value = node.intValue();
		if (value < 1 || value > 100) {
			throw new IllegalArgumentException("limit 要是 1 到 100 的整数。");
		}
		return value;
	}

	private static int issue(JsonNode arguments) {
		JsonNode node = arguments == null ? null : arguments.get("issue");
		int value = node != null && node.isIntegralNumber() ? node.intValue() : 0;
		if (value <= 0) {
			throw new IllegalArgumentException("issue 要是 GitLab issue 编号。");
		}
		return value;
	}

	private static String goal(JsonNode arguments) {
		String value = arguments == null ? "" : text(arguments.get("goal"));
		if (value.isEmpty()) {
			throw new IllegalArgumentException("goal 要写这一轮要达成的目标。");
		}
		return value;
	}

	private static String prompt(JsonNode arguments) {
		String value = arguments == null ? "" : text(arguments.get("text"));
		if (value.isEmpty()) {
			throw new IllegalArgumentException("text 要写给主 agent 的请求。");
		}
		return value;
	}

	private static String requestId(JsonNode arguments) {
		String value = arguments == null ? "" : text(arguments.get("id"));
		if (value.isEmpty()) {
			throw new IllegalArgumentException("id 要带上 ask_agent 返回的请求编号。");
		}
		return value;
	}

	private static String reply(JsonNode arguments) {
		String value = arguments == null ? "" : text(arguments.get("reply"));
		if (value.isEmpty()) {
			throw new IllegalArgumentException("reply 要写对这次确认的回复。");
		}
		return value;
	}

	private static String kind(JsonNode arguments) {
		if (arguments == null || !arguments.isObject()) {
			throw new IllegalArgumentException("arguments 要是对象，里面有 kind、title、fields。");
		}
		return text(arguments.get("kind"));
	}

	private static String title(JsonNode arguments) {
		return text(arguments.get("title"));
	}

	private static Map<String, String> fields(JsonNode arguments) {
		if (arguments == null || !arguments.isObject()) {
			throw new IllegalArgumentException("arguments 要是对象，里面有 kind、title、fields。");
		}
		JsonNode node = arguments.get("fields");
		if (node == null || node.isNull()) {
			return Map.of();
		}
		if (!node.isObject()) {
			throw new IllegalArgumentException("fields 要是对象。需求 feature 填：" + String.join("、", ProposalFields.feature())
					+ "。缺陷 bug 填：" + String.join("、", ProposalFields.bug()) + "。");
		}
		Map<String, String> fields = new LinkedHashMap<>();
		for (Map.Entry<String, JsonNode> entry : node.properties()) {
			JsonNode value = entry.getValue();
			fields.put(entry.getKey(), value == null || value.isNull() ? "" : value.asText(""));
		}
		return fields;
	}

	private static ObjectNode toolText(String text, boolean failed) {
		ObjectNode body = JSON.createObjectNode();
		ArrayNode content = body.putArray("content");
		ObjectNode part = content.addObject();
		part.put("type", "text");
		part.put("text", text);
		if (failed) {
			body.put("isError", true);
		}
		return body;
	}

	private static String failure(RuntimeException exception) {
		if (exception instanceof ResponseStatusException status) {
			String reason = status.getReason();
			if (reason != null && !reason.isBlank()) {
				return reason;
			}
			int code = status.getStatusCode().value();
			if (code == 401 || code == 403) {
				return "GitLab 身份无效。";
			}
		}
		if ((exception instanceof IllegalArgumentException || exception instanceof IllegalStateException)
				&& exception.getMessage() != null && !exception.getMessage().isBlank()) {
			return exception.getMessage();
		}
		return "没有完成。";
	}

	private static ObjectNode toolError(String text) {
		return toolText(text, true);
	}

	private static ObjectNode result(JsonNode id, JsonNode value) {
		ObjectNode body = JSON.createObjectNode();
		body.put("jsonrpc", "2.0");
		body.set("id", id);
		body.set("result", value);
		return body;
	}

	private static ObjectNode error(JsonNode id, int code, String message) {
		ObjectNode body = JSON.createObjectNode();
		body.put("jsonrpc", "2.0");
		if (id == null || id.isNull()) {
			body.putNull("id");
		}
		else {
			body.set("id", id);
		}
		ObjectNode error = body.putObject("error");
		error.put("code", code);
		error.put("message", message);
		return body;
	}

	private static String text(JsonNode node) {
		if (node == null || node.isNull()) {
			return "";
		}
		return node.asText("").strip();
	}

}
