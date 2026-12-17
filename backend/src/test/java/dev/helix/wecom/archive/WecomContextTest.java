package dev.helix.wecom.archive;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import dev.helix.agentkit.HomeDelegate;
import dev.helix.wecom.WecomContext;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WecomContextTest {

	@Test
	void groupMentionKeepsThePreviousLinesInThatRoom() throws Exception {
		Path dir = Files.createTempDirectory("wecom-context");
		Path database = dir.resolve("wecom-archive.db");
		long now = System.currentTimeMillis();
		long earlier = now - 60_000;
		try (WecomArchiveStore store = new WecomArchiveStore(database)) {
			store.save(1, new WecomArchiveMessages.Conversation("room", "room:wr1"), "zhangsan",
					WecomArchiveMessages.sentAt(earlier), earlier, "text", "导入公式报错", "{}", 0);
			store.save(2, new WecomArchiveMessages.Conversation("room", "room:wr1"), "lisi",
					WecomArchiveMessages.sentAt(now), now, "text", "@Helix 看一下", "{}", 0);
			store.save(3, new WecomArchiveMessages.Conversation("room", "room:other"), "zhangsan",
					WecomArchiveMessages.sentAt(now), now, "text", "别的群", "{}", 0);
		}
		WecomArchiveCatalog catalog = new WecomArchiveCatalog(
				new WecomArchiveProperties(false, "", "", "", "", "", database.toString(), 7));
		int[] refreshed = { 0 };
		WecomContext context = new WecomContext(catalog, () -> {
			refreshed[0]++;
			return true;
		}, System::currentTimeMillis, millis -> {
		});

		String prompt = context.withRecent("group", "wr1", "@Helix 看一下", "看一下").prompt();

		assertThat(prompt).contains("导入公式报错");
		assertThat(prompt).contains("@Helix 看一下");
		assertThat(prompt).contains("这是企微群消息");
		assertThat(prompt).contains("room:wr1");
		assertThat(prompt).contains("zhangsan");
		assertThat(prompt).contains("wecom_archive");
		assertThat(prompt).contains("当前要回答的是：看一下");
		assertThat(prompt).doesNotContain("别的群");
		assertThat(prompt).doesNotContain("还没进存档");
		assertThat(refreshed[0]).isEqualTo(2);
		assertThat(context.withRecent("single", "", "你好", "你好").prompt()).isEqualTo("你好");
	}

	@Test
	void waitsUntilTheMentionLandsAndThenReadsTheLineBeforeIt() throws Exception {
		Path dir = Files.createTempDirectory("wecom-context-wait");
		Path database = dir.resolve("wecom-archive.db");
		AtomicLong now = new AtomicLong(System.currentTimeMillis());
		try (WecomArchiveStore store = new WecomArchiveStore(database)) {
			store.save(1, new WecomArchiveMessages.Conversation("room", "room:wr1"), "zhangsan",
					WecomArchiveMessages.sentAt(now.get() - 600_000), now.get() - 600_000, "text", "更早的", "{}", 0);
			WecomArchiveCatalog catalog = new WecomArchiveCatalog(
					new WecomArchiveProperties(false, "", "", "", "", "", database.toString(), 7));
			int[] refreshed = { 0 };
			WecomContext context = new WecomContext(catalog, () -> {
				refreshed[0]++;
				if (refreshed[0] == 3) {
					try {
						store.save(2, new WecomArchiveMessages.Conversation("room", "room:wr1"), "zhangsan",
								WecomArchiveMessages.sentAt(now.get() - 30_000), now.get() - 30_000, "text", "导入公式报错",
								"{}", 0);
						store.save(3, new WecomArchiveMessages.Conversation("room", "room:wr1"), "lisi",
								WecomArchiveMessages.sentAt(now.get() - 1_000), now.get() - 1_000, "text", "@Helix 看一下",
								"{}", 0);
					}
					catch (Exception exception) {
						throw new IllegalStateException(exception);
					}
				}
				return true;
			}, now::get, millis -> now.addAndGet(millis));

			String prompt = context.withRecent("group", "wr1", "@Helix 看一下", "看一下").prompt();

			assertThat(prompt).contains("导入公式报错");
			assertThat(prompt).contains("更早的");
			assertThat(prompt).contains("@Helix 看一下");
			assertThat(prompt).contains("wecom_archive");
			assertThat(refreshed[0]).isEqualTo(4);
		}
	}

	@Test
	void stopsAtTheCapWhenTheMentionNeverArrives() throws Exception {
		Path dir = Files.createTempDirectory("wecom-context-cap");
		Path database = dir.resolve("wecom-archive.db");
		AtomicLong now = new AtomicLong(System.currentTimeMillis());
		try (WecomArchiveStore store = new WecomArchiveStore(database)) {
			store.save(1, new WecomArchiveMessages.Conversation("room", "room:wr1"), "zhangsan",
					WecomArchiveMessages.sentAt(now.get() - 60_000), now.get() - 60_000, "text", "导入公式报错", "{}", 0);
		}
		WecomArchiveCatalog catalog = new WecomArchiveCatalog(
				new WecomArchiveProperties(false, "", "", "", "", "", database.toString(), 7));
		int[] refreshed = { 0 };
		long start = now.get();
		WecomContext context = new WecomContext(catalog, () -> {
			refreshed[0]++;
			return true;
		}, now::get, millis -> now.addAndGet(millis));

		String prompt = context.withRecent("group", "wr1", "@Helix 看一下", "看一下").prompt();

		assertThat(prompt).contains("导入公式报错");
		assertThat(prompt).contains("刚刚这句还没进存档");
		assertThat(refreshed[0]).isGreaterThan(2);
		assertThat(now.get() - start).isGreaterThanOrEqualTo(60_000L);
	}

	@Test
	void doesNotWaitWhenArchiveIsOff() throws Exception {
		Path dir = Files.createTempDirectory("wecom-context-off");
		Path database = dir.resolve("wecom-archive.db");
		long now = System.currentTimeMillis();
		try (WecomArchiveStore store = new WecomArchiveStore(database)) {
			store.save(1, new WecomArchiveMessages.Conversation("room", "room:wr1"), "zhangsan",
					WecomArchiveMessages.sentAt(now - 60_000), now - 60_000, "text", "导入公式报错", "{}", 0);
		}
		WecomArchiveCatalog catalog = new WecomArchiveCatalog(
				new WecomArchiveProperties(false, "", "", "", "", "", database.toString(), 7));
		int[] refreshed = { 0 };
		WecomContext context = new WecomContext(catalog, () -> {
			refreshed[0]++;
			return false;
		}, System::currentTimeMillis, millis -> {
		});

		String prompt = context.withRecent("group", "wr1", "@Helix 看一下", "看一下").prompt();

		assertThat(prompt).contains("导入公式报错");
		assertThat(prompt).doesNotContain("还没进存档");
		assertThat(prompt).contains("wecom_archive");
		assertThat(refreshed[0]).isEqualTo(1);
	}

	@Test
	void archiveQueryReadsTheLinesBeforeACoordinate() throws Exception {
		Path dir = Files.createTempDirectory("wecom-context-query");
		Path database = dir.resolve("wecom-archive.db");
		long first = 1_796_200_000_000L;
		long second = first + 60_000;
		try (WecomArchiveStore store = new WecomArchiveStore(database)) {
			store.save(1, new WecomArchiveMessages.Conversation("room", "room:wr1"), "zhangsan",
					WecomArchiveMessages.sentAt(first), first, "text", "更早的一句", "{}", 0);
			store.save(2, new WecomArchiveMessages.Conversation("room", "room:wr1"), "lisi",
					WecomArchiveMessages.sentAt(second), second, "text", "后一句", "{}", 0);
		}
		WecomArchiveCatalog catalog = new WecomArchiveCatalog(
				new WecomArchiveProperties(false, "", "", "", "", "", database.toString(), 7));
		WecomContext context = new WecomContext(catalog, () -> false, () -> second, millis -> {
		});

		String earlier = context.query("room:wr1", 0, 0, second, 2, "", "", 5);

		assertThat(earlier).contains("更早的一句");
		assertThat(earlier).contains("zhangsan");
		assertThat(earlier).doesNotContain("后一句");
	}

	@Test
	void attachmentLinkIsShownBesideTheMessage() throws Exception {
		Path dir = Files.createTempDirectory("wecom-context-file");
		Path database = dir.resolve("wecom-archive.db");
		Path image = dir.resolve("image.jpg");
		Files.writeString(image, "jpeg");
		long now = 1_796_300_000_000L;
		try (WecomArchiveStore store = new WecomArchiveStore(database)) {
			store.save(1, new WecomArchiveMessages.Conversation("room", "room:wr1"), "zhangsan",
					WecomArchiveMessages.sentAt(now - 60_000), now - 60_000, "image", "[图片]", "{}", 1);
			store.save(2, new WecomArchiveMessages.Conversation("room", "room:wr1"), "zhangsan",
					WecomArchiveMessages.sentAt(now), now, "text", "@Helix 看一下", "{}", 0);
			store.addFile(new WecomArchiveStore.Pending(1, now - 60_000, "{}"), 0, "image.jpg", 4, image, "wecom/1-0.jpg");
		}
		WecomArchiveCatalog catalog = new WecomArchiveCatalog(
				new WecomArchiveProperties(false, "", "", "", "", "", database.toString(), 7));
		WecomContext context = new WecomContext(catalog, () -> true, () -> now, millis -> {
		}, sender -> sender, lines -> {
		}, key -> "https://files.example/" + key);

		String prompt = context.withRecent("group", "wr1", "@Helix 看一下", "看一下").prompt();

		assertThat(prompt).contains("[图片]");
		assertThat(prompt).contains("image.jpg https://files.example/wecom/1-0.jpg");
		assertThat(context.withRecent("group", "wr1", "@Helix 看一下", "看一下").files())
				.extracting(WecomContext.Attachment::url)
				.containsExactly("https://files.example/wecom/1-0.jpg");
	}

	@Test
	void attachedFilesStayWithTheTurnWhenTheModelNamesAnother() {
		URI image = URI.create("https://files.example/wecom/1-0.jpg");
		URI spreadsheet = URI.create("https://files.example/wecom/1-1.xlsx");

		assertThat(HomeDelegate.filesFor(List.of(image), spreadsheet.toString())).containsExactly(image);
		assertThat(HomeDelegate.filesFor(List.of(), spreadsheet.toString())).containsExactly(spreadsheet);
	}

}
