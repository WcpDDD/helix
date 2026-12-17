package dev.helix.mcp;

import java.util.List;

/**
 * 给维护者看的 MCP 连接说明。字段名和工具目录是同一份。
 */
public final class McpGuide {

	public record Connection(String path, String token, boolean configured, String protocol, String tool,
			String instructions, List<String> featureFields, List<String> bugFields, String example) {
	}

	private McpGuide() {
	}

	public static Connection connection(String token) {
		String value = token == null ? "" : token.strip();
		List<String> feature = List.copyOf(ProposalFields.feature());
		List<String> bug = List.copyOf(ProposalFields.bug());
		return new Connection("/mcp", value, !value.isBlank(), "JSON-RPC 2.0",
				McpCatalog.LIST + "、" + McpCatalog.GOAL + "、" + McpCatalog.HITL + "、" + McpCatalog.REPLY + "、" + McpCatalog.TOOL
						+ "、" + McpCatalog.ASK + "、" + McpCatalog.RESULT,
				McpCatalog.instructions(), feature, bug, example(value, feature));
	}

	private static String example(String token, List<String> feature) {
		String bearer = token.isBlank() ? "<HELIX_MCP_TOKEN>" : token;
		StringBuilder fields = new StringBuilder();
		for (String name : feature) {
			if (!fields.isEmpty()) {
				fields.append(',');
			}
			fields.append('"').append(name).append("\":\"…\"");
		}
		return """
				POST /mcp
				Authorization: Bearer %s
				Content-Type: application/json

				{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"helix-docs","version":"0"}}}

				{"jsonrpc":"2.0","id":2,"method":"tools/list"}

				{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"list_issues","arguments":{"state":"opened","limit":50}}}

				{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"schedule_goal","arguments":{"issue":239,"goal":"这一轮要达成的目标"}}}

				{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"hitl_status","arguments":{"issue":239}}}

				{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"hitl_reply","arguments":{"issue":239,"reply":"按这个结论继续"}}}

				{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"submit_task","arguments":{"kind":"feature","title":"一句话标题","fields":{%s}}}}

				{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"ask_agent","arguments":{"text":"交给主 agent 的一句话"}}}

				{"jsonrpc":"2.0","id":9,"method":"tools/call","params":{"name":"agent_result","arguments":{"id":"ask_agent 返回的 id"}}}
				""".formatted(bearer, fields).strip();
	}

}
