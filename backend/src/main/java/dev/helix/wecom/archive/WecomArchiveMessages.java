package dev.helix.wecom.archive;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 群按 roomid 分桶。私聊按双方 id 排序后合成一个桶，两条方向落在同一条时间线上。 */
public final class WecomArchiveMessages {

	static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

	private static final DateTimeFormatter SENT_AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	private static final JsonMapper JSON = new JsonMapper();

	private static final Map<String, String> FILE_NAMES = Map.of("image", "image.jpg", "voice", "voice.amr", "video",
			"video.mp4", "emotion", "emotion.gif");

	private WecomArchiveMessages() {
	}

	record Conversation(String kind, String key) {
	}

	static Conversation outbound(boolean group, String chatId, String botId, String userId) {
		if (group) {
			return new Conversation("room", "room:" + (chatId == null ? "" : chatId.strip()));
		}
		TreeSet<String> people = new TreeSet<>();
		add(people, botId);
		add(people, userId);
		return new Conversation("direct", "dm:" + String.join(":", people));
	}

	static Conversation bucket(JsonNode body) {
		String room = text(body, "roomid");
		if (!room.isEmpty()) {
			return new Conversation("room", "room:" + room);
		}
		TreeSet<String> people = new TreeSet<>();
		String from = text(body, "from");
		if (!from.isEmpty()) {
			people.add(from);
		}
		JsonNode to = body.path("tolist");
		if (to.isArray()) {
			for (JsonNode item : to) {
				String id = item.asText("").strip();
				if (!id.isEmpty()) {
					people.add(id);
				}
			}
		}
		return new Conversation("direct", "dm:" + String.join(":", people));
	}

	static String content(JsonNode body) {
		String type = text(body, "msgtype");
		return switch (type) {
			case "text" -> body.path("text").path("content").asText("");
			case "markdown" -> body.path("info").path("content").asText("");
			case "image" -> "[图片]";
			case "emotion" -> "[表情]";
			case "voice" -> "[语音]";
			case "video" -> "[视频]";
			case "file" -> labeled("[文件]", body.path("file").path("filename").asText(""));
			case "link" -> labeled(body.path("link").path("title").asText(""), body.path("link").path("link_url").asText(""));
			case "revoke" -> "[撤回]";
			case "news" -> news(body.path("news"));
			case "chatrecord" -> "[聊天记录] " + body.path("chatrecord").path("title").asText("");
			default -> type.isEmpty() ? "" : "[" + type + "]";
		};
	}

	public static String sentAt(long msgtime) {
		return SENT_AT.format(Instant.ofEpochMilli(msgtime).atZone(SHANGHAI));
	}

	static LocalDate day(long msgtime) {
		if (msgtime <= 0) {
			return LocalDate.now(SHANGHAI);
		}
		return Instant.ofEpochMilli(msgtime).atZone(SHANGHAI).toLocalDate();
	}

	/** 一条消息里所有要落盘的附件。嵌在聊天记录、图文混排里的文件也会算进去。 */
	static List<Attachment> attachments(JsonNode body) {
		List<Attachment> found = new ArrayList<>();
		walk(body, "", found);
		return found;
	}

	record Attachment(String sdkfileid, String name) {
	}

	static List<String> participants(JsonNode body) {
		List<String> ids = new ArrayList<>();
		String from = text(body, "from");
		if (!from.isEmpty()) {
			ids.add(from);
		}
		JsonNode to = body.path("tolist");
		if (to.isArray()) {
			for (JsonNode item : to) {
				String id = item.asText("").strip();
				if (!id.isEmpty() && !ids.contains(id)) {
					ids.add(id);
				}
			}
		}
		return ids;
	}

	private static String news(JsonNode news) {
		JsonNode item = news.path("item");
		if (item.isArray() && !item.isEmpty()) {
			return item.get(0).path("title").asText("[图文]");
		}
		String title = news.path("title").asText("");
		return title.isEmpty() ? "[图文]" : title;
	}

	private static String labeled(String label, String extra) {
		if (extra == null || extra.isBlank()) {
			return label;
		}
		return label.isEmpty() ? extra : label + " " + extra;
	}

	private static void walk(JsonNode node, String folder, List<Attachment> found) {
		if (node == null || node.isNull()) {
			return;
		}
		if (node.isObject()) {
			String name = folderName(node, folder);
			String fileId = node.path("sdkfileid").asText("").strip();
			if (!fileId.isEmpty()) {
				found.add(new Attachment(fileId, name));
			}
			for (Map.Entry<String, JsonNode> field : node.properties()) {
				if (!"sdkfileid".equals(field.getKey())) {
					walk(field.getValue(), field.getKey(), found);
				}
			}
			return;
		}
		if (node.isArray()) {
			for (JsonNode item : node) {
				walk(item, folder, found);
			}
			return;
		}
		if (!node.isString()) {
			return;
		}
		String text = node.asText("");
		if (!text.startsWith("{") || !text.contains("sdkfileid")) {
			return;
		}
		try {
			walk(JSON.readTree(text), folder, found);
		}
		catch (RuntimeException ignored) {
			// 普通文本里碰巧带这个词，不当成附件。
		}
	}

	private static String folderName(JsonNode node, String folder) {
		String filename = node.path("filename").asText("").strip();
		if (!filename.isEmpty()) {
			return filename;
		}
		String ext = node.path("fileext").asText("").strip();
		if (!ext.isEmpty()) {
			return "file." + ext;
		}
		return FILE_NAMES.getOrDefault(folder, "file.bin");
	}

	private static void add(TreeSet<String> people, String id) {
		if (id != null && !id.isBlank()) {
			people.add(id.strip());
		}
	}

	private static String text(JsonNode body, String field) {
		return body.path(field).asText("").strip();
	}

}
