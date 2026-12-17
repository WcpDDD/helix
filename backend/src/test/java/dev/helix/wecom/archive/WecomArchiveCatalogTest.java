package dev.helix.wecom.archive;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WecomArchiveCatalogTest {

	@Test
	void nextBatchFollowsTimeThenSeqAndStaysInsideTheChosenBuckets() throws Exception {
		Path dir = Files.createTempDirectory("archive-catalog");
		Path database = dir.resolve("wecom-archive.db");
		long first = 1_796_026_000_000L;
		long second = first + 60_000;
		try (WecomArchiveStore store = new WecomArchiveStore(database)) {
			store.save(10, new WecomArchiveMessages.Conversation("room", "room:a"), "ann",
					WecomArchiveMessages.sentAt(first), first, "text", "第一条", "{}", 0);
			store.save(9, new WecomArchiveMessages.Conversation("direct", "dm:ann:bob"), "bob",
					WecomArchiveMessages.sentAt(second), second, "text", "私聊一句", "{}", 0);
			store.save(11, new WecomArchiveMessages.Conversation("room", "room:b"), "ann",
					WecomArchiveMessages.sentAt(second), second, "text", "第二条", "{}", 0);
		}
		WecomArchiveCatalog catalog = new WecomArchiveCatalog(
				new WecomArchiveProperties(false, "", "", "", "", "", database.toString(), 7));

		List<WecomArchiveCatalog.Line> all = catalog.next(0, 0, null, 10);
		List<WecomArchiveCatalog.Line> room = catalog.next(first, 10, List.of("room:b"), 10);
		WecomArchiveCatalog.Coordinate tip = catalog.tip();

		assertThat(all).extracting(WecomArchiveCatalog.Line::content).containsExactly("第一条", "私聊一句", "第二条");
		assertThat(catalog.next(second, 9, null, 10)).extracting(WecomArchiveCatalog.Line::content).containsExactly("第二条");
		assertThat(room).extracting(WecomArchiveCatalog.Line::bucket).containsExactly("room:b");
		assertThat(catalog.next(second, 11, null, 10)).isEmpty();
		assertThat(catalog.buckets()).extracting(WecomArchiveCatalog.Bucket::key)
				.containsExactlyInAnyOrder("room:b", "dm:ann:bob", "room:a");
		assertThat(catalog.buckets().get(2).key()).isEqualTo("room:a");
		assertThat(catalog.latest("room:a", first, 10)).extracting(WecomArchiveCatalog.Line::content).containsExactly("第一条");
		assertThat(catalog.latest("room:b", 0, 1)).extracting(WecomArchiveCatalog.Line::content).containsExactly("第二条");
		assertThat(tip.time()).isEqualTo(second);
		assertThat(tip.seq()).isEqualTo(11);
		assertThat(catalog.find("", 0, 0, 0, "", "私聊", 10)).extracting(WecomArchiveCatalog.Line::bucket)
				.containsExactly("dm:ann:bob");
	}

}
