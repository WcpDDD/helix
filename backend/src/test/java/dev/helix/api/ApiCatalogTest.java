package dev.helix.api;

import dev.helix.mcp.ProposalOpenApi;

import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.OpenAPI;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ApiCatalogTest {

	@Test
	void publicDocumentOpensListScheduleAndCreate() throws Exception {
		OpenAPI api = ProposalOpenApi.document();

		assertThat(api.getInfo().getTitle()).isEqualTo("Helix 开放接口");
		assertThat(api.getPaths()).containsOnlyKeys("/api/open/issues", "/api/open/issues/{issue}/goal",
				"/api/open/issues/{issue}/hitl", "/api/open/proposals", "/api/open/agent", "/api/open/agent/{id}",
				"/api/open/agent/{id}/stream");
		assertThat(api.getPaths().get("/api/open/issues").getGet().getSummary()).isEqualTo("获取 issue 列表");
		assertThat(api.getPaths().get("/api/open/issues/{issue}/goal").getPost().getSummary()).isEqualTo("给 issue 调度新目标");
		assertThat(api.getPaths().get("/api/open/issues/{issue}/hitl").getGet().getSummary()).isEqualTo("查询人机确认");
		assertThat(api.getPaths().get("/api/open/issues/{issue}/hitl").getPost().getSummary()).isEqualTo("回复人机确认");
		assertThat(api.getPaths().get("/api/open/proposals").getPost().getSummary()).isEqualTo("新建提案");
		assertThat(api.getPaths().get("/api/open/agent").getPost().getSummary()).isEqualTo("交给主 agent");
		assertThat(api.getPaths().get("/api/open/agent/{id}").getGet().getSummary()).isEqualTo("查看主 agent 结果");
		assertThat(api.getPaths().get("/api/open/agent/{id}/stream").getGet().getSummary()).isEqualTo("盯着主 agent");
		String document = Json.mapper().writeValueAsString(api);
		assertThat(document).contains("背景").doesNotContain("tools/call").doesNotContain("\"/mcp\"");
	}

}
