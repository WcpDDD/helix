package dev.helix.worker;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class IssueWorkspaceReleaseTest {

	@TempDir
	Path temp;

	@Test
	void listsAndReleasesAnIssueWorktree() throws Exception {
		Path repo = repo();
		Path root = temp.resolve("workers");
		Map<String, String> env = Map.of("HELIX_REPO", repo.toString());
		Path space = IssueWorkspace.open(root, 21, env);
		Files.writeString(space.resolve("note.txt"), "keep");
		IssueWorkspace.open(root, 22, env);

		assertThat(IssueWorkspace.list(root)).containsExactly(21, 22);
		assertThat(IssueWorkspace.release(root, 21, env)).isTrue();

		assertThat(Files.exists(space)).isFalse();
		assertThat(IssueWorkspace.list(root)).containsExactly(22);
		assertThat(IssueWorkspace.release(root, 21, env)).isFalse();
		assertThat(git(repo, "branch", "--list", "helix/issue-21")).isBlank();
	}

	@Test
	void holdListsAndReleasesWorkspaceFiles() throws Exception {
		Path repo = repo();
		Path root = temp.resolve("workers");
		Map<String, String> env = Map.of("HELIX_REPO", repo.toString());
		IssueWorkspace.open(root, 8, env);
		Files.createDirectories(root.resolve("code-data").resolve("issue-8"));
		Files.writeString(root.resolve("code-data").resolve("issue-8").resolve("state"), "open");
		Files.createDirectories(root.resolve("conversations"));
		Files.writeString(root.resolve("conversations").resolve("issue-8.json"), "{}");
		WorkerSessions sessions = new WorkerSessions(root, env, (thread, message, workspace, gitlab, sink, profile) -> {
		});
		CodeDesk desk = new CodeDesk(root);
		try {
			IssueHold hold = new IssueHold(root, env, sessions, desk, null);

			assertThat(hold.list().body()).contains("\"issue\":8");
			assertThat(hold.release(8).status()).isEqualTo(200);

			assertThat(IssueWorkspace.list(root)).isEmpty();
			assertThat(Files.exists(root.resolve("code-data").resolve("issue-8"))).isFalse();
			assertThat(Files.exists(root.resolve("conversations").resolve("issue-8.json"))).isFalse();
		}
		finally {
			desk.close();
		}
	}

	private Path repo() throws Exception {
		Path repo = temp.resolve("repo");
		Files.createDirectories(repo);
		git(repo, "init");
		git(repo, "config", "user.email", "worker@helix.test");
		git(repo, "config", "user.name", "worker");
		Files.writeString(repo.resolve("README.md"), "hello");
		git(repo, "add", "README.md");
		git(repo, "commit", "-m", "init");
		return repo;
	}

	private static String git(Path directory, String... args) throws Exception {
		String[] command = new String[args.length + 1];
		command[0] = "git";
		System.arraycopy(args, 0, command, 1, args.length);
		Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
		String output = new String(process.getInputStream().readAllBytes());
		assertThat(process.waitFor()).isEqualTo(0);
		return output.strip();
	}

}
