package dev.helix.wecom;

import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

final class WecomRouter {

	private final Set<String> seen = new LinkedHashSet<>();

	private final Ask asks;

	private final Consumer<String> groups;

	private final Memory memory;

	WecomRouter(Ask asks) {
		this(asks, chatId -> {
		});
	}

	WecomRouter(Ask asks, Consumer<String> groups) {
		this(asks, groups, (reqId, chatType, chatId, userId) -> {
		});
	}

	WecomRouter(Ask asks, Consumer<String> groups, Memory memory) {
		this.asks = asks;
		this.groups = groups;
		this.memory = memory;
	}

	void accept(WecomFrames.Frame frame, Consumer<String> send) {
		memory.accept(frame.reqId(), frame.chatType(), frame.chatId(), frame.userId());
		if ("group".equals(frame.chatType()) && frame.chatId() != null && !frame.chatId().isBlank()) {
			groups.accept(frame.chatId().strip());
		}
		if ("aibot_msg_callback".equals(frame.cmd())) {
			if (!fresh(frame.msgId())) {
				return;
			}
			if (!"text".equals(frame.msgType())) {
				send.accept(WecomFrames.stream(frame.reqId(), streamId(), "目前只接文字。", true));
				return;
			}
			String question = WecomFrames.question(frame.content());
			if (question.isEmpty()) {
				send.accept(WecomFrames.stream(frame.reqId(), streamId(), "说一下要查的事。", true));
				return;
			}
			asks.accept(frame.reqId(), frame.userId(), frame.chatType(), frame.chatId(), frame.content());
			return;
		}
		if ("aibot_event_callback".equals(frame.cmd()) && "enter_chat".equals(frame.eventType()) && fresh(frame.msgId())) {
			send.accept(WecomFrames.welcome(frame.reqId(), "我是 Helix。直接说要查的 bug，或问项目里的事。"));
		}
	}

	private boolean fresh(String msgId) {
		if (msgId == null || msgId.isBlank()) {
			return true;
		}
		synchronized (seen) {
			if (!seen.add(msgId)) {
				return false;
			}
			if (seen.size() > 200) {
				Iterator<String> iterator = seen.iterator();
				iterator.next();
				iterator.remove();
			}
			return true;
		}
	}

	private static String streamId() {
		return UUID.randomUUID().toString().replace("-", "");
	}

	@FunctionalInterface
	interface Ask {

		void accept(String reqId, String userId, String chatType, String chatId, String said);

	}

	@FunctionalInterface
	interface Memory {

		void accept(String reqId, String chatType, String chatId, String userId);

	}

}
