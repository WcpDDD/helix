package dev.helix.wecom;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "wecom_room")
public class WecomRoomEntity {

	@Id
	@Column(name = "chat_id", nullable = false)
	private String chatId;

	@Column(nullable = false)
	private String name;

	@Column(name = "seen_at", nullable = false)
	private Instant seenAt;

	protected WecomRoomEntity() {
	}

	public WecomRoomEntity(String chatId, Instant seenAt) {
		this.chatId = chatId;
		this.name = "";
		this.seenAt = seenAt;
	}

	public String getChatId() {
		return chatId;
	}

	public String getName() {
		return name == null ? "" : name;
	}

	public Instant getSeenAt() {
		return seenAt;
	}

	public void seen(Instant at) {
		this.seenAt = at;
	}

	public void rename(String name) {
		if (name != null && !name.isBlank()) {
			this.name = name.strip();
		}
	}

}
