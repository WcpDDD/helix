package dev.helix.duty;

import java.util.List;

import dev.helix.wecom.archive.WecomArchiveCatalog.Line;
import dev.helix.wecom.archive.WecomArchiveMessages;

/** 把一批时序消息连同坐标写成给 agent 看的文本。 */
final class ArchiveBrief {

	private ArchiveBrief() {
	}

	static String batch(String condition, String scope, List<String> buckets, long cursorTime, long cursorSeq,
			List<Line> lines, boolean last) {
		StringBuilder text = new StringBuilder();
		text.append("判断条件：").append(blank(condition)).append("\n\n");
		text.append("监听：").append(scopeLabel(scope, buckets)).append('\n');
		text.append("已读坐标：").append(coordinate(cursorTime, cursorSeq)).append('\n');
		if (lines == null || lines.isEmpty()) {
			text.append("这一批是空的，坐标之后没有新消息。请直接判断，不要再要下一批。\n");
		}
		else {
			text.append("本批坐标：").append(coordinate(lines.get(0).msgtime(), lines.get(0).seq()));
			text.append(" → ").append(coordinate(lines.get(lines.size() - 1).msgtime(), lines.get(lines.size() - 1).seq()));
			text.append("，共 ").append(lines.size()).append(" 条\n\n");
			text.append(lines(lines));
			if (last) {
				text.append("\n这是这一轮的最后一批。请直接判断，不要再要下一批。\n");
			}
			else {
				text.append("\n还要下一批就只输出 {\"pull\":true}。下一批从本批最后一条坐标之后开始。\n");
			}
		}
		text.append("""
				做出判断时只输出一个 JSON：
				{"met":true或false,"reason":"为什么","notes":"交给执行 agent 的材料"}
				notes 要写清桶、坐标、关键原文和判断依据。执行 agent 靠这些材料干活。
				""");
		return text.toString();
	}

	static String backlog(String condition, String scope, List<String> buckets, long cursorTime, long cursorSeq,
			List<Line> lines, String file) {
		Line first = lines.get(0);
		Line last = lines.get(lines.size() - 1);
		return """
				判断条件：%s

				监听：%s
				已读坐标：%s
				本轮群消息：%d 条，坐标 %s → %s
				全文索引在工作区文件 %s，每行一条：时间毫秒、seq、桶、发送人、时间、内容。
				用 read 按 200 行一段读完，或先 grep 再核对上下文。只看 room: 开头的群。
				需要某条完整原文时，让执行 agent 用 query 按桶和坐标去查。不要靠 pull 重读这一轮，索引已经是这一轮的全部。

				做出判断时只输出一个 JSON：
				{"met":true或false,"reason":"为什么","notes":"交给执行 agent 的材料"}
				notes 要逐条写清桶、坐标、发送人、关键原文和判断依据。执行 agent 靠这些材料干活。
				""".formatted(blank(condition), scopeLabel(scope, buckets), coordinate(cursorTime, cursorSeq),
				lines.size(), coordinate(first.msgtime(), first.seq()), coordinate(last.msgtime(), last.seq()), file);
	}

	static String noMore(long cursorTime, long cursorSeq) {
		return """
				已读坐标：%s
				没有下一批了。请直接判断，只输出 JSON：
				{"met":true或false,"reason":"为什么","notes":"交给执行 agent 的材料"}
				""".formatted(coordinate(cursorTime, cursorSeq));
	}

	static String lines(List<Line> lines) {
		StringBuilder text = new StringBuilder();
		for (Line line : lines) {
			if (!text.isEmpty()) {
				text.append('\n');
			}
			text.append("坐标 ").append(coordinate(line.msgtime(), line.seq())).append('\n');
			text.append("桶 ").append(line.bucket()).append('\n');
			text.append("发送人 ").append(blank(line.sender())).append('\n');
			text.append("时间 ").append(blank(line.sentAt())).append('\n');
			text.append("内容 ").append(clip(line.content())).append('\n');
		}
		return text.toString();
	}

	static String queryResult(List<Line> lines) {
		if (lines == null || lines.isEmpty()) {
			return "查询结果：没有匹配的消息。";
		}
		return "查询结果，共 " + lines.size() + " 条：\n" + lines(lines);
	}

	static String coordinate(long time, long seq) {
		if (time <= 0 && seq <= 0) {
			return "起点";
		}
		String clock = time <= 0 ? "起点" : WecomArchiveMessages.sentAt(time);
		return clock + " / seq " + seq;
	}

	private static String scopeLabel(String scope, List<String> buckets) {
		if ("all".equals(scope)) {
			return "全部桶";
		}
		if (buckets == null || buckets.isEmpty()) {
			return "没有指定桶";
		}
		return String.join("、", buckets);
	}

	private static String clip(String text) {
		String value = text == null ? "" : text.strip();
		return value.length() <= 500 ? value : value.substring(0, 500);
	}

	private static String blank(String text) {
		return text == null || text.isBlank() ? "（没有）" : text.strip();
	}

}
