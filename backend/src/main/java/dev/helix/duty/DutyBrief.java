package dev.helix.duty;

/** 条件判断和两种执行方式各自的提示。目标模式用人设当这轮 manager 的定义。 */
final class DutyBrief {

	private DutyBrief() {
	}

	static String gateSystem(String agentBody) {
		return """
				你负责判断一次定时任务现在该不该跑。只根据用户给出的条件做判断。
				最后只输出一个 JSON 对象，不要写别的字：
				{"met":true或false,"reason":"为什么满足或不满足","notes":"和这次判断有关的其他内容"}
				""" + definition(agentBody);
	}

	static String querySystem() {
		return """
				需要时序库里的更多消息时，整段回复只能是一个 JSON，不要写别的字：
				{"query":{"bucket":"桶的 key，空着表示全部","afterTime":已读时间毫秒,"afterSeq":已读seq,"beforeTime":0,"sender":"","text":"","limit":30}}
				afterTime 和 afterSeq 一起表示坐标，查出的是这个坐标之后的消息。查完会把结果发回来。
				不需要再查时，直接写出这一次的执行结果。
				""";
	}

	static String taskSystem(String mode, String agentBody, String managerPersona) {
		if ("goal".equals(mode)) {
			String persona = managerPersona == null ? "" : managerPersona.strip();
			return """
					这是目标模式。下面这份人设就是这轮 manager 的定义，按它完成目标。
					不改人设，不把目标换成别的事。

					""" + persona + "\n";
		}
		return """
				按这个 Agent 的定义和用户给出的提示做这一次。
				做完就停，不要另开目标，也不要调度别的角色。
				""" + definition(agentBody);
	}

	static String taskMessage(String mode, String prompt, String goal, DutyDecision.Verdict verdict) {
		return taskMessage(mode, prompt, goal, verdict, "");
	}

	static String taskMessage(String mode, String prompt, String goal, DutyDecision.Verdict verdict, String feed) {
		String context = """
				条件已经满足。
				原因：%s
				相关内容：%s
				""".formatted(blank(verdict.reason()), blank(verdict.notes()));
		String heard = feed == null ? "" : feed.strip();
		if (!heard.isEmpty()) {
			context += "\n判断时拉到的原文和坐标：\n" + (heard.length() <= 12000 ? heard : heard.substring(0, 12000));
		}
		if ("goal".equals(mode)) {
			return context + "\n目标：" + blank(goal);
		}
		return context + "\n按这个提示做：\n" + blank(prompt);
	}

	private static String definition(String agentBody) {
		if (agentBody == null || agentBody.isBlank()) {
			return "";
		}
		return "\n# 这个 Agent 的定义\n\n" + agentBody.strip() + "\n";
	}

	private static String blank(String text) {
		return text == null || text.isBlank() ? "（没有）" : text.strip();
	}

}
