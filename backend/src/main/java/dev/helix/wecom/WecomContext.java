package dev.helix.wecom;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.LongSupplier;

import dev.helix.agentkit.HomeObjectStore;
import dev.helix.auth.GitlabLoginEntity;
import dev.helix.auth.GitlabLoginRepository;
import dev.helix.auth.GitlabUser;
import dev.helix.wecom.archive.WecomArchiveCatalog;
import dev.helix.wecom.archive.WecomArchiveCatalog.Line;
import dev.helix.wecom.archive.WecomArchiveCatalog.Media;
import dev.helix.wecom.archive.WecomArchiveJob;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 群里的新消息进回调时，存档往往还没入库。先补拉到这条出现，再把这个群最近 5 条交给 agent。
 * 每条带发送人身份。更早的消息让 agent 调用 wecom_archive，按桶和坐标往前查。
 */
@Component
public class WecomContext {

	static final int LIMIT = 5;

	static final long WAIT = Duration.ofSeconds(60).toMillis();

	static final int PACE = 3_000;

	private static final int CLIP = 800;

	private final WecomArchiveCatalog catalog;

	private final BooleanSupplier refresh;

	private final LongSupplier clock;

	private final IntConsumer pause;

	private final Function<String, String> names;

	private final Consumer<List<Line>> prepare;

	private final Function<String, String> links;

	@Autowired
	WecomContext(WecomArchiveCatalog catalog, ObjectProvider<WecomArchiveJob> jobs, GitlabLoginRepository logins,
			HomeObjectStore objects) {
		this(catalog, () -> {
			WecomArchiveJob job = jobs.getIfAvailable();
			return job != null && job.catchUp();
		}, System::currentTimeMillis, WecomContext::pause, sender -> name(logins, sender), lines -> {
			WecomArchiveJob job = jobs.getIfAvailable();
			if (job != null) {
				job.materialize(lines);
			}
		}, objects::url);
	}

	public WecomContext(WecomArchiveCatalog catalog, BooleanSupplier refresh, LongSupplier clock, IntConsumer pause) {
		this(catalog, refresh, clock, pause, WecomContext::raw);
	}

	public WecomContext(WecomArchiveCatalog catalog, BooleanSupplier refresh, LongSupplier clock, IntConsumer pause,
			Function<String, String> names) {
		this(catalog, refresh, clock, pause, names, lines -> {
		}, key -> "");
	}

	public WecomContext(WecomArchiveCatalog catalog, BooleanSupplier refresh, LongSupplier clock, IntConsumer pause,
			Function<String, String> names, Consumer<List<Line>> prepare, Function<String, String> links) {
		this.catalog = catalog;
		this.refresh = refresh;
		this.clock = clock;
		this.pause = pause;
		this.names = names == null ? WecomContext::raw : names;
		this.prepare = prepare == null ? lines -> {
		} : prepare;
		this.links = links == null ? key -> "" : links;
	}

	public Turn withRecent(String chatType, String chatId, String said, String question) {
		if (!"group".equals(chatType) || chatId == null || chatId.isBlank()) {
			return new Turn(question, List.of());
		}
		String bucket = "room:" + chatId.strip();
		long deadline = clock.getAsLong() + WAIT;
		boolean archiveOn = false;
		boolean seen = false;
		List<Line> lines = List.of();
		while (true) {
			boolean pulled = false;
			try {
				pulled = refresh.getAsBoolean();
			}
			catch (RuntimeException ignored) {
				// 这一轮没拉到，用库里已有的继续等。
			}
			archiveOn |= pulled;
			lines = catalog.latest(bucket, 0, 30);
			boolean arrived = contains(lines, said);
			if (!pulled || (arrived && seen) || clock.getAsLong() >= deadline || Thread.currentThread().isInterrupted()) {
				seen = arrived;
				break;
			}
			seen = arrived;
			pause.accept(PACE);
		}
		List<Line> shown = lines.size() <= LIMIT ? lines : lines.subList(lines.size() - LIMIT, lines.size());
		prepare.accept(List.copyOf(shown));
		return new Turn(prompt(chatId.strip(), bucket, shown, question, archiveOn && !seen), attachments(shown));
	}

	public String query(String bucket, long afterTime, long afterSeq, long beforeTime, long beforeSeq, String sender,
			String text, int limit) {
		String key = bucket == null ? "" : bucket.strip();
		if (key.isEmpty()) {
			return "要填桶。群是 room: 加群 id。";
		}
		int size = limit < 1 ? LIMIT : Math.min(limit, 30);
		String wantedSender = sender == null ? "" : sender.strip();
		String wantedText = text == null ? "" : text.strip();
		List<Line> found;
		if (beforeTime > 0 || beforeSeq > 0) {
			found = matching(catalog.earlier(key, beforeTime, beforeSeq, 30), wantedSender, wantedText, size);
		}
		else if (afterTime > 0 || afterSeq > 0) {
			found = catalog.find(key, afterTime, afterSeq, 0, wantedSender, wantedText, size);
		}
		else {
			found = matching(catalog.latest(key, 0, 30), wantedSender, wantedText, size);
		}
		if (found.isEmpty()) {
			return "桶 " + key + " 没有更多消息。";
		}
		prepare.accept(found);
		StringBuilder textBody = new StringBuilder();
		textBody.append("这是企微会话存档，桶 ").append(key).append("，共 ").append(found.size()).append(" 条。每条都带发送人身份。\n");
		textBody.append(render(found));
		Line oldest = found.get(0);
		textBody.append("还要更早：wecom_archive 的 beforeTime=").append(oldest.msgtime()).append(" beforeSeq=")
				.append(oldest.seq()).append("。\n");
		return textBody.toString().stripTrailing();
	}

	private String prompt(String chatId, String bucket, List<Line> lines, String question, boolean late) {
		StringBuilder text = new StringBuilder();
		text.append("这是企微群消息。群 id 是 ").append(chatId).append("，存档桶是 ").append(bucket).append("。\n");
		if (late) {
			text.append("刚刚这句还没进存档，下面可能缺了最近几条。\n");
		}
		if (lines.isEmpty()) {
			text.append("存档里还没有这个群的消息。\n");
		}
		else {
			text.append("下面是这个群最近 ").append(lines.size()).append(" 条，每条都带了发送人身份：\n");
			text.append(render(lines));
		}
		text.append("\n当前要回答的是：").append(question).append('\n');
		text.append("更早的消息调用工具 wecom_archive。bucket 填 ").append(bucket).append("。");
		if (!lines.isEmpty()) {
			Line oldest = lines.get(0);
			text.append("查这几条之前的：beforeTime 填 ").append(oldest.msgtime()).append("，beforeSeq 填 ").append(oldest.seq())
					.append("。");
		}
		text.append("limit 是条数，1 到 30，不写是 5。sender 填发送人的企微 id，text 填内容里的词，不需要就留空。afterTime 和 afterSeq 用来查某个坐标之后的消息。");
		return text.toString();
	}

	private List<Attachment> attachments(List<Line> lines) {
		List<Attachment> found = new ArrayList<>();
		for (Line line : lines) {
			for (Media media : catalog.media(line.msgtime(), line.seq())) {
				String url = links.apply(media.objectKey());
				if (url == null || url.isBlank()) {
					continue;
				}
				String name = media.name() == null || media.name().isBlank() ? "附件" : media.name();
				found.add(new Attachment(name, url));
			}
		}
		return List.copyOf(found);
	}

	private String render(List<Line> lines) {
		StringBuilder text = new StringBuilder();
		for (Line line : lines) {
			text.append(hour(line.sentAt())).append(' ').append(names.apply(line.sender()));
			text.append(" time=").append(line.msgtime()).append(" seq=").append(line.seq()).append('\n');
			text.append(clip(line.content())).append('\n');
			for (Media media : catalog.media(line.msgtime(), line.seq())) {
				String url = links.apply(media.objectKey());
				if (url == null || url.isBlank()) {
					continue;
				}
				String name = media.name() == null || media.name().isBlank() ? "附件" : media.name();
				text.append(name).append(' ').append(url).append('\n');
			}
		}
		return text.toString();
	}

	private static List<Line> matching(List<Line> lines, String sender, String text, int limit) {
		List<Line> kept = new ArrayList<>();
		for (Line line : lines) {
			if (!sender.isEmpty() && !sender.equals(line.sender())) {
				continue;
			}
			if (!text.isEmpty() && (line.content() == null || !line.content().contains(text))) {
				continue;
			}
			kept.add(line);
		}
		if (kept.size() > limit) {
			kept = new ArrayList<>(kept.subList(kept.size() - limit, kept.size()));
		}
		return kept;
	}

	private static boolean contains(List<Line> lines, String said) {
		for (int index = lines.size() - 1; index >= 0; index--) {
			if (same(lines.get(index).content(), said)) {
				return true;
			}
		}
		return false;
	}

	private static String name(GitlabLoginRepository logins, String sender) {
		String id = sender == null ? "" : sender.strip();
		if (id.isEmpty()) {
			return "有人";
		}
		GitlabLoginEntity login = logins.findByUsername(id).or(() -> logins.findFirstByLdapUid(id)).orElse(null);
		if (login == null || login.user() == null) {
			return id;
		}
		GitlabUser user = login.user();
		return WecomIdentity.person(id, user.username(), user.name());
	}

	private static String raw(String sender) {
		return sender == null || sender.isBlank() ? "有人" : sender.strip();
	}

	private static void pause(int millis) {
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
		}
	}

	private static boolean same(String archived, String said) {
		if (said == null || said.isBlank()) {
			return false;
		}
		return archived != null && archived.strip().equals(said.strip());
	}

	private static String hour(String sentAt) {
		if (sentAt != null && sentAt.length() >= 16) {
			return sentAt.substring(11, 16);
		}
		return sentAt == null ? "" : sentAt;
	}

	public record Attachment(String name, String url) {
	}

	public record Turn(String prompt, List<Attachment> files) {
	}

	private static String clip(String content) {
		String text = content == null ? "" : content.replace('\n', ' ').strip();
		return text.length() <= CLIP ? text : text.substring(0, CLIP) + "…";
	}

}
