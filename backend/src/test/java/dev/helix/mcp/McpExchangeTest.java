package dev.helix.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import dev.helix.agentkit.AgentRuns;
import dev.helix.board.ProposalDraft;

import org.junit.jupiter.api.Test;

import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;

class McpExchangeTest {

	private final JsonMapper json = new JsonMapper();

	@Test
	void theCatalogTellsAnAgentWhatARequirementAndABugNeed() {
		JsonNode listed = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","id":1,"method":"tools/list"}
				"""), (kind, title, fields) -> "");

		assertThat(listed.at("/result/tools").size()).isEqualTo(7);
		JsonNode submit = null;
		for (JsonNode tool : listed.at("/result/tools")) {
			if ("submit_task".equals(tool.path("name").asText())) {
				submit = tool;
			}
		}
		assertThat(submit).isNotNull();
		String description = submit.path("description").asText();
		String schema = submit.path("inputSchema").toString();
		assertThat(description).contains("feature").contains("bug").contains("需求").contains("缺陷");
		for (String field : ProposalDraft.fields("feature")) {
			assertThat(description).contains(field);
			assertThat(schema).contains(field);
		}
		for (String field : ProposalDraft.fields("bug")) {
			assertThat(description).contains(field);
			assertThat(schema).contains(field);
		}
		assertThat(submit.path("inputSchema").path("properties").path("kind").path("enum").toString()).contains("feature").contains("bug");
	}

	@Test
	void initializeCarriesTheSameInstructions() {
		JsonNode response = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","id":"a","method":"initialize","params":{"protocolVersion":"2025-03-26"}}
				"""), (kind, title, fields) -> "");

		assertThat(response.at("/result/instructions").asText()).contains("核心用户故事").contains("复现步骤");
		assertThat(response.at("/result/serverInfo/name").asText()).isEqualTo("helix");
	}

	@Test
	void aRequirementIsCreatedAndHandedToProposal() {
		List<String> seen = new ArrayList<>();
		JsonNode response = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"submit_task","arguments":{
				  "kind":"需求","title":"导出报表","fields":{"背景":"财务要月报","核心用户故事":"作为财务","业务交互流程":"点导出","做什么":"导出","怎么做":"异步","预期效果":"拿到文件","交互边界":"只导出自己的"}
				}}}
				"""), (kind, title, fields) -> {
			seen.add(McpIntake.kind(kind) + "|" + title);
			return "已创建需求 #41，并交给 proposal 写方案。";
		});

		assertThat(seen).containsExactly("feature|导出报表");
		assertThat(response.at("/result/content/0/text").asText()).contains("#41");
		assertThat(response.at("/result/isError").isMissingNode()).isTrue();
	}

	@Test
	void aBugWithAMissingFieldComesBackAsAToolError() {
		JsonNode response = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"submit_task","arguments":{
				  "kind":"bug","title":"登录超时","fields":{"复现步骤":"点登录"}
				}}}
				"""), (kind, title, fields) -> {
			throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "还要写：期望行为、实际行为、环境、影响面。");
		});

		assertThat(response.at("/result/isError").asBoolean()).isTrue();
		assertThat(response.at("/result/content/0/text").asText()).contains("期望行为").doesNotContain("BAD_REQUEST");
	}

	@Test
	void anUnknownKindExplainsBothContracts() {
		JsonNode response = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"submit_task","arguments":{
				  "kind":"tech","title":"换框架","fields":{}
				}}}
				"""), (kind, title, fields) -> McpIntake.kind(kind));

		assertThat(response.at("/result/isError").asBoolean()).isTrue();
		String text = response.at("/result/content/0/text").asText();
		assertThat(text).contains("feature").contains("bug").contains("背景").contains("复现步骤");
	}

	@Test
	void aNotificationHasNoReply() {
		JsonNode response = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","method":"notifications/initialized"}
				"""), (kind, title, fields) -> "");

		assertThat(response).isNull();
	}

	@Test
	void fieldsMustBeAnObject() {
		JsonNode response = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"submit_task","arguments":{
				  "kind":"bug","title":"登录超时","fields":"点登录就超时"
				}}}
				"""), (kind, title, fields) -> "");

		assertThat(response.at("/result/isError").asBoolean()).isTrue();
		assertThat(response.at("/result/content/0/text").asText()).contains("复现步骤");
	}

	@Test
	void theFixedTokenIsComparedAsABearer() {
		assertThat(McpController.bearerMatches("secret-token", "Bearer secret-token")).isTrue();
		assertThat(McpController.bearerMatches("secret-token", "bearer secret-token")).isTrue();
		assertThat(McpController.bearerMatches("secret-token", "Bearer other")).isFalse();
		assertThat(McpController.bearerMatches("secret-token", "secret-token")).isFalse();
		assertThat(McpController.bearerMatches("", "Bearer secret-token")).isFalse();
	}

	@Test
	void listIssuesReadsTheRequestedState() {
		List<String> seen = new ArrayList<>();
		JsonNode response = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"list_issues","arguments":{"state":"opened","limit":20}}}
				"""), new McpExchange.Calls() {

			@Override
			public String submit(String kind, String title, java.util.Map<String, String> fields) {
				return "";
			}

			@Override
			public String listIssues(String state, int limit) {
				seen.add(state + ":" + limit);
				return "{\"issues\":[{\"issue\":239}]}";
			}

			@Override
			public String scheduleGoal(int issue, String goal) {
				return "";
			}

		});

		assertThat(seen).containsExactly("opened:20");
		assertThat(response.at("/result/content/0/text").asText()).contains("239");
		assertThat(response.at("/result/isError").isMissingNode()).isTrue();
	}

	@Test
	void scheduleGoalSendsTheIssueAndTheGoal() {
		List<String> seen = new ArrayList<>();
		JsonNode response = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"schedule_goal","arguments":{"issue":239,"goal":"补上失败重试"}}}
				"""), new McpExchange.Calls() {

			@Override
			public String submit(String kind, String title, java.util.Map<String, String> fields) {
				return "";
			}

			@Override
			public String listIssues(String state, int limit) {
				return "";
			}

			@Override
			public String scheduleGoal(int issue, String goal) {
				seen.add(issue + ":" + goal);
				return "已给 #239 调度目标：补上失败重试。";
			}

		});

		assertThat(seen).containsExactly("239:补上失败重试");
		assertThat(response.at("/result/content/0/text").asText()).contains("补上失败重试");
	}

	@Test
	void hitlStatusReadsOneIssue() {
		List<String> seen = new ArrayList<>();
		JsonNode response = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","id":9,"method":"tools/call","params":{"name":"hitl_status","arguments":{"issue":239}}}
				"""), new McpExchange.Calls() {

			@Override
			public String submit(String kind, String title, java.util.Map<String, String> fields) {
				return "";
			}

			@Override
			public String listIssues(String state, int limit) {
				return "";
			}

			@Override
			public String scheduleGoal(int issue, String goal) {
				return "";
			}

			@Override
			public String hitlStatus(int issue) {
				seen.add(Integer.toString(issue));
				return "{\"issue\":239,\"hitl\":true,\"ask\":\"卡在发布确认\"}";
			}

		});

		assertThat(seen).containsExactly("239");
		assertThat(response.at("/result/content/0/text").asText()).contains("卡在发布确认");
		assertThat(response.at("/result/isError").isMissingNode()).isTrue();
	}

	@Test
	void hitlReplySendsTheDecision() {
		List<String> seen = new ArrayList<>();
		JsonNode response = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","id":10,"method":"tools/call","params":{"name":"hitl_reply","arguments":{"issue":239,"reply":"按这个结论继续"}}}
				"""), new McpExchange.Calls() {

			@Override
			public String submit(String kind, String title, java.util.Map<String, String> fields) {
				return "";
			}

			@Override
			public String listIssues(String state, int limit) {
				return "";
			}

			@Override
			public String scheduleGoal(int issue, String goal) {
				return "";
			}

			@Override
			public String hitlReply(int issue, String reply) {
				seen.add(issue + ":" + reply);
				return "已回复 #239：按这个结论继续。";
			}

		});

		assertThat(seen).containsExactly("239:按这个结论继续");
		assertThat(response.at("/result/content/0/text").asText()).contains("按这个结论继续");
	}

	@Test
	void aReplyWithoutTextIsRejected() {
		JsonNode response = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","id":11,"method":"tools/call","params":{"name":"hitl_reply","arguments":{"issue":239,"reply":" "}}}
				"""), (kind, title, fields) -> "");

		assertThat(response.at("/result/isError").asBoolean()).isTrue();
		assertThat(response.at("/result/content/0/text").asText()).contains("回复");
	}

	@Test
	void aGoalWithoutTextIsRejected() {
		JsonNode response = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"schedule_goal","arguments":{"issue":239,"goal":"  "}}}
				"""), (kind, title, fields) -> "");

		assertThat(response.at("/result/isError").asBoolean()).isTrue();
		assertThat(response.at("/result/content/0/text").asText()).contains("目标");
	}

	@Test
	void askAgentReturnsAnIdAndALaterCallReadsTheResult() throws Exception {
		AgentRuns runs = new AgentRuns();
		CountDownLatch release = new CountDownLatch(1);
		McpExchange.Calls calls = new McpExchange.Calls() {

			@Override
			public String submit(String kind, String title, java.util.Map<String, String> fields) {
				return "";
			}

			@Override
			public String listIssues(String state, int limit) {
				return "";
			}

			@Override
			public String scheduleGoal(int issue, String goal) {
				return "";
			}

			@Override
			public String askAgent(String text) {
				AgentRuns.AskView view = runs.start(text, (id, sink) -> Thread.startVirtualThread(() -> {
					try {
						if (!release.await(2, TimeUnit.SECONDS)) {
							sink.finish("failed", "超时", List.of());
							return;
						}
						sink.text("主 agent 的答复");
						sink.finish("done", "主 agent 的答复", List.of(new AgentRuns.AskTool("兜底答疑", "done")));
					}
					catch (InterruptedException exception) {
						Thread.currentThread().interrupt();
						sink.finish("failed", "中断", List.of());
					}
				}));
				return json.writeValueAsString(view);
			}

			@Override
			public String agentResult(String id) {
				return json.writeValueAsString(runs.find(id));
			}

		};

		JsonNode started = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","id":12,"method":"tools/call","params":{"name":"ask_agent","arguments":{"text":"看一下发布"}}}
				"""), calls);
		String body = started.at("/result/content/0/text").asText();
		assertThat(started.at("/result/isError").isMissingNode()).isTrue();
		assertThat(body).contains("running");
		String id = json.readTree(body).path("id").asText();
		assertThat(id).isNotBlank();

		JsonNode running = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","id":13,"method":"tools/call","params":{"name":"agent_result","arguments":{"id":"%s"}}}
				""".formatted(id)), calls);
		assertThat(running.at("/result/content/0/text").asText()).contains("running");

		release.countDown();
		AgentRuns.AskView done = null;
		for (int i = 0; i < 50; i++) {
			AgentRuns.AskView current = runs.find(id);
			if (current != null && "done".equals(current.status())) {
				done = current;
				break;
			}
			Thread.sleep(20);
		}
		assertThat(done).isNotNull();
		assertThat(done.text()).isEqualTo("主 agent 的答复");

		JsonNode finished = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","id":14,"method":"tools/call","params":{"name":"agent_result","arguments":{"id":"%s"}}}
				""".formatted(id)), calls);
		assertThat(finished.at("/result/content/0/text").asText()).contains("主 agent 的答复").contains("兜底答疑");
	}

	@Test
	void anAgentRequestWithoutTextIsRejected() {
		JsonNode response = McpExchange.handle(json.readTree("""
				{"jsonrpc":"2.0","id":15,"method":"tools/call","params":{"name":"ask_agent","arguments":{"text":" "}}}
				"""), (kind, title, fields) -> "");

		assertThat(response.at("/result/isError").asBoolean()).isTrue();
		assertThat(response.at("/result/content/0/text").asText()).contains("主 agent");
	}

	@Test
	void kindAliasesMapOntoTheTwoContracts() {
		assertThat(McpIntake.kind("需求")).isEqualTo("feature");
		assertThat(McpIntake.kind("缺陷")).isEqualTo("bug");
		assertThat(McpIntake.kind("BUG")).isEqualTo("bug");
	}

}
