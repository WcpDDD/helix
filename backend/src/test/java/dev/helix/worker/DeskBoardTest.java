package dev.helix.worker;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.helix.agentkit.AgentKitRuntime.RunSink;

import io.agentkit.api.execution.ExecutionChunk;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class DeskBoardTest {

	@TempDir
	Path root;

	private final JsonMapper json = new JsonMapper();

	@Test
	void severalChatsStayOnTheIssueWorkspace() throws Exception {
		Path space = root.resolve("issue-21");
		Files.createDirectories(space);
		Files.writeString(space.resolve(".git"), "gitdir: elsewhere\n");
		CountDownLatch started = new CountDownLatch(2);
		DeskBoard board = new DeskBoard(root, "glm-5.3", new DeskBoard.Runner() {
			@Override
			public void start(String threadId, String message, Path workspace, RunSink sink) {
				assertThat(workspace).isEqualTo(space.toAbsolutePath().normalize());
				started.countDown();
				sink.onChunk(new ExecutionChunk("收到", null, java.util.List.of(), null));
				sink.onClosed("done", null);
			}

			@Override
			public void cancel(String threadId) {
			}
		});

		JsonNode first = json.readTree(board.create(21).body());
		JsonNode second = json.readTree(board.create(21).body());
		assertThat(first.path("id").asString()).isNotEqualTo(second.path("id").asString());

		WorkerSessions.Result sent = board.send(21, first.path("id").asString(), "{\"text\":\"看一下目录\"}");
		assertThat(sent.status()).isEqualTo(200);
		WorkerSessions.Result other = board.send(21, second.path("id").asString(), "{\"text\":\"另一路\",\"mode\":\"ask\"}");
		assertThat(other.status()).isEqualTo(200);
		assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();

		JsonNode listed = json.readTree(board.list(21).body());
		assertThat(listed.path("model").asString()).isEqualTo("glm-5.3");
		assertThat(listed.path("workspace").asString()).isEqualTo("issue-21");
		assertThat(listed.path("chats")).hasSize(2);

		JsonNode detail = json.readTree(board.get(21, first.path("id").asString()).body());
		assertThat(detail.path("title").asString()).isEqualTo("看一下目录");
		assertThat(detail.path("messages")).hasSize(2);
		assertThat(detail.path("messages").get(1).path("parts").get(0).path("text").asString()).isEqualTo("收到");

		assertThat(board.send(21, first.path("id").asString(), "{\"text\":\" \"}").status()).isEqualTo(400);
		assertThat(board.list(22).status()).isEqualTo(404);
		assertThat(board.delete(21, second.path("id").asString()).status()).isEqualTo(200);
		assertThat(json.readTree(board.list(21).body()).path("chats")).hasSize(1);
	}

	@Test
	void anUploadInsideTheWorkspaceIsGivenToTheAgent() throws Exception {
		Path space = root.resolve("issue-9");
		Files.createDirectories(space.resolve("scratch/uploads"));
		Files.writeString(space.resolve("scratch/uploads/note.txt"), "hello");
		Files.writeString(space.resolve(".git"), "gitdir: elsewhere\n");
		java.util.List<java.net.URI> seen = new java.util.ArrayList<>();
		DeskBoard board = new DeskBoard(root, "glm-5.3", new DeskBoard.Runner() {
			@Override
			public void start(String threadId, String message, Path workspace, RunSink sink) {
			}

			@Override
			public void start(String threadId, String message, Path workspace, RunSink sink, java.util.List<java.net.URI> files) {
				seen.addAll(files);
				assertThat(message).contains("scratch/uploads/note.txt");
				sink.onClosed("done", null);
			}

			@Override
			public void cancel(String threadId) {
			}
		});

		String id = json.readTree(board.create(9).body()).path("id").asString();
		WorkerSessions.Result sent = board.send(9, id,
				"{\"text\":\"看一下附件\",\"files\":[{\"path\":\"scratch/uploads/note.txt\"},{\"path\":\"../note.txt\"}]}");

		assertThat(sent.status()).isEqualTo(200);
		assertThat(seen).containsExactly(space.resolve("scratch/uploads/note.txt").toAbsolutePath().normalize().toUri());
	}

	@Test
	void aBusyChatRejectsTheNextTurnUntilStopped() throws Exception {
		Path space = root.resolve("issue-8");
		Files.createDirectories(space.resolve(".git"));
		CountDownLatch release = new CountDownLatch(1);
		DeskBoard board = new DeskBoard(root, "glm-5.3", new DeskBoard.Runner() {
			@Override
			public void start(String threadId, String message, Path workspace, RunSink sink) {
				try {
					release.await(3, TimeUnit.SECONDS);
				}
				catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
				}
			}

			@Override
			public void cancel(String threadId) {
				release.countDown();
			}
		});
		String id = json.readTree(board.create(8).body()).path("id").asString();
		assertThat(board.send(8, id, "{\"text\":\"先跑着\"}").status()).isEqualTo(200);
		assertThat(board.send(8, id, "{\"text\":\"再来一句\"}").status()).isEqualTo(409);
		assertThat(board.stop(8, id).status()).isEqualTo(200);
		assertThat(board.stop(8, id).status()).isEqualTo(409);
		release.countDown();
	}
}
