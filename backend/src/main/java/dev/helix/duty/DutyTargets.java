package dev.helix.duty;

import java.util.LinkedHashSet;
import java.util.List;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

final class DutyTargets {

	private static final JsonMapper JSON = new JsonMapper();

	private DutyTargets() {
	}

	static List<String> read(List<String> raw) {
		if (raw == null || raw.isEmpty()) {
			return List.of();
		}
		LinkedHashSet<String> ids = new LinkedHashSet<>();
		for (String rawId : raw) {
			if (rawId == null || rawId.isBlank()) {
				continue;
			}
			ids.add(rawId.strip());
		}
		return List.copyOf(ids);
	}

	static String write(List<String> ids) {
		return JSON.writeValueAsString(ids == null ? List.of() : ids);
	}

	static List<String> parse(String json) {
		if (json == null || json.isBlank()) {
			return List.of();
		}
		try {
			List<String> ids = JSON.readValue(json, new TypeReference<List<String>>() {
			});
			return read(ids);
		}
		catch (RuntimeException exception) {
			return List.of();
		}
	}

}
