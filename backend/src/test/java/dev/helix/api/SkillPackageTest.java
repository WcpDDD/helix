package dev.helix.api;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import dev.helix.mcp.ProposalOpenApi;

import io.swagger.v3.core.util.Json;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SkillPackageTest {

	private final JsonMapper json = new JsonMapper();

	@Test
	void zipMatchesSkillStandardAndCarriesEachOpenApi() throws Exception {
		JsonNode openapi = json.readTree(Json.mapper().writeValueAsBytes(ProposalOpenApi.document()));
		Map<String, byte[]> entries = unzip(new SkillPackage().zip(openapi));

		assertThat(entries.keySet()).containsExactlyInAnyOrder("helix-openapi/SKILL.md",
				"helix-openapi/references/调用示例.md", "helix-openapi/references/openapi.json");
		String skill = text(entries.get("helix-openapi/SKILL.md"));
		assertThat(skill).startsWith("---\nname: helix-openapi\n");
		assertThat(skill).contains("GET /api/open/issues", "POST /api/open/issues/{issue}/goal",
				"GET /api/open/issues/{issue}/hitl", "POST /api/open/issues/{issue}/hitl", "POST /api/open/proposals",
				"POST /api/open/agent", "GET /api/open/agent/{id}", "GET /api/open/agent/{id}/stream");
		assertThat(skill).contains("references/openapi.json").contains("使用时机");
		JsonNode packed = json.readTree(entries.get("helix-openapi/references/openapi.json"));
		assertThat(packed.get("paths").properties().stream().map(java.util.Map.Entry::getKey)).containsExactlyInAnyOrder(
				"/api/open/issues", "/api/open/issues/{issue}/goal", "/api/open/issues/{issue}/hitl",
				"/api/open/proposals", "/api/open/agent", "/api/open/agent/{id}", "/api/open/agent/{id}/stream");
		assertThat(text(entries.get("helix-openapi/references/调用示例.md"))).contains("openapi.json");
		assertThat(new String(entries.get("helix-openapi/references/openapi.json"), StandardCharsets.UTF_8))
			.doesNotContain("glpat-")
			.doesNotContain("HELIX_MCP_TOKEN=");
	}

	@Test
	void rejectsASkillThatBreaksTheStandard() {
		assertThatThrownBy(() -> SkillPackage.pack(Map.of())).isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("SKILL.md");
		assertThatThrownBy(() -> SkillPackage.pack(skill("Other", "维护接口。适用于调用时。", "正文")))
			.hasMessageContaining("name");
		assertThatThrownBy(() -> SkillPackage.pack(skill("helix-openapi", "我来维护这些接口。", "正文")))
			.hasMessageContaining("第三人称");
		assertThatThrownBy(() -> SkillPackage.pack(skill("helix-openapi", "适".repeat(1025), "正文")))
			.hasMessageContaining("1024");
		assertThatThrownBy(() -> SkillPackage.pack(skill("helix-openapi", "维护接口。适用于调用时。", "[缺文件](missing.md)")))
			.hasMessageContaining("不存在");
		Map<String, byte[]> deep = skill("helix-openapi", "维护接口。适用于调用时。", "正文");
		deep.put("references/nested/extra.md", "深层".getBytes(StandardCharsets.UTF_8));
		assertThatThrownBy(() -> SkillPackage.pack(deep)).hasMessageContaining("下一层");
		Map<String, byte[]> escaped = skill("helix-openapi", "维护接口。适用于调用时。", "[出去](../SKILL.md)");
		assertThatThrownBy(() -> SkillPackage.pack(escaped)).hasMessageContaining("目录");
		StringBuilder longBody = new StringBuilder();
		for (int line = 0; line < 500; line++) {
			longBody.append("行\n");
		}
		assertThatThrownBy(() -> SkillPackage.pack(skill("helix-openapi", "维护接口。适用于调用时。", longBody.toString())))
			.hasMessageContaining("500");
	}

	private static Map<String, byte[]> skill(String name, String description, String body) {
		String text = "---\nname: " + name + "\ndescription: " + description + "\n---\n" + body;
		Map<String, byte[]> files = new LinkedHashMap<>();
		files.put("SKILL.md", text.getBytes(StandardCharsets.UTF_8));
		return files;
	}

	private static Map<String, byte[]> unzip(byte[] zip) throws Exception {
		Map<String, byte[]> entries = new LinkedHashMap<>();
		try (ZipInputStream input = new ZipInputStream(new ByteArrayInputStream(zip), StandardCharsets.UTF_8)) {
			ZipEntry entry;
			while ((entry = input.getNextEntry()) != null) {
				assertThat(entry.getName()).startsWith("helix-openapi/").doesNotContain("..").doesNotContain("\\");
				entries.put(entry.getName(), input.readAllBytes());
			}
		}
		return entries;
	}

	private static String text(byte[] bytes) {
		return new String(bytes, StandardCharsets.UTF_8);
	}

}
