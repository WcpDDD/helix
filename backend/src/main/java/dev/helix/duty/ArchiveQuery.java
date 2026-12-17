package dev.helix.duty;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 执行 agent 整段回复如果只是一个 query 对象，就去时序库查，而不是当成最终结果。 */
final class ArchiveQuery {

	private static final JsonMapper JSON = new JsonMapper();

	private ArchiveQuery() {
	}

	record Request(String bucket, long afterTime, long afterSeq, long beforeTime, String sender, String text, int limit) {
	}

	static Request read(String raw) {
		String text = raw == null ? "" : raw.strip();
		if (!text.startsWith("{") || !text.endsWith("}")) {
			return null;
		}
		try {
			JsonNode node = JSON.readTree(text);
			JsonNode query = node.get("query");
			if (query == null || !query.isObject() || node.path("met").isBoolean()) {
				return null;
			}
			int limit = query.path("limit").asInt(30);
			return new Request(query.path("bucket").asText(""), query.path("afterTime").asLong(0),
					query.path("afterSeq").asLong(0), query.path("beforeTime").asLong(0), query.path("sender").asText(""),
					query.path("text").asText(""), limit);
		}
		catch (RuntimeException exception) {
			return null;
		}
	}

}
