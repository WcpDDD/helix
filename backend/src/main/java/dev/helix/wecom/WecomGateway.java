package dev.helix.wecom;

import java.util.UUID;

import org.springframework.stereotype.Component;

/** 主动把一条 markdown 推到群里。长连接没开时不发。 */
@Component
public class WecomGateway {

	private volatile WecomLink link;

	void attach(WecomLink link) {
		this.link = link;
	}

	void detach(WecomLink link) {
		if (this.link == link) {
			this.link = null;
		}
	}

	public boolean connected() {
		WecomLink current = link;
		return current != null && current.ready();
	}

	public boolean push(String chatId, String markdown) {
		WecomLink current = link;
		if (current == null || !current.ready() || chatId == null || chatId.isBlank()) {
			return false;
		}
		String text = markdown == null ? "" : markdown.strip();
		if (text.length() > 3500) {
			text = text.substring(0, 3500);
		}
		current.send(WecomFrames.push(UUID.randomUUID().toString(), chatId.strip(), text));
		return true;
	}

}
