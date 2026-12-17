package dev.helix.wecom.archive;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import dev.helix.wecom.WecomProperties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 机器人自己发出去的消息不会出现在会话存档里。凡是从长连接推出去的一条完整消息，都按同样的分桶写进时序库。
 */
@Component
public class WecomTranscript {

	private static final Logger log = LoggerFactory.getLogger(WecomTranscript.class);

	private static final JsonMapper JSON = new JsonMapper();

	private final WecomArchiveProperties archive;

	private final String botId;

	private final Map<String, Chat> chats = new LinkedHashMap<>();

	private WecomArchiveStore store;

	@Autowired
	public WecomTranscript(WecomArchiveProperties archive, WecomProperties bot) {
		this.archive = archive;
		this.botId = bot.botId() == null ? "" : bot.botId().strip();
	}

	WecomTranscript(WecomArchiveStore store, String botId) {
		this.archive = null;
		this.store = store;
		this.botId = botId == null ? "" : botId.strip();
	}

	public void remember(String reqId, String chatType, String chatId, String userId) {
		if (reqId == null || reqId.isBlank()) {
			return;
		}
		synchronized (chats) {
			chats.put(reqId, new Chat(chatType == null ? "" : chatType, chatId == null ? "" : chatId.strip(),
					userId == null ? "" : userId.strip()));
			while (chats.size() > 300) {
				chats.remove(chats.keySet().iterator().next());
			}
		}
	}

	public void observe(String frame) {
		try {
			JsonNode root = JSON.readTree(frame);
			String cmd = root.path("cmd").asText("");
			JsonNode body = root.path("body");
			if ("aibot_send_msg".equals(cmd)) {
				boolean group = body.path("chat_type").asInt(2) != 1;
				String chatId = body.path("chatid").asText("");
				String text = textOf(body);
				write(group, chatId, group ? "" : chatId, text, body.path("msgtype").asText("markdown"));
				return;
			}
			if ("aibot_respond_msg".equals(cmd)) {
				if (!body.path("stream").path("finish").asBoolean(false)) {
					return;
				}
				note(root.path("headers").path("req_id").asText(""), body.path("stream").path("content").asText(""), "text");
				return;
			}
			if ("aibot_respond_welcome_msg".equals(cmd)) {
				note(root.path("headers").path("req_id").asText(""), body.path("text").path("content").asText(""), "text");
			}
		}
		catch (Exception exception) {
			log.warn("机器人消息没有写入时序 {}", exception.getMessage());
		}
	}

	private void note(String reqId, String text, String msgtype) throws Exception {
		Chat chat;
		synchronized (chats) {
			chat = chats.remove(reqId);
		}
		if (chat == null) {
			return;
		}
		boolean group = "group".equals(chat.chatType());
		write(group, group ? chat.chatId() : "", chat.userId(), text, msgtype);
	}

	private void write(boolean group, String chatId, String userId, String text, String msgtype) throws Exception {
		String content = text == null ? "" : text.strip();
		if (content.isEmpty() || (group && (chatId == null || chatId.isBlank()))) {
			return;
		}
		long now = System.currentTimeMillis();
		WecomArchiveMessages.Conversation conversation = WecomArchiveMessages.outbound(group, chatId, botId, userId);
		ObjectNode node = JSON.createObjectNode();
		node.put("from", botId);
		node.put("msgtime", now);
		node.put("msgtype", msgtype == null || msgtype.isBlank() ? "text" : msgtype);
		if (group) {
			node.put("roomid", chatId);
		}
		else if (userId != null && !userId.isBlank()) {
			node.putArray("tolist").add(userId);
		}
		if ("markdown".equals(node.path("msgtype").asText())) {
			node.putObject("info").put("content", content);
		}
		else {
			node.putObject("text").put("content", content);
		}
		WecomArchiveStore current = store();
		current.save(current.nextBotSeq(), conversation, botId, WecomArchiveMessages.sentAt(now), now,
				node.path("msgtype").asText(), content, node.toString(), 0);
	}

	private static String textOf(JsonNode body) {
		String markdown = body.path("markdown").path("content").asText("");
		if (!markdown.isBlank()) {
			return markdown;
		}
		return body.path("text").path("content").asText("");
	}

	private WecomArchiveStore store() throws Exception {
		if (store != null) {
			return store;
		}
		synchronized (this) {
			if (store == null) {
				store = new WecomArchiveStore(Path.of(archive.databaseFile()));
			}
			return store;
		}
	}

	private record Chat(String chatType, String chatId, String userId) {
	}

}
