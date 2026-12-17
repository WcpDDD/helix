package dev.helix.api;

import dev.helix.mcp.McpGuide;
import dev.helix.mcp.McpProperties;
import dev.helix.mcp.ProposalOpenApi;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.stereotype.Component;

import io.swagger.v3.core.util.Json;

@Component
public class ApiCatalog {

	private final McpProperties mcp;

	private final JsonMapper json = new JsonMapper();

	public ApiCatalog(McpProperties mcp) {
		this.mcp = mcp;
	}

	public Document document() {
		return new Document(McpGuide.connection(mcp.bearer()), openapi());
	}

	public JsonNode openapi() {
		try {
			return json.readTree(Json.mapper().writeValueAsBytes(ProposalOpenApi.document()));
		}
		catch (Exception exception) {
			throw new IllegalStateException("OpenAPI 没有生成。", exception);
		}
	}

	public record Document(McpGuide.Connection mcp, JsonNode openapi) {
	}

}
