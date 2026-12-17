package dev.helix.wecom.archive;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 只读时序库。按消息时间再按 seq 排，坐标用这两个数一起表示。 */
@Component
public class WecomArchiveCatalog {

	private static final Logger log = LoggerFactory.getLogger(WecomArchiveCatalog.class);

	private final WecomArchiveProperties archive;

	public WecomArchiveCatalog(WecomArchiveProperties archive) {
		this.archive = archive;
	}

	public List<Bucket> buckets() {
		Map<String, Bucket> merged = new LinkedHashMap<>();
		for (Path file : dayFiles()) {
			for (Bucket bucket : grouped(file)) {
				Bucket previous = merged.get(bucket.key());
				if (previous == null || after(bucket.latest(), bucket.seq(), previous.latest(), previous.seq())) {
					merged.put(bucket.key(), new Bucket(bucket.key(), bucket.kind(),
							(previous == null ? 0 : previous.messages()) + bucket.messages(), bucket.latest(), bucket.seq()));
				}
				else {
					merged.put(bucket.key(), new Bucket(previous.key(), previous.kind(),
							previous.messages() + bucket.messages(), previous.latest(), previous.seq()));
				}
			}
		}
		List<Bucket> listed = new ArrayList<>(merged.values());
		listed.sort(Comparator.comparingLong(Bucket::latest).reversed());
		return listed;
	}

	public Coordinate tip() {
		Coordinate tip = new Coordinate(0, 0);
		for (Line line : load(null)) {
			if (after(line.msgtime(), line.seq(), tip.time(), tip.seq())) {
				tip = new Coordinate(line.msgtime(), line.seq());
			}
		}
		return tip;
	}

	public List<Line> next(long cursorTime, long cursorSeq, List<String> buckets, int limit) {
		if (buckets != null && buckets.isEmpty()) {
			return List.of();
		}
		List<Line> found = new ArrayList<>();
		for (Line line : load(buckets)) {
			if (after(line.msgtime(), line.seq(), cursorTime, cursorSeq)) {
				found.add(line);
			}
		}
		found.sort(ORDER);
		return page(found, limit);
	}

	public List<Line> latest(String bucket, long since, int limit) {
		String key = bucket == null ? "" : bucket.strip();
		if (key.isEmpty()) {
			return List.of();
		}
		int size = limit < 1 ? 1 : Math.min(limit, 30);
		List<Line> found = new ArrayList<>();
		for (Path file : dayFiles()) {
			found.addAll(tail(file, key, since, size));
		}
		found.sort(ORDER);
		if (found.size() > size) {
			found = new ArrayList<>(found.subList(found.size() - size, found.size()));
		}
		return List.copyOf(found);
	}

	public List<Line> earlier(String bucket, long beforeTime, long beforeSeq, int limit) {
		String key = bucket == null ? "" : bucket.strip();
		if (key.isEmpty() || (beforeTime <= 0 && beforeSeq <= 0)) {
			return List.of();
		}
		int size = limit < 1 ? 1 : Math.min(limit, 30);
		List<Line> found = new ArrayList<>();
		for (Path file : dayFiles()) {
			found.addAll(head(file, key, beforeTime, beforeSeq, size));
		}
		found.sort(ORDER);
		if (found.size() > size) {
			found = new ArrayList<>(found.subList(found.size() - size, found.size()));
		}
		return List.copyOf(found);
	}

	public List<Line> find(String bucket, long afterTime, long afterSeq, long beforeTime, String sender, String text, int limit) {
		String wantedBucket = bucket == null ? "" : bucket.strip();
		String wantedSender = sender == null ? "" : sender.strip();
		String wantedText = text == null ? "" : text.strip();
		List<Line> found = new ArrayList<>();
		for (Line line : load(wantedBucket.isEmpty() ? null : List.of(wantedBucket))) {
			if ((afterTime > 0 || afterSeq > 0) && !after(line.msgtime(), line.seq(), afterTime, afterSeq)) {
				continue;
			}
			if (beforeTime > 0 && line.msgtime() > beforeTime) {
				continue;
			}
			if (!wantedSender.isEmpty() && !wantedSender.equals(line.sender())) {
				continue;
			}
			if (!wantedText.isEmpty() && !line.content().contains(wantedText)) {
				continue;
			}
			found.add(line);
		}
		found.sort(ORDER);
		return page(found, limit);
	}

	public List<Media> media(long msgtime, long seq) {
		Path file = dayFile(msgtime);
		if (!Files.isRegularFile(file)) {
			return List.of();
		}
		List<Media> found = new ArrayList<>();
		String url = "jdbc:sqlite:" + file.toAbsolutePath();
		try (Connection connection = DriverManager.getConnection(url);
				PreparedStatement statement = connection.prepareStatement("""
						SELECT name, object FROM wecom_file WHERE seq = ? AND object <> '' ORDER BY ord
						""")) {
			statement.setLong(1, seq);
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					String object = rows.getString(2);
					if (object != null && !object.isBlank()) {
						found.add(new Media(rows.getString(1) == null ? "" : rows.getString(1), object));
					}
				}
			}
		}
		catch (Exception exception) {
			log.warn("时序附件没有读到 {}", exception.getMessage());
		}
		return found;
	}

	public static boolean after(long msgtime, long seq, long cursorTime, long cursorSeq) {
		return msgtime > cursorTime || (msgtime == cursorTime && seq > cursorSeq);
	}

	private List<Line> load(List<String> buckets) {
		List<Line> lines = new ArrayList<>();
		for (Path file : dayFiles()) {
			lines.addAll(lines(file, buckets));
		}
		return lines;
	}

	private Path dayFile(long msgtime) {
		Path database = Path.of(archive.databaseFile()).toAbsolutePath();
		Path parent = database.getParent() == null ? Path.of(".") : database.getParent();
		return parent.resolve("wecom-archive-days").resolve(WecomArchiveMessages.day(msgtime) + ".db");
	}

	private List<Path> dayFiles() {
		Path database = Path.of(archive.databaseFile()).toAbsolutePath();
		Path parent = database.getParent() == null ? Path.of(".") : database.getParent();
		Path days = parent.resolve("wecom-archive-days");
		if (!Files.isDirectory(days)) {
			return List.of();
		}
		try (var listing = Files.list(days)) {
			return listing.filter(path -> path.getFileName().toString().endsWith(".db")).sorted().toList();
		}
		catch (Exception exception) {
			log.warn("时序目录没有列出来 {}", exception.getMessage());
			return List.of();
		}
	}

	private List<Bucket> grouped(Path file) {
		List<Bucket> found = new ArrayList<>();
		String url = "jdbc:sqlite:" + file.toAbsolutePath();
		try (Connection connection = DriverManager.getConnection(url);
				PreparedStatement statement = connection.prepareStatement("""
						SELECT conversation_key, kind, COUNT(*), MAX(msgtime), MAX(seq)
						FROM wecom_message GROUP BY conversation_key
						""");
				ResultSet rows = statement.executeQuery()) {
			while (rows.next()) {
				found.add(new Bucket(rows.getString(1), rows.getString(2), rows.getLong(3), rows.getLong(4), rows.getLong(5)));
			}
		}
		catch (Exception exception) {
			log.warn("时序桶没有读到 {}", exception.getMessage());
		}
		return found;
	}

	private List<Line> lines(Path file, List<String> buckets) {
		List<Line> found = new ArrayList<>();
		String url = "jdbc:sqlite:" + file.toAbsolutePath();
		String sql = """
				SELECT seq, conversation_key, kind, sender, sent_at, msgtime, content
				FROM wecom_message
				""";
		if (buckets != null && !buckets.isEmpty()) {
			sql += " WHERE conversation_key IN (" + "?,".repeat(buckets.size());
			sql = sql.substring(0, sql.length() - 1) + ")";
		}
		try (Connection connection = DriverManager.getConnection(url);
				PreparedStatement statement = connection.prepareStatement(sql)) {
			if (buckets != null) {
				for (int index = 0; index < buckets.size(); index++) {
					statement.setString(index + 1, buckets.get(index));
				}
			}
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					found.add(new Line(rows.getLong(1), rows.getString(2), rows.getString(3), rows.getString(4),
							rows.getString(5), rows.getLong(6), rows.getString(7) == null ? "" : rows.getString(7)));
				}
			}
		}
		catch (Exception exception) {
			log.warn("时序消息没有读到 {}", exception.getMessage());
		}
		return found;
	}

	private List<Line> tail(Path file, String bucket, long since, int limit) {
		List<Line> found = new ArrayList<>();
		String url = "jdbc:sqlite:" + file.toAbsolutePath();
		try (Connection connection = DriverManager.getConnection(url);
				PreparedStatement statement = connection.prepareStatement("""
						SELECT seq, conversation_key, kind, sender, sent_at, msgtime, content
						FROM wecom_message
						WHERE conversation_key = ? AND msgtime >= ?
						ORDER BY msgtime DESC, seq DESC
						LIMIT ?
						""")) {
			statement.setString(1, bucket);
			statement.setLong(2, since);
			statement.setInt(3, limit);
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					found.add(new Line(rows.getLong(1), rows.getString(2), rows.getString(3), rows.getString(4),
							rows.getString(5), rows.getLong(6), rows.getString(7) == null ? "" : rows.getString(7)));
				}
			}
		}
		catch (Exception exception) {
			log.warn("时序窗口没有读到 {}", exception.getMessage());
		}
		return found;
	}

	private List<Line> head(Path file, String bucket, long beforeTime, long beforeSeq, int limit) {
		List<Line> found = new ArrayList<>();
		String url = "jdbc:sqlite:" + file.toAbsolutePath();
		try (Connection connection = DriverManager.getConnection(url);
				PreparedStatement statement = connection.prepareStatement("""
						SELECT seq, conversation_key, kind, sender, sent_at, msgtime, content
						FROM wecom_message
						WHERE conversation_key = ?
						  AND (msgtime < ? OR (msgtime = ? AND seq < ?))
						ORDER BY msgtime DESC, seq DESC
						LIMIT ?
						""")) {
			statement.setString(1, bucket);
			statement.setLong(2, beforeTime);
			statement.setLong(3, beforeTime);
			statement.setLong(4, beforeSeq);
			statement.setInt(5, limit);
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					found.add(new Line(rows.getLong(1), rows.getString(2), rows.getString(3), rows.getString(4),
							rows.getString(5), rows.getLong(6), rows.getString(7) == null ? "" : rows.getString(7)));
				}
			}
		}
		catch (Exception exception) {
			log.warn("时序更早的消息没有读到 {}", exception.getMessage());
		}
		return found;
	}

	private static List<Line> page(List<Line> lines, int limit) {
		int size = limit < 1 ? 1 : Math.min(limit, 50);
		return lines.size() <= size ? lines : List.copyOf(lines.subList(0, size));
	}

	private static final Comparator<Line> ORDER = Comparator.comparingLong(Line::msgtime).thenComparingLong(Line::seq);

	public record Bucket(String key, String kind, long messages, long latest, long seq) {
	}

	public record Line(long seq, String bucket, String kind, String sender, String sentAt, long msgtime, String content) {
	}

	public record Media(String name, String objectKey) {
	}

	public record Coordinate(long time, long seq) {
	}

}
