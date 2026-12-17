package dev.helix.worker;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class WorkerSpecTest {

	@TempDir
	Path temp;

	@Test
	void readsTheIssueDirectoryOnTheWorktreeBranch() throws Exception {
		Path space = temp.resolve("issue-21");
		Files.createDirectories(space.resolve("openspec/changes/issue-21/specs/fill"));
		Files.createDirectories(space.resolve("openspec/changes/docs-smart-fill"));
		Files.writeString(space.resolve("openspec/changes/issue-21/proposal.md"), "# 提案");
		Files.writeString(space.resolve("openspec/changes/issue-21/specs/fill/spec.md"), "# 规格");
		Files.writeString(space.resolve("openspec/changes/docs-smart-fill/proposal.md"), "# 别的任务");
		git(space, "init", "-b", "helix/issue-21");
		git(space, "add", "-A");
		git(space, "-c", "user.name=Helix", "-c", "user.email=helix@localhost", "commit", "-m", "规格");

		WorkerSessions.Result result = new WorkerSpec(temp).read(21);

		assertThat(result.status()).isEqualTo(200);
		assertThat(result.body()).contains("\"branch\":\"helix/issue-21\"");
		assertThat(result.body()).contains("openspec/changes/issue-21/proposal.md");
		assertThat(result.body()).contains("openspec/changes/issue-21/specs/fill/spec.md");
		assertThat(result.body()).contains("# 提案");
		assertThat(result.body()).doesNotContain("别的任务");
		assertThat(result.body()).doesNotContain("docs-smart-fill");
	}

	@Test
	void missingSpecDirectoryIsEmpty() throws Exception {
		Path space = temp.resolve("issue-21");
		Files.createDirectories(space);
		git(space, "init", "-b", "helix/issue-21");
		git(space, "-c", "user.name=Helix", "-c", "user.email=helix@localhost", "commit", "--allow-empty", "-m", "空");

		WorkerSessions.Result result = new WorkerSpec(temp).read(21);

		assertThat(result.status()).isEqualTo(200);
		assertThat(result.body()).contains("\"branch\":\"helix/issue-21\"");
		assertThat(result.body()).contains("\"files\":[]");
	}

	@Test
	void gatewayServesTheIssueSpec() throws Exception {
		Path space = temp.resolve("issue-21");
		Files.createDirectories(space.resolve("openspec/changes/issue-21"));
		Files.writeString(space.resolve("openspec/changes/issue-21/design.md"), "# 设计");
		git(space, "init", "-b", "helix/issue-21");
		git(space, "add", "-A");
		git(space, "-c", "user.name=Helix", "-c", "user.email=helix@localhost", "commit", "-m", "设计");
		WorkerSessions sessions = new WorkerSessions(temp, Map.of(), (thread, message, workspace, gitlab, sink, profile) -> {
		});
		HttpServer server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> WorkerGateway.handle(exchange, sessions));
		server.start();
		try {
			HttpResponse<String> response = HttpClient.newHttpClient()
					.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/sessions/21/spec"))
							.GET()
							.build(), HttpResponse.BodyHandlers.ofString());
			assertThat(response.statusCode()).isEqualTo(200);
			assertThat(response.body()).contains("openspec/changes/issue-21/design.md");
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	void agentPutWritesTheSpecAndCommitsIt() throws Exception {
		Path space = temp.resolve("issue-21");
		Files.createDirectories(space);
		git(space, "init", "-b", "helix/issue-21");
		git(space, "-c", "user.name=Helix", "-c", "user.email=helix@localhost", "commit", "--allow-empty", "-m", "空");
		WorkerSessions sessions = new WorkerSessions(temp, Map.of(), (thread, message, workspace, gitlab, sink, profile) -> {
		});
		HttpServer server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> WorkerGateway.handle(exchange, sessions));
		server.start();
		try {
			String payload = """
					{"files":[{"path":"proposal.md","markdown":"# 由接口写入"},{"path":"../secret.md","markdown":"不行"}]}
					""";
			HttpResponse<String> rejected = HttpClient.newHttpClient()
					.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/sessions/21/spec"))
							.header("Content-Type", "application/json")
							.PUT(HttpRequest.BodyPublishers.ofString(payload))
							.build(), HttpResponse.BodyHandlers.ofString());
			assertThat(rejected.statusCode()).isEqualTo(400);

			HttpResponse<String> written = HttpClient.newHttpClient()
					.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/sessions/21/spec"))
							.header("Content-Type", "application/json")
							.PUT(HttpRequest.BodyPublishers.ofString("""
									{"files":[{"path":"proposal.md","markdown":"# 由接口写入"},{"path":"specs/fill/spec.md","markdown":"# 规格"}]}
									"""))
							.build(), HttpResponse.BodyHandlers.ofString());
			assertThat(written.statusCode()).isEqualTo(200);
			assertThat(written.body()).contains("openspec/changes/issue-21/proposal.md").contains("# 由接口写入");
			assertThat(Files.readString(space.resolve("openspec/changes/issue-21/proposal.md"))).isEqualTo("# 由接口写入");
			assertThat(gitText(space, "log", "-1", "--format=%s")).contains("写入任务 #21 的规格");
		}
		finally {
			server.stop(0);
		}
	}

	private static String gitText(Path directory, String... args) throws Exception {
		java.util.List<String> command = new java.util.ArrayList<>();
		command.add("git");
		command.addAll(java.util.List.of(args));
		Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
		String output = new String(process.getInputStream().readAllBytes());
		if (process.waitFor() != 0) {
			throw new IllegalStateException(output);
		}
		return output;
	}

	private static void git(Path directory, String... args) throws Exception {
		gitText(directory, args);
	}

}
