package dev.helix.board;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.sun.net.httpserver.HttpServer;

import dev.helix.work.ProjectWorkspaces;
import dev.helix.worker.AgentSessionEntity;
import dev.helix.worker.AgentSessionRepository;
import dev.helix.worker.WorkerConversationClient;
import dev.helix.worker.WorkerGateway;
import dev.helix.worker.WorkerRegistry;
import dev.helix.worker.WorkerSessions;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SpecFlowTest {

	@TempDir
	Path temp;

	@Test
	void agentWriteShowsThroughTheWorkerAndLandsInTheWorkspaceOnRelease() throws Exception {
		Path bare = temp.resolve("origin.git");
		Path workspace = temp.resolve("local/demo/workspace");
		Files.createDirectories(bare);
		Files.createDirectories(workspace);
		git(bare, "init", "--bare", "-b", "main");
		git(workspace, "init", "-b", "main");
		Files.writeString(workspace.resolve("README.md"), "workspace");
		git(workspace, "add", "README.md");
		git(workspace, "-c", "user.name=Helix", "-c", "user.email=helix@localhost", "commit", "-m", "初始");
		git(workspace, "remote", "add", "origin", bare.toString());
		git(workspace, "push", "-u", "origin", "main");
		Files.writeString(workspace.resolve("notes.txt"), "不要提交");

		Path workerRoot = temp.resolve("worker");
		Path space = workerRoot.resolve("issue-21");
		Files.createDirectories(space);
		git(space, "init", "-b", "helix/issue-21");
		git(space, "-c", "user.name=Helix", "-c", "user.email=helix@localhost", "commit", "--allow-empty", "-m", "空");
		WorkerSessions sessions = new WorkerSessions(workerRoot, Map.of(), (thread, message, ws, gitlab, sink, profile) -> {
		});
		HttpServer server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> WorkerGateway.handle(exchange, sessions));
		server.start();
		try {
			int port = server.getAddress().getPort();
			HttpResponse<String> written = HttpClient.newHttpClient()
					.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/sessions/21/spec"))
							.header("Content-Type", "application/json")
							.PUT(HttpRequest.BodyPublishers.ofString("""
									{"files":[{"path":"proposal.md","markdown":"# 任务规格"}]}
									"""))
							.build(), HttpResponse.BodyHandlers.ofString());
			assertThat(written.statusCode()).isEqualTo(200);

			AgentSessionRepository sessionRepository = mock(AgentSessionRepository.class);
			WorkerRegistry registry = mock(WorkerRegistry.class);
			when(sessionRepository.findByProjectIdAndIssueNumberOrderByAgentIdAsc(7L, 21))
					.thenReturn(List.of(new AgentSessionEntity(7L, 21, "developer", "worker-flow")));
			when(registry.live("worker-flow")).thenReturn(Optional.of(
					new WorkerRegistry.CallableWorker("worker-flow", "flow", URI.create("http://127.0.0.1:" + port))));
			ProjectEntity project = new ProjectEntity("演示", "local", "demo", "workspace");
			var id = ProjectEntity.class.getDeclaredField("id");
			id.setAccessible(true);
			id.set(project, 7L);
			new SpecArchive(new WorkspaceSpecService(sessionRepository, registry, new WorkerConversationClient()),
					new ProjectWorkspaces(temp, null, null)).publish(project, 21, "tester");

			assertThat(Files.readString(workspace.resolve("openspec/changes/issue-21/proposal.md"))).isEqualTo("# 任务规格");
			assertThat(gitText(workspace, "show", "HEAD:openspec/changes/issue-21/proposal.md").strip()).isEqualTo("# 任务规格");
			assertThat(gitText(workspace, "log", "-1", "--format=%s")).contains("提交任务 #21 的规格");
			assertThat(gitText(bare, "show", "main:openspec/changes/issue-21/proposal.md").strip()).isEqualTo("# 任务规格");
			assertThat(gitText(workspace, "status", "--porcelain")).contains("notes.txt");
			assertThat(gitText(workspace, "ls-tree", "-r", "--name-only", "HEAD")).doesNotContain("notes.txt");
		}
		finally {
			server.stop(0);
		}
	}

	private static String gitText(Path directory, String... args) throws Exception {
		Process process = new ProcessBuilder(command(args)).directory(directory.toFile()).redirectErrorStream(true).start();
		String output = new String(process.getInputStream().readAllBytes());
		if (process.waitFor() != 0) {
			throw new IllegalStateException(output);
		}
		return output;
	}

	private static void git(Path directory, String... args) throws Exception {
		gitText(directory, args);
	}

	private static java.util.List<String> command(String... args) {
		java.util.List<String> command = new java.util.ArrayList<>();
		command.add("git");
		command.addAll(java.util.List.of(args));
		return command;
	}

}
