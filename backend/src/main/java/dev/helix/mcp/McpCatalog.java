package dev.helix.mcp;

import java.util.List;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import dev.helix.board.ProposalDraft;

/**
 * MCP 工具说明。agent 只看这份目录，就应知道能拉 issue、给 issue 调度目标，以及提交需求和缺陷。
 */
final class McpCatalog {

	static final String LIST = "list_issues";

	static final String GOAL = "schedule_goal";

	static final String HITL = "hitl_status";

	static final String REPLY = "hitl_reply";

	static final String TOOL = "submit_task";

	static final String ASK = "ask_agent";

	static final String RESULT = "agent_result";

	private static final JsonMapper JSON = new JsonMapper();

	private McpCatalog() {
	}

	static String instructions() {
		return """
				可以做这些事。
				list_issues 获取 issue 列表。state 可以是 opened、closed、all，不写就是 opened。limit 是条数，1 到 100，不写就是 50。
				schedule_goal 给一个 issue 调度新的目标。issue 是编号，goal 是这一轮要达成的目标。
				hitl_status 查询一个 issue 里 agent 任务是否在等人确认。等人确认时会带上 manager 提出的内容。
				hitl_reply 回复正在等人确认的 issue。issue 是编号，reply 是确认意见，会交给 manager 继续。
				submit_task 在 Helix 创建任务，并委托 proposal agent 写出详细方案。
				ask_agent 把一句话交给服务端的主 agent。立刻返回 id 和 status，不会等到它做完。
				agent_result 用这个 id 看主 agent 的状态和结果。status 是 running、done 或 failed。running 时可以过一会再查，text 是目前已经写出的回复。
				kind 只能是 feature 或 bug。
				feature 是需求，fields 每一项都要写：%s。
				bug 是缺陷，fields 每一项都要写：%s。
				fields 的键用这些中文名，值写具体内容，不能空。title 用一句话概括。
				""".formatted(joined("feature"), joined("bug")).strip();
	}

	static JsonNode tools() {
		ArrayNode tools = JSON.createArrayNode();
		tools.add(tool(LIST, "获取 issue 列表。默认是打开的 issue。", listSchema()));
		tools.add(tool(GOAL, "给一个 issue 调度新的目标，并让 manager 按这个目标做一轮。", goalSchema()));
		tools.add(tool(HITL, "查询一个 issue 里的 agent 任务是否在等人确认。等人确认时返回 manager 提出的内容。", issueSchema()));
		tools.add(tool(REPLY, "回复正在等人确认的 issue，把意见交给 manager 继续。", replySchema()));
		tools.add(tool(TOOL, instructions(), schema()));
		tools.add(tool(ASK, "把一句话交给服务端的主 agent，立刻返回 id。再用 agent_result 看状态和结果。", askSchema()));
		tools.add(tool(RESULT, "用 ask_agent 返回的 id 查看主 agent。status 为 running 时还在做，done 时 text 是结果，failed 时 text 是原因。", resultSchema()));
		ObjectNode listed = JSON.createObjectNode();
		listed.set("tools", tools);
		return listed;
	}

	private static ObjectNode tool(String name, String description, ObjectNode schema) {
		ObjectNode tool = JSON.createObjectNode();
		tool.put("name", name);
		tool.put("description", description);
		tool.set("inputSchema", schema);
		return tool;
	}

	private static ObjectNode listSchema() {
		ObjectNode schema = JSON.createObjectNode();
		schema.put("type", "object");
		schema.put("additionalProperties", false);
		ObjectNode properties = schema.putObject("properties");
		ObjectNode state = properties.putObject("state");
		state.put("type", "string");
		state.put("description", "opened 是打开的，closed 是关闭的，all 是全部。不写就是 opened。");
		ArrayNode enums = state.putArray("enum");
		enums.add("opened");
		enums.add("closed");
		enums.add("all");
		ObjectNode limit = properties.putObject("limit");
		limit.put("type", "integer");
		limit.put("minimum", 1);
		limit.put("maximum", 100);
		limit.put("description", "返回条数。不写就是 50。");
		return schema;
	}

	private static ObjectNode issueSchema() {
		ObjectNode schema = JSON.createObjectNode();
		schema.put("type", "object");
		schema.put("additionalProperties", false);
		ObjectNode properties = schema.putObject("properties");
		ObjectNode issue = properties.putObject("issue");
		issue.put("type", "integer");
		issue.put("minimum", 1);
		issue.put("description", "GitLab issue 编号。");
		schema.putArray("required").add("issue");
		return schema;
	}

	private static ObjectNode replySchema() {
		ObjectNode schema = JSON.createObjectNode();
		schema.put("type", "object");
		schema.put("additionalProperties", false);
		ObjectNode properties = schema.putObject("properties");
		ObjectNode issue = properties.putObject("issue");
		issue.put("type", "integer");
		issue.put("minimum", 1);
		issue.put("description", "GitLab issue 编号。");
		ObjectNode reply = properties.putObject("reply");
		reply.put("type", "string");
		reply.put("minLength", 1);
		reply.put("description", "对这次确认的回复。");
		ArrayNode required = schema.putArray("required");
		required.add("issue");
		required.add("reply");
		return schema;
	}

	private static ObjectNode goalSchema() {
		ObjectNode schema = JSON.createObjectNode();
		schema.put("type", "object");
		schema.put("additionalProperties", false);
		ObjectNode properties = schema.putObject("properties");
		ObjectNode issue = properties.putObject("issue");
		issue.put("type", "integer");
		issue.put("minimum", 1);
		issue.put("description", "GitLab issue 编号。");
		ObjectNode goal = properties.putObject("goal");
		goal.put("type", "string");
		goal.put("minLength", 1);
		goal.put("description", "这一轮要达成的目标。");
		ArrayNode required = schema.putArray("required");
		required.add("issue");
		required.add("goal");
		return schema;
	}

	private static ObjectNode askSchema() {
		ObjectNode schema = JSON.createObjectNode();
		schema.put("type", "object");
		schema.put("additionalProperties", false);
		ObjectNode properties = schema.putObject("properties");
		ObjectNode text = properties.putObject("text");
		text.put("type", "string");
		text.put("minLength", 1);
		text.put("description", "交给服务端主 agent 的请求。");
		schema.putArray("required").add("text");
		return schema;
	}

	private static ObjectNode resultSchema() {
		ObjectNode schema = JSON.createObjectNode();
		schema.put("type", "object");
		schema.put("additionalProperties", false);
		ObjectNode properties = schema.putObject("properties");
		ObjectNode id = properties.putObject("id");
		id.put("type", "string");
		id.put("minLength", 1);
		id.put("description", "ask_agent 返回的请求编号。");
		schema.putArray("required").add("id");
		return schema;
	}

	private static ObjectNode schema() {
		ObjectNode schema = JSON.createObjectNode();
		schema.put("type", "object");
		schema.put("additionalProperties", false);
		ObjectNode properties = schema.putObject("properties");
		ObjectNode kind = properties.putObject("kind");
		kind.put("type", "string");
		kind.put("description", "feature 是需求，bug 是缺陷。两种要填的 fields 不同，见本工具说明。");
		ArrayNode enums = kind.putArray("enum");
		enums.add("feature");
		enums.add("bug");
		ObjectNode title = properties.putObject("title");
		title.put("type", "string");
		title.put("description", "任务标题。需求写要做什么，缺陷写现象。");
		ObjectNode fields = properties.putObject("fields");
		fields.put("type", "object");
		fields.put("description", "需求 feature 必须提供：" + joined("feature") + "。缺陷 bug 必须提供：" + joined("bug") + "。键用这些中文名，值不能空。");
		fields.put("additionalProperties", false);
		ObjectNode fieldProps = fields.putObject("properties");
		for (String name : names("feature")) {
			fieldProps.putObject(name).put("type", "string").put("description", "需求 feature 必填。");
		}
		for (String name : names("bug")) {
			fieldProps.putObject(name).put("type", "string").put("description", "缺陷 bug 必填。");
		}
		ArrayNode required = schema.putArray("required");
		required.add("kind");
		required.add("title");
		required.add("fields");
		ArrayNode oneOf = schema.putArray("oneOf");
		oneOf.add(branch("feature", "需求"));
		oneOf.add(branch("bug", "缺陷"));
		return schema;
	}

	private static ObjectNode branch(String kind, String label) {
		ObjectNode branch = JSON.createObjectNode();
		ObjectNode properties = branch.putObject("properties");
		properties.putObject("kind").put("const", kind).put("description", label);
		ObjectNode fields = properties.putObject("fields");
		fields.put("type", "object");
		fields.put("additionalProperties", false);
		ObjectNode fieldProps = fields.putObject("properties");
		ArrayNode fieldRequired = fields.putArray("required");
		for (String name : names(kind)) {
			fieldProps.putObject(name).put("type", "string").put("minLength", 1);
			fieldRequired.add(name);
		}
		return branch;
	}

	private static String joined(String kind) {
		return String.join("、", names(kind));
	}

	private static List<String> names(String kind) {
		List<String> fields = ProposalDraft.fields(kind);
		return fields == null ? List.of() : fields;
	}

}
