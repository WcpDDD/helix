package dev.helix.mcp;

import java.math.BigDecimal;
import java.util.List;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.SpecVersion;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.PathParameter;
import io.swagger.v3.oas.models.parameters.QueryParameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

/**
 * 对外的 OpenAPI。这是一套 HTTP 接口，不经过 MCP。
 */
public final class ProposalOpenApi {

	private ProposalOpenApi() {
	}

	public static OpenAPI document() {
		OpenAPI api = new OpenAPI(SpecVersion.V30);
		api.setInfo(new Info().title("Helix 开放接口").version("1")
				.description("获取 issue 列表、给 issue 调度新目标、查询并回复人机确认、新建提案、把请求交给主 agent 并查看结果。请求头带 Authorization: Bearer。"));
		api.setComponents(new Components().addSecuritySchemes("bearer",
				new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("HELIX_MCP_TOKEN")));
		api.path("/api/open/issues", new PathItem().get(listIssues()));
		api.path("/api/open/issues/{issue}/goal", new PathItem().post(scheduleGoal()));
		api.path("/api/open/issues/{issue}/hitl", new PathItem().get(hitlStatus()).post(hitlReply()));
		api.path("/api/open/proposals", new PathItem().post(createProposal()));
		api.path("/api/open/agent", new PathItem().post(askAgent()));
		api.path("/api/open/agent/{id}", new PathItem().get(agentResult()));
		api.path("/api/open/agent/{id}/stream", new PathItem().get(agentStream()));
		return api;
	}

	private static Operation listIssues() {
		Operation operation = operation("listIssues", "获取 issue 列表", "默认返回打开的 issue。state 可以是 opened、closed、all。limit 是 1 到 100，不写就是 50。");
		operation.addParametersItem(new QueryParameter().name("state").description("不写就是 opened。")
				.schema(new Schema<>().type("string")._enum(List.of("opened", "closed", "all"))));
		operation.addParametersItem(new QueryParameter().name("limit").description("1 到 100，不写就是 50。")
				.schema(new Schema<>().type("integer").minimum(BigDecimal.ONE).maximum(new BigDecimal(100))));
		Schema<?> row = new Schema<>().type("object");
		row.addProperty("issue", new Schema<>().type("integer"));
		row.addProperty("title", new Schema<>().type("string"));
		row.addProperty("state", new Schema<>().type("string"));
		row.addProperty("author", new Schema<>().type("string"));
		row.addProperty("labels", new Schema<>().type("array").items(new Schema<>().type("string")));
		row.addProperty("url", new Schema<>().type("string"));
		Schema<?> body = new Schema<>().type("object");
		body.addProperty("issues", new Schema<>().type("array").items(row));
		operation.setResponses(ok("issue 列表。", body));
		return operation;
	}

	private static Operation scheduleGoal() {
		Operation operation = operation("scheduleGoal", "给 issue 调度新目标", "按这个目标打上托管，并让 manager 做一轮。");
		operation.addParametersItem(issueParameter());
		Schema<?> request = new Schema<>().type("object");
		request.setRequired(List.of("goal"));
		request.addProperty("goal", new Schema<>().type("string").minLength(1).description("这一轮要达成的目标。"));
		operation.setRequestBody(jsonBody(request, true));
		Schema<?> response = new Schema<>().type("object");
		response.addProperty("issue", new Schema<>().type("integer"));
		response.addProperty("goal", new Schema<>().type("string"));
		response.addProperty("phase", new Schema<>().type("string"));
		response.addProperty("note", new Schema<>().type("string"));
		operation.setResponses(ok("已经调度。", response));
		return operation;
	}

	private static Operation hitlStatus() {
		Operation operation = operation("hitlStatus", "查询人机确认", "看这个 issue 里的 agent 任务是否在等人确认。等人确认时带上 manager 提出的内容。");
		operation.addParametersItem(issueParameter());
		Schema<?> agent = new Schema<>().type("object");
		agent.addProperty("name", new Schema<>().type("string"));
		agent.addProperty("tag", new Schema<>().type("string"));
		agent.addProperty("assigned", new Schema<>().type("boolean"));
		agent.addProperty("alive", new Schema<>().type("boolean"));
		Schema<?> response = new Schema<>().type("object");
		response.addProperty("issue", new Schema<>().type("integer"));
		response.addProperty("hitl", new Schema<>().type("boolean"));
		response.addProperty("phase", new Schema<>().type("string"));
		response.addProperty("note", new Schema<>().type("string"));
		response.addProperty("ask", new Schema<>().type("string").description("manager 提出的确认内容。没有在等就为空。"));
		response.addProperty("agents", new Schema<>().type("array").items(agent));
		operation.setResponses(ok("人机确认状态。", response));
		return operation;
	}

	private static Operation hitlReply() {
		Operation operation = operation("hitlReply", "回复人机确认", "只在正在等人确认时接受。回复会交给 manager 继续。");
		operation.addParametersItem(issueParameter());
		Schema<?> request = new Schema<>().type("object");
		request.setRequired(List.of("reply"));
		request.addProperty("reply", new Schema<>().type("string").minLength(1).description("对这次确认的回复。"));
		operation.setRequestBody(jsonBody(request, true));
		Schema<?> response = new Schema<>().type("object");
		response.addProperty("issue", new Schema<>().type("integer"));
		response.addProperty("reply", new Schema<>().type("string"));
		response.addProperty("phase", new Schema<>().type("string"));
		response.addProperty("note", new Schema<>().type("string"));
		operation.setResponses(ok("已经回复。", response));
		return operation;
	}

	private static PathParameter issueParameter() {
		PathParameter parameter = new PathParameter();
		parameter.setName("issue");
		parameter.setRequired(true);
		parameter.setDescription("GitLab issue 编号。");
		parameter.setSchema(new Schema<>().type("integer").minimum(BigDecimal.ONE));
		return parameter;
	}

	private static Operation askAgent() {
		Operation operation = operation("askAgent", "交给主 agent", "立刻返回请求编号。主 agent 在后台继续做，用编号查询状态，或者打开事件流。");
		Schema<?> request = new Schema<>().type("object");
		request.setRequired(List.of("text"));
		request.addProperty("text", new Schema<>().type("string").minLength(1).description("交给服务端主 agent 的请求。"));
		operation.setRequestBody(jsonBody(request, true));
		operation.setResponses(ok("已经交给主 agent。status 为 running 时还在做。", askView()));
		return operation;
	}

	private static Operation agentResult() {
		Operation operation = operation("agentResult", "查看主 agent 结果", "status 为 running 时还在做，可以过一会再查。done 时 text 是结果，failed 时 text 是原因。");
		operation.addParametersItem(idParameter());
		operation.setResponses(ok("主 agent 当前状态。", askView()));
		return operation;
	}

	private static Operation agentStream() {
		Operation operation = operation("agentStream", "盯着主 agent", "服务端推送 snapshot、text、tool、done。done 之后这条流结束。");
		operation.addParametersItem(idParameter());
		Schema<?> body = new Schema<>().type("string").description("text/event-stream。事件有 snapshot、text、tool、done。");
		operation.setResponses(new ApiResponses().addApiResponse("200", new ApiResponse().description("主 agent 的事件流。")
				.content(new Content().addMediaType("text/event-stream", new MediaType().schema(body)))));
		return operation;
	}

	private static PathParameter idParameter() {
		PathParameter parameter = new PathParameter();
		parameter.setName("id");
		parameter.setRequired(true);
		parameter.setDescription("ask 返回的请求编号。");
		parameter.setSchema(new Schema<>().type("string"));
		return parameter;
	}

	private static Schema<?> askView() {
		Schema<?> tool = new Schema<>().type("object");
		tool.addProperty("name", new Schema<>().type("string"));
		tool.addProperty("status", new Schema<>().type("string"));
		Schema<?> response = new Schema<>().type("object");
		response.addProperty("id", new Schema<>().type("string"));
		response.addProperty("status", new Schema<>().type("string").description("running、done 或 failed。"));
		response.addProperty("text", new Schema<>().type("string").description("目前已经写出的回复。done 时是结果。"));
		response.addProperty("tools", new Schema<>().type("array").items(tool));
		return response;
	}

	private static Operation createProposal() {
		Operation operation = operation("createProposal", "新建提案",
				"kind 是 feature 或 bug。需求要填：" + String.join("、", ProposalFields.feature()) + "。缺陷要填："
						+ String.join("、", ProposalFields.bug()) + "。");
		Schema<?> request = new Schema<>().type("object");
		request.setRequired(List.of("kind", "title", "fields"));
		request.addProperty("kind", new Schema<>().type("string").description("feature 是需求，bug 是缺陷。")._enum(List.of("feature", "bug")));
		request.addProperty("title", new Schema<>().type("string").description("一句话标题。"));
		request.addProperty("fields", fields());
		operation.setRequestBody(jsonBody(request, true));
		Schema<?> response = new Schema<>().type("object");
		response.addProperty("issue", new Schema<>().type("integer"));
		response.addProperty("kind", new Schema<>().type("string"));
		response.addProperty("url", new Schema<>().type("string"));
		operation.setResponses(ok("已创建提案，并交给 proposal 写方案。", response));
		return operation;
	}

	private static Operation operation(String id, String summary, String description) {
		return new Operation().operationId(id).summary(summary).description(description)
				.addSecurityItem(new SecurityRequirement().addList("bearer"));
	}

	private static io.swagger.v3.oas.models.parameters.RequestBody jsonBody(Schema<?> schema, boolean required) {
		return new io.swagger.v3.oas.models.parameters.RequestBody().required(required)
				.content(new Content().addMediaType("application/json", new MediaType().schema(schema)));
	}

	private static ApiResponses ok(String description, Schema<?> schema) {
		return new ApiResponses().addApiResponse("200", new ApiResponse().description(description)
				.content(new Content().addMediaType("application/json", new MediaType().schema(schema))));
	}

	private static Schema<?> fields() {
		Schema<?> fields = new Schema<>();
		fields.setDescription("需求填：" + String.join("、", ProposalFields.feature()) + "。缺陷填：" + String.join("、", ProposalFields.bug()) + "。");
		fields.setOneOf(List.of(object(ProposalFields.feature()), object(ProposalFields.bug())));
		return fields;
	}

	private static Schema<?> object(List<String> names) {
		Schema<?> schema = new Schema<>().type("object");
		schema.setAdditionalProperties(Boolean.FALSE);
		schema.setRequired(names);
		for (String name : names) {
			schema.addProperty(name, new Schema<>().type("string").minLength(1));
		}
		return schema;
	}

}
