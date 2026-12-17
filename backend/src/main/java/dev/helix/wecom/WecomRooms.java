package dev.helix.wecom;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import dev.helix.wecom.archive.WecomArchiveProperties;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 机器人当前能对上的群。官方没有群列表接口，所以只认两处：
 * 长连接回调里出现过的群，以及会话存档里成员列表包含这个机器人的群。
 */
@Service
public class WecomRooms {

	private static final JsonMapper JSON = new JsonMapper();

	private final WecomRoomRepository rooms;

	private final WecomProperties bot;

	private final WecomArchiveProperties archive;

	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();

	private volatile String token = "";

	private volatile long tokenUntil;

	private volatile long scannedAt;

	private volatile List<String> scanned = List.of();

	public WecomRooms(WecomRoomRepository rooms, WecomProperties bot, WecomArchiveProperties archive) {
		this.rooms = rooms;
		this.bot = bot;
		this.archive = archive;
	}

	@Transactional
	public void see(String chatId) {
		if (chatId == null || chatId.isBlank()) {
			return;
		}
		String id = chatId.strip();
		if (!roomId(id)) {
			return;
		}
		WecomRoomEntity room = rooms.findById(id).orElseGet(() -> new WecomRoomEntity(id, Instant.now()));
		room.seen(Instant.now());
		rooms.save(room);
	}

	public List<Room> current() {
		for (String chatId : archived()) {
			if (rooms.findById(chatId).isEmpty()) {
				rooms.save(new WecomRoomEntity(chatId, Instant.EPOCH));
			}
		}
		List<WecomRoomEntity> rows = new ArrayList<>(rooms.findAllByOrderBySeenAtDesc());
		name(rows);
		rows.sort(Comparator.comparing(WecomRoomEntity::getSeenAt).reversed());
		List<Room> listed = new ArrayList<>();
		for (WecomRoomEntity row : rows) {
			listed.add(new Room(row.getChatId(), label(row)));
		}
		return listed;
	}

	private void name(List<WecomRoomEntity> rows) {
		if (!credentials()) {
			return;
		}
		int fetched = 0;
		for (WecomRoomEntity row : rows) {
			if (!row.getName().isBlank() || fetched >= 8) {
				continue;
			}
			String name = roomName(row.getChatId());
			fetched++;
			if (!name.isBlank()) {
				row.rename(name);
				rooms.save(row);
			}
		}
	}

	private List<String> archived() {
		String botId = bot.botId() == null ? "" : bot.botId().strip();
		if (botId.isBlank()) {
			return List.of();
		}
		if (System.currentTimeMillis() - scannedAt < 60_000) {
			return scanned;
		}
		List<String> found = read(botId);
		scanned = found;
		scannedAt = System.currentTimeMillis();
		return found;
	}

	private List<String> read(String botId) {
		Path database = Path.of(archive.databaseFile()).toAbsolutePath();
		Path parent = database.getParent() == null ? Path.of(".") : database.getParent();
		Path days = parent.resolve("wecom-archive-days");
		if (!Files.isDirectory(days)) {
			return List.of();
		}
		Set<String> ids = new LinkedHashSet<>();
		try (var files = Files.list(days)) {
			List<Path> dbs = files.filter(path -> path.getFileName().toString().endsWith(".db")).sorted(Comparator.reverseOrder())
					.toList();
			for (Path file : dbs) {
				ids.addAll(roomsIn(file, botId));
			}
		}
		catch (Exception exception) {
			return List.copyOf(ids);
		}
		return List.copyOf(ids);
	}

	private List<String> roomsIn(Path file, String botId) {
		String url = "jdbc:sqlite:" + file.toAbsolutePath() + "?mode=ro";
		List<String> ids = new ArrayList<>();
		try (Connection connection = DriverManager.getConnection(url);
				PreparedStatement statement = connection.prepareStatement(
						"SELECT body FROM wecom_message WHERE instr(body, ?) > 0 ORDER BY seq DESC LIMIT 800")) {
			statement.setString(1, botId);
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					String room = roomOf(rows.getString(1), botId);
					if (roomId(room) && !ids.contains(room)) {
						ids.add(room);
					}
				}
			}
		}
		catch (Exception exception) {
			return ids;
		}
		return ids;
	}

	private static String roomOf(String body, String botId) {
		try {
			JsonNode node = JSON.readTree(body);
			String room = node.path("roomid").asText("");
			if (room.isBlank()) {
				return "";
			}
			for (JsonNode member : node.path("tolist")) {
				if (botId.equals(member.asText(""))) {
					return room;
				}
			}
			return "";
		}
		catch (RuntimeException exception) {
			return "";
		}
	}

	private String roomName(String roomId) {
		if (!roomId(roomId)) {
			return "";
		}
		String access = token();
		if (access.isBlank()) {
			return "";
		}
		try {
			HttpRequest request = HttpRequest.newBuilder(
					URI.create("https://qyapi.weixin.qq.com/cgi-bin/msgaudit/groupchat/get?access_token=" + access))
				.timeout(Duration.ofSeconds(4))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString("{\"roomid\":\"" + roomId + "\"}"))
				.build();
			HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
			JsonNode node = JSON.readTree(response.body());
			if (node.path("errcode").asInt(-1) != 0) {
				return "";
			}
			return node.path("roomname").asText("").strip();
		}
		catch (Exception exception) {
			return "";
		}
	}

	private String token() {
		if (!credentials()) {
			return "";
		}
		if (!token.isBlank() && System.currentTimeMillis() < tokenUntil) {
			return token;
		}
		try {
			URI uri = URI.create("https://qyapi.weixin.qq.com/cgi-bin/gettoken?corpid=" + archive.corpId().strip()
					+ "&corpsecret=" + archive.secret().strip());
			HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8)).GET().build();
			HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
			JsonNode node = JSON.readTree(response.body());
			if (node.path("errcode").asInt(-1) != 0) {
				return "";
			}
			token = node.path("access_token").asText("");
			tokenUntil = System.currentTimeMillis() + 5_000_000L;
			return token;
		}
		catch (Exception exception) {
			return "";
		}
	}

	private boolean credentials() {
		return archive.corpId() != null && !archive.corpId().isBlank() && archive.secret() != null
				&& !archive.secret().isBlank();
	}

	private static boolean roomId(String id) {
		return id != null && id.matches("[A-Za-z0-9_-]{1,128}");
	}

	private static String label(WecomRoomEntity room) {
		if (!room.getName().isBlank()) {
			return room.getName();
		}
		String id = room.getChatId();
		return "群 " + (id.length() <= 6 ? id : id.substring(id.length() - 6));
	}

	public record Room(String id, String name) {
	}

}
