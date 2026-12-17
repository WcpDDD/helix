package dev.helix.wecom.archive;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class WecomTranscriptTest {

	private final JsonMapper json = new JsonMapper();

	@Test
	void sentBotMessagesLandOnTheSameTimeline() throws Exception {
		Path dir = Files.createTempDirectory("wecom-transcript");
		WecomArchiveStore store = new WecomArchiveStore(dir.resolve("wecom-archive.db"));
		WecomTranscript transcript = new WecomTranscript(store, "bot-1");

		transcript.observe("""
				{"cmd":"aibot_send_msg","headers":{"req_id":"push-1"},"body":{"chatid":"wrROOM","chat_type":2,"msgtype":"markdown","markdown":{"content":"日报在这"}}}
				""");
		transcript.remember("req-1", "single", "", "zhangsan");
		transcript.observe("""
				{"cmd":"aibot_respond_msg","headers":{"req_id":"req-1"},"body":{"msgtype":"stream","stream":{"id":"s1","finish":false,"content":"正在看。"}}}
				""");
		transcript.observe("""
				{"cmd":"aibot_respond_msg","headers":{"req_id":"req-1"},"body":{"msgtype":"stream","stream":{"id":"s1","finish":true,"content":"根因在这里"}}}
				""");
		transcript.remember("req-2", "group", "wrROOM", "zhangsan");
		transcript.observe("""
				{"cmd":"aibot_respond_welcome_msg","headers":{"req_id":"req-2"},"body":{"msgtype":"text","text":{"content":"我是 Helix。"}}}
				""");
		transcript.observe("""
				{"cmd":"ping","headers":{"req_id":"req-3"}}
				""");

		List<Row> rows = read(dir);
		store.close();

		assertThat(rows).extracting(Row::key).containsExactly("room:wrROOM", "dm:bot-1:zhangsan", "room:wrROOM");
		assertThat(rows).extracting(Row::sender).containsOnly("bot-1");
		assertThat(rows).extracting(Row::content).containsExactly("日报在这", "根因在这里", "我是 Helix。");
		assertThat(rows).extracting(Row::files).containsOnly(0);
		assertThat(rows).allMatch(row -> row.seq() >= 10_000_000_000_000L);
		assertThat(WecomArchiveMessages.content(json.readTree(rows.get(0).body()))).isEqualTo("日报在这");
		assertThat(WecomArchiveMessages.bucket(json.readTree(rows.get(1).body())).key()).isEqualTo("dm:bot-1:zhangsan");
	}

	private static List<Row> read(Path dir) throws Exception {
		Path day = dir.resolve("wecom-archive-days").resolve(LocalDate.now(WecomArchiveMessages.SHANGHAI) + ".db");
		List<Row> rows = new ArrayList<>();
		try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + day);
				ResultSet result = connection.createStatement().executeQuery("""
						SELECT seq, conversation_key, sender, content, files, body
						FROM wecom_message ORDER BY seq
						""")) {
			while (result.next()) {
				rows.add(new Row(result.getLong(1), result.getString(2), result.getString(3), result.getString(4),
						result.getInt(5), result.getString(6)));
			}
		}
		return rows;
	}

	private record Row(long seq, String key, String sender, String content, int files, String body) {
	}

}
