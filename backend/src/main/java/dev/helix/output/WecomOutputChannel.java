package dev.helix.output;

import java.util.ArrayList;
import java.util.List;

import dev.helix.wecom.WecomGateway;
import dev.helix.wecom.WecomRoomEntity;
import dev.helix.wecom.WecomRoomRepository;
import dev.helix.wecom.WecomRooms;

import org.springframework.stereotype.Component;

@Component
public class WecomOutputChannel implements OutputChannel {

	private final WecomRooms rooms;

	private final WecomRoomRepository stored;

	private final WecomGateway gateway;

	public WecomOutputChannel(WecomRooms rooms, WecomRoomRepository stored, WecomGateway gateway) {
		this.rooms = rooms;
		this.stored = stored;
		this.gateway = gateway;
	}

	@Override
	public String id() {
		return "wecom";
	}

	@Override
	public String label() {
		return "企微";
	}

	@Override
	public String emptyNote() {
		return "还没看到这个机器人所在的群。群里有人跟它说过话，或会话存档里出现过它，这里才会列出来。";
	}

	@Override
	public List<Target> targets() {
		List<Target> listed = new ArrayList<>();
		for (WecomRooms.Room room : rooms.current()) {
			listed.add(new Target(room.id(), room.name()));
		}
		return listed;
	}

	@Override
	public String push(List<String> targetIds, String text) {
		if (!gateway.connected()) {
			return "企微长连接没开，没有推送。";
		}
		List<String> sent = new ArrayList<>();
		for (String id : targetIds) {
			String name = name(id);
			if (gateway.push(id, text)) {
				sent.add(name);
			}
		}
		if (sent.isEmpty()) {
			return "没有推送到任何群。";
		}
		return "已推送到 " + String.join("、", sent) + "。";
	}

	private String name(String id) {
		String named = stored.findById(id).map(WecomRoomEntity::getName).orElse("");
		if (!named.isBlank()) {
			return named;
		}
		return id.length() <= 6 ? id : "群 " + id.substring(id.length() - 6);
	}

}
