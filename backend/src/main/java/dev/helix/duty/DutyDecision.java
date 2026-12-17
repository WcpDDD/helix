package dev.helix.duty;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 条件 agent 的结论。读不出 JSON 时视为不满足，原文留在相关内容里。 */
final class DutyDecision {

	private static final JsonMapper JSON = new JsonMapper();

	private DutyDecision() {
	}

	record Verdict(boolean met, String reason, String notes) {
	}

	static boolean wantsPull(String text) {
		String raw = text == null ? "" : text.strip();
		int start = raw.indexOf('{');
		int end = raw.lastIndexOf('}');
		if (start < 0 || end <= start) {
			return false;
		}
		try {
			JsonNode node = JSON.readTree(raw.substring(start, end + 1));
			return node.path("pull").asBoolean(false) && !node.path("met").isBoolean();
		}
		catch (RuntimeException exception) {
			return false;
		}
	}

	static Verdict read(String text) {
		String raw = text == null ? "" : text.strip();
		int start = raw.indexOf('{');
		int end = raw.lastIndexOf('}');
		if (start < 0 || end <= start) {
			return unread(raw);
		}
		try {
			JsonNode node = JSON.readTree(raw.substring(start, end + 1));
			if (!node.path("met").isBoolean()) {
				return unread(raw);
			}
			return new Verdict(node.path("met").asBoolean(), text(node, "reason"), notes(node));
		}
		catch (RuntimeException exception) {
			return unread(raw);
		}
	}

	private static Verdict unread(String raw) {
		String notes = raw.isEmpty() ? "没有输出。" : raw;
		return new Verdict(false, "判断没有给出可执行的结论。", notes);
	}

	private static String notes(JsonNode node) {
		String notes = text(node, "notes");
		if (!notes.isEmpty()) {
			return notes;
		}
		String context = text(node, "context");
		return context.isEmpty() ? text(node, "detail") : context;
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node.get(field);
		if (value == null || value.isNull()) {
			return "";
		}
		return value.isString() ? value.asText("").strip() : value.toString();
	}

}
