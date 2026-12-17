package dev.helix.wecom.archive;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class WecomArchiveMessagesTest {

	private final JsonMapper json = new JsonMapper();

	@Test
	void groupMessagesShareTheRoomBucket() {
		JsonNode body = json.readTree("""
				{"from":"ChenXinPei2244","tolist":["LiGuoChi","aibot"],"roomid":"wr-room","msgtype":"text","text":{"content":"@产研Agent 说个话"}}
				""");

		WecomArchiveMessages.Conversation conversation = WecomArchiveMessages.bucket(body);

		assertThat(conversation.kind()).isEqualTo("room");
		assertThat(conversation.key()).isEqualTo("room:wr-room");
		assertThat(WecomArchiveMessages.content(body)).isEqualTo("@产研Agent 说个话");
	}

	@Test
	void directMessagesFromEitherSideShareOneBucket() {
		JsonNode left = json.readTree("""
				{"from":"bob","tolist":["ann"],"roomid":"","msgtype":"text","text":{"content":"在吗"}}
				""");
		JsonNode right = json.readTree("""
				{"from":"ann","tolist":["bob"],"roomid":"","msgtype":"image","image":{"sdkfileid":"f"}}
				""");

		assertThat(WecomArchiveMessages.bucket(left).key()).isEqualTo("dm:ann:bob");
		assertThat(WecomArchiveMessages.bucket(right).key()).isEqualTo("dm:ann:bob");
		assertThat(WecomArchiveMessages.bucket(left).kind()).isEqualTo("direct");
		assertThat(WecomArchiveMessages.content(right)).isEqualTo("[图片]");
	}

	@Test
	void sentAtUsesShanghaiTime() {
		assertThat(WecomArchiveMessages.sentAt(1_796_028_199_000L)).isEqualTo("2026-11-30 16:43:19");
	}

	@Test
	void sevenCalendarDaysStayAndTheEighthDayDrops() {
		LocalDate today = LocalDate.of(2026, 11, 30);

		assertThat(WecomArchiveRetention.oldestKept(today, 7)).isEqualTo(LocalDate.of(2026, 11, 24));
		assertThat(WecomArchiveRetention.drop(LocalDate.of(2026, 11, 23), today, 7)).isTrue();
		assertThat(WecomArchiveRetention.drop(LocalDate.of(2026, 11, 24), today, 7)).isFalse();
	}

	@Test
	void attachmentsIncludeNestedFileIds() {
		JsonNode body = json.readTree("""
				{"msgtype":"mixed","mixed":{"item":[{"type":"image","content":"{\\"image\\":{\\"sdkfileid\\":\\"nested\\"}}"}]},"image":{"sdkfileid":"plain"}}
				""");

		assertThat(WecomArchiveMessages.attachments(body)).extracting(WecomArchiveMessages.Attachment::sdkfileid)
				.containsExactly("nested", "plain");
		assertThat(WecomArchiveMessages.attachments(body).get(0).name()).isEqualTo("image.jpg");
	}

}
