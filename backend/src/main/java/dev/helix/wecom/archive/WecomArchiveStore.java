package dev.helix.wecom.archive;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 游标留在主库。消息按上海日历日拆到单独的库文件，附件按同一天放在旁边的目录。
 * 淘汰时删掉这一天的库和目录，不靠事后扫全表。
 */
final class WecomArchiveStore implements AutoCloseable {

	private final Connection meta;

	private final Path daysDirectory;

	private final Path filesDirectory;

	private final Map<LocalDate, Connection> days = new HashMap<>();

	WecomArchiveStore(Path database) throws SQLException {
		Path file = database.toAbsolutePath();
		Path parent = file.getParent() == null ? Path.of(".") : file.getParent();
		daysDirectory = parent.resolve("wecom-archive-days");
		filesDirectory = parent.resolve("wecom-archive-files");
		try {
			Files.createDirectories(daysDirectory);
			Files.createDirectories(filesDirectory);
			if (file.getParent() != null) {
				Files.createDirectories(file.getParent());
			}
		}
		catch (IOException exception) {
			throw new SQLException("无法创建存档目录", exception);
		}
		meta = open(file);
		try (Statement statement = meta.createStatement()) {
			statement.execute("""
					CREATE TABLE IF NOT EXISTS wecom_cursor (
					  id INTEGER PRIMARY KEY CHECK (id = 1),
					  seq INTEGER NOT NULL
					)
					""");
		}
		migrate();
	}

	long cursor() throws SQLException {
		try (Statement statement = meta.createStatement();
				ResultSet rows = statement.executeQuery("SELECT seq FROM wecom_cursor WHERE id = 1")) {
			return rows.next() ? rows.getLong(1) : 0L;
		}
	}

	void cursor(long seq) throws SQLException {
		try (PreparedStatement statement = meta.prepareStatement("""
				INSERT INTO wecom_cursor(id, seq) VALUES (1, ?)
				ON CONFLICT(id) DO UPDATE SET seq = excluded.seq
				""")) {
			statement.setLong(1, seq);
			statement.executeUpdate();
		}
	}

	long nextBotSeq() throws SQLException {
		try (Statement statement = meta.createStatement()) {
			statement.execute("""
					CREATE TABLE IF NOT EXISTS wecom_bot_seq (
					  id INTEGER PRIMARY KEY,
					  seq INTEGER NOT NULL
					)
					""");
		}
		synchronized (this) {
			long next = 10_000_000_000_000L;
			try (PreparedStatement statement = meta.prepareStatement("SELECT seq FROM wecom_bot_seq WHERE id = 1");
					ResultSet rows = statement.executeQuery()) {
				if (rows.next()) {
					next = rows.getLong(1) + 1;
				}
			}
			try (PreparedStatement statement = meta.prepareStatement("""
					INSERT INTO wecom_bot_seq(id, seq) VALUES (1, ?)
					ON CONFLICT(id) DO UPDATE SET seq = excluded.seq
					""")) {
				statement.setLong(1, next);
				statement.executeUpdate();
			}
			return next;
		}
	}

	void save(long seq, WecomArchiveMessages.Conversation conversation, String sender, String sentAt, long msgtime,
			String msgtype, String content, String body, int files) throws SQLException {
		insert(WecomArchiveMessages.day(msgtime), seq, conversation.key(), conversation.kind(), sender, sentAt, msgtime,
				msgtype, content, body, files);
	}

	List<Pending> pending(int limit) throws SQLException {
		List<Pending> found = new ArrayList<>();
		for (LocalDate day : dayFiles()) {
			try (PreparedStatement statement = day(day).prepareStatement("""
					SELECT seq, msgtime, body FROM wecom_message
					WHERE files < 0 AND file_tries < 3
					ORDER BY seq
					""");
					ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					found.add(new Pending(rows.getLong(1), rows.getLong(2), rows.getString(3)));
				}
			}
		}
		found.sort(Comparator.comparingLong(Pending::seq).reversed());
		return found.size() <= limit ? found : List.copyOf(found.subList(0, limit));
	}

	void clearFiles(Pending message) throws SQLException {
		LocalDate day = WecomArchiveMessages.day(message.msgtime());
		try (PreparedStatement statement = day(day).prepareStatement("SELECT path FROM wecom_file WHERE seq = ?")) {
			statement.setLong(1, message.seq());
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					try {
						Files.deleteIfExists(Path.of(rows.getString(1)));
					}
					catch (IOException exception) {
						throw new SQLException("无法删除半成品附件 seq=" + message.seq(), exception);
					}
				}
			}
		}
		try (PreparedStatement statement = day(day).prepareStatement("DELETE FROM wecom_file WHERE seq = ?")) {
			statement.setLong(1, message.seq());
			statement.executeUpdate();
		}
	}

	Path file(Pending message, int ord, String name) {
		String ext = extension(name);
		return filesDirectory.resolve(WecomArchiveMessages.day(message.msgtime()).toString())
				.resolve(message.seq() + "-" + ord + "." + ext);
	}

	void addFile(Pending message, int ord, String name, long bytes, Path path, String object) throws SQLException {
		try (PreparedStatement statement = day(WecomArchiveMessages.day(message.msgtime())).prepareStatement("""
				INSERT INTO wecom_file(seq, ord, name, bytes, path, object)
				VALUES (?, ?, ?, ?, ?, ?)
				""")) {
			statement.setLong(1, message.seq());
			statement.setInt(2, ord);
			statement.setString(3, name);
			statement.setLong(4, bytes);
			statement.setString(5, path.toAbsolutePath().toString());
			statement.setString(6, object == null ? "" : object);
			statement.executeUpdate();
		}
	}

	Pending findPending(long msgtime, long seq) throws SQLException {
		try (PreparedStatement statement = day(WecomArchiveMessages.day(msgtime)).prepareStatement("""
				SELECT seq, msgtime, body FROM wecom_message
				WHERE seq = ? AND files < 0 AND file_tries < 3
				""")) {
			statement.setLong(1, seq);
			try (ResultSet rows = statement.executeQuery()) {
				return rows.next() ? new Pending(rows.getLong(1), rows.getLong(2), rows.getString(3)) : null;
			}
		}
	}

	List<Held> files(long msgtime, long seq) throws SQLException {
		List<Held> found = new ArrayList<>();
		try (PreparedStatement statement = day(WecomArchiveMessages.day(msgtime)).prepareStatement("""
				SELECT ord, name, path, object FROM wecom_file WHERE seq = ? ORDER BY ord
				""")) {
			statement.setLong(1, seq);
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					found.add(new Held(seq, msgtime, rows.getInt(1), rows.getString(2), rows.getString(3),
							rows.getString(4) == null ? "" : rows.getString(4)));
				}
			}
		}
		return found;
	}

	List<Held> unpublished(int limit) throws SQLException {
		List<Held> found = new ArrayList<>();
		for (LocalDate day : dayFiles()) {
			try (PreparedStatement statement = day(day).prepareStatement("""
					SELECT f.seq, m.msgtime, f.ord, f.name, f.path, f.object
					FROM wecom_file f
					JOIN wecom_message m ON m.seq = f.seq
					WHERE f.object = ''
					ORDER BY f.seq DESC
					""");
					ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					found.add(new Held(rows.getLong(1), rows.getLong(2), rows.getInt(3), rows.getString(4),
							rows.getString(5), ""));
				}
			}
		}
		found.sort(Comparator.comparingLong(Held::seq).reversed());
		return found.size() <= limit ? found : List.copyOf(found.subList(0, limit));
	}

	void object(long msgtime, long seq, int ord, String objectKey) throws SQLException {
		try (PreparedStatement statement = day(WecomArchiveMessages.day(msgtime)).prepareStatement(
				"UPDATE wecom_file SET object = ? WHERE seq = ? AND ord = ?")) {
			statement.setString(1, objectKey);
			statement.setLong(2, seq);
			statement.setInt(3, ord);
			statement.executeUpdate();
		}
	}

	void markDone(Pending message, int files) throws SQLException {
		try (PreparedStatement statement = day(WecomArchiveMessages.day(message.msgtime())).prepareStatement(
				"UPDATE wecom_message SET files = ? WHERE seq = ?")) {
			statement.setInt(1, files);
			statement.setLong(2, message.seq());
			statement.executeUpdate();
		}
	}

	void markTry(Pending message) throws SQLException {
		try (PreparedStatement statement = day(WecomArchiveMessages.day(message.msgtime())).prepareStatement(
				"UPDATE wecom_message SET file_tries = file_tries + 1 WHERE seq = ?")) {
			statement.setLong(1, message.seq());
			statement.executeUpdate();
		}
	}

	Expired expire(LocalDate today, int retainDays) throws SQLException {
		LocalDate keepFrom = WecomArchiveRetention.oldestKept(today, retainDays);
		int removed = 0;
		for (LocalDate day : dayFiles()) {
			if (!WecomArchiveRetention.drop(day, today, retainDays)) {
				continue;
			}
			Connection connection = days.remove(day);
			if (connection != null) {
				connection.close();
			}
			delete(daysDirectory.resolve(day + ".db"));
			delete(daysDirectory.resolve(day + ".db-wal"));
			delete(daysDirectory.resolve(day + ".db-shm"));
			deleteTree(filesDirectory.resolve(day.toString()));
			removed++;
		}
		return new Expired(removed, keepFrom);
	}

	@Override
	public void close() throws SQLException {
		for (Connection connection : days.values()) {
			connection.close();
		}
		meta.close();
	}

	private void migrate() throws SQLException {
		if (!table(meta, "wecom_message")) {
			return;
		}
		try (Statement statement = meta.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT seq, conversation_key, kind, sender, sent_at, msgtime, msgtype, content, body
						FROM wecom_message
						""")) {
			while (rows.next()) {
				String body = rows.getString(9);
				int files = body != null && body.contains("sdkfileid") ? -1 : 0;
				insert(WecomArchiveMessages.day(rows.getLong(6)), rows.getLong(1), rows.getString(2), rows.getString(3),
						rows.getString(4), rows.getString(5), rows.getLong(6), rows.getString(7), rows.getString(8),
						body, files);
			}
		}
		try (Statement statement = meta.createStatement()) {
			statement.execute("DROP TABLE wecom_message");
		}
	}

	private void insert(LocalDate day, long seq, String key, String kind, String sender, String sentAt, long msgtime,
			String msgtype, String content, String body, int files) throws SQLException {
		try (PreparedStatement statement = day(day).prepareStatement("""
				INSERT INTO wecom_message(
				  seq, conversation_key, kind, sender, sent_at, msgtime, msgtype, content, body, files, file_tries)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)
				ON CONFLICT(seq) DO UPDATE SET
				  conversation_key = excluded.conversation_key,
				  kind = excluded.kind,
				  sender = excluded.sender,
				  sent_at = excluded.sent_at,
				  msgtime = excluded.msgtime,
				  msgtype = excluded.msgtype,
				  content = excluded.content,
				  body = excluded.body
				""")) {
			statement.setLong(1, seq);
			statement.setString(2, key);
			statement.setString(3, kind);
			statement.setString(4, sender);
			statement.setString(5, sentAt);
			statement.setLong(6, msgtime);
			statement.setString(7, msgtype);
			statement.setString(8, content);
			statement.setString(9, body);
			statement.setInt(10, files);
			statement.executeUpdate();
		}
	}

	private Connection day(LocalDate day) throws SQLException {
		Connection existing = days.get(day);
		if (existing != null) {
			return existing;
		}
		Connection connection = open(daysDirectory.resolve(day + ".db"));
		try (Statement statement = connection.createStatement()) {
			statement.execute("""
					CREATE TABLE IF NOT EXISTS wecom_message (
					  seq INTEGER PRIMARY KEY,
					  conversation_key TEXT NOT NULL,
					  kind TEXT NOT NULL,
					  sender TEXT NOT NULL,
					  sent_at TEXT NOT NULL,
					  msgtime INTEGER NOT NULL,
					  msgtype TEXT NOT NULL,
					  content TEXT NOT NULL,
					  body TEXT NOT NULL,
					  files INTEGER NOT NULL,
					  file_tries INTEGER NOT NULL
					)
					""");
			statement.execute(
					"CREATE INDEX IF NOT EXISTS idx_wecom_message_conv_time ON wecom_message(conversation_key, msgtime)");
			statement.execute("""
					CREATE TABLE IF NOT EXISTS wecom_file (
					  seq INTEGER NOT NULL,
					  ord INTEGER NOT NULL,
					  name TEXT NOT NULL,
					  bytes INTEGER NOT NULL,
					  path TEXT NOT NULL,
					  object TEXT NOT NULL DEFAULT '',
					  PRIMARY KEY (seq, ord)
					)
					""");
			try {
				statement.execute("ALTER TABLE wecom_file ADD COLUMN object TEXT NOT NULL DEFAULT ''");
			}
			catch (SQLException ignored) {
				// 这一列已经在。
			}
		}
		days.put(day, connection);
		return connection;
	}

	private List<LocalDate> dayFiles() throws SQLException {
		if (!Files.isDirectory(daysDirectory)) {
			return List.of();
		}
		try (Stream<Path> listing = Files.list(daysDirectory)) {
			List<LocalDate> found = new ArrayList<>();
			for (Path path : listing.toList()) {
				String name = path.getFileName().toString();
				if (!name.endsWith(".db")) {
					continue;
				}
				try {
					found.add(LocalDate.parse(name.substring(0, name.length() - 3)));
				}
				catch (RuntimeException ignored) {
					// 目录里的其他 db 文件不参与淘汰。
				}
			}
			return found;
		}
		catch (IOException exception) {
			throw new SQLException("无法列出按天存放的存档", exception);
		}
	}

	private static Connection open(Path file) throws SQLException {
		Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
		try (Statement statement = connection.createStatement()) {
			statement.execute("PRAGMA journal_mode=WAL");
			statement.execute("PRAGMA busy_timeout=5000");
		}
		return connection;
	}

	private static boolean table(Connection connection, String name) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?")) {
			statement.setString(1, name);
			try (ResultSet rows = statement.executeQuery()) {
				return rows.next();
			}
		}
	}

	private static void delete(Path path) throws SQLException {
		try {
			Files.deleteIfExists(path);
		}
		catch (IOException exception) {
			throw new SQLException("无法删除过期存档 " + path.getFileName(), exception);
		}
	}

	private static void deleteTree(Path root) throws SQLException {
		if (!Files.exists(root)) {
			return;
		}
		try (Stream<Path> walk = Files.walk(root)) {
			List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
			for (Path path : paths) {
				Files.deleteIfExists(path);
			}
		}
		catch (IOException exception) {
			throw new SQLException("无法删除过期附件 " + root.getFileName(), exception);
		}
	}

	private static String extension(String name) {
		int dot = name == null ? -1 : name.lastIndexOf('.');
		if (dot < 0 || dot == name.length() - 1) {
			return "bin";
		}
		String ext = name.substring(dot + 1).replaceAll("[^A-Za-z0-9]", "");
		if (ext.isEmpty() || ext.length() > 8) {
			return "bin";
		}
		return ext.toLowerCase();
	}

	record Pending(long seq, long msgtime, String body) {
	}

	record Held(long seq, long msgtime, int ord, String name, String path, String objectKey) {
	}

	record Expired(int days, LocalDate keepFrom) {
	}

}
