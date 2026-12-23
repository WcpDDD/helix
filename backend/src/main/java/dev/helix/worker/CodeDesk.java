package dev.helix.worker;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** 按需打开某一张 issue 的只读在线编辑器。编辑器只能拿到这张工作区。 */
public final class CodeDesk {

	static final String MISSING = "这张 issue 还没有工作区。";

	static final String ABSENT = "在线编辑器没有装上。";

	private final Path root;

	private final Launch launch;

	private static final long IDLE = TimeUnit.MINUTES.toMillis(10);

	private final Map<Integer, Session> sessions = new ConcurrentHashMap<>();

	private final Thread idle;

	public CodeDesk(Path root) {
		this(root, CodeDesk::process);
	}

	CodeDesk(Path root, Launch launch) {
		this.root = root.toAbsolutePath().normalize();
		this.launch = launch;
		this.idle = Thread.startVirtualThread(this::reap);
	}

	public WorkerSessions.Result open(int issue, String base) {
		if (issue <= 0) {
			return new WorkerSessions.Result(400, detail("issue 编号不对。"));
		}
		String path = base == null ? "" : base.strip();
		if (!path.equals("/code/" + issue)) {
			return new WorkerSessions.Result(400, detail("编辑器地址不对。"));
		}
		Path space = workspace(issue);
		if (space == null || !Files.exists(space.resolve(".git"))) {
			return new WorkerSessions.Result(404, detail(MISSING));
		}
		Session current = sessions.get(issue);
		if (current != null && current.running.alive()) {
			current.touch();
			return ready(current);
		}
		try {
			Path data = root.resolve("code-data").resolve("issue-" + issue).normalize();
			if (!data.startsWith(root)) {
				return new WorkerSessions.Result(400, detail("编辑器地址不对。"));
			}
			Files.createDirectories(data.resolve("User"));
			Files.createDirectories(data.resolve("extensions"));
			install(data.resolve("extensions"));
			Files.writeString(data.resolve("User").resolve("settings.json"), settings());
			int port = freePort();
			List<String> command = command(binary(), port, data, path, space);
			Running running = launch.start(command);
			if (!waitFor(running, port)) {
				running.stop();
				return new WorkerSessions.Result(503, detail(ABSENT));
			}
			Session session = new Session(port, UUID.randomUUID().toString(), running);
			sessions.put(issue, session);
			return ready(session);
		}
		catch (IOException exception) {
			return new WorkerSessions.Result(503, detail(ABSENT));
		}
	}

	public Session session(int issue) {
		Session session = sessions.get(issue);
		if (session == null || !session.running.alive()) {
			return null;
		}
		session.touch();
		return session;
	}

	public void release(int issue) {
		Session session = sessions.remove(issue);
		if (session != null) {
			session.running.stop();
		}
		Path data = root.resolve("code-data").resolve("issue-" + issue).normalize();
		if (data.startsWith(root) && !data.equals(root)) {
			IssueWorkspace.deleteTree(data);
		}
	}

	public void close() {
		idle.interrupt();
		for (Session session : sessions.values()) {
			session.running.stop();
		}
		sessions.clear();
	}

	private void reap() {
		while (!Thread.currentThread().isInterrupted()) {
			try {
				Thread.sleep(30_000);
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				return;
			}
			long now = System.currentTimeMillis();
			for (Map.Entry<Integer, Session> entry : sessions.entrySet()) {
				Session session = entry.getValue();
				if (now - session.seen < IDLE && session.running.alive()) {
					continue;
				}
				if (sessions.remove(entry.getKey(), session)) {
					session.running.stop();
				}
			}
		}
	}

	static Path workspace(Path root, int issue) {
		if (issue <= 0) {
			return null;
		}
		Path base = root.toAbsolutePath().normalize();
		Path space = base.resolve("issue-" + issue).normalize();
		if (!space.startsWith(base) || space.equals(base)) {
			return null;
		}
		return space;
	}

	static String settings() {
		return """
				{
				  "security.workspace.trust.enabled": false,
				  "git.enabled": true,
				  "git.path": "/usr/bin/git",
				  "git.decorations.enabled": true,
				  "scm.diffDecorations": "all",
				  "files.readOnlyInclude": { "**/*": true },
				  "files.watcherExclude": {
				    "**/node_modules/**": true,
				    "**/target/**": true,
				    "**/.git/**": true
				  },
				  "search.exclude": {
				    "**/node_modules": true,
				    "**/target": true
				  },
				  "terminal.integrated.enablePersistentSessions": false,
				  "chat.disableAIFeatures": true,
				  "workbench.secondarySideBar.defaultVisibility": "visible"
				}
				""";
	}

	static List<String> command(String binary, int port, Path data, String base, Path workspace) {
		List<String> command = new ArrayList<>();
		command.add(binary);
		command.add("--auth");
		command.add("none");
		command.add("--disable-telemetry");
		command.add("--disable-update-check");
		command.add("--disable-workspace-trust");
		command.add("--bind-addr");
		command.add("127.0.0.1:" + port);
		command.add("--user-data-dir");
		command.add(data.toString());
		command.add("--extensions-dir");
		command.add(data.resolve("extensions").toString());
		command.add("--abs-proxy-base-path");
		command.add(base);
		command.add(workspace.toString());
		return List.copyOf(command);
	}

	private Path workspace(int issue) {
		return workspace(root, issue);
	}

	private static WorkerSessions.Result ready(Session session) {
		return new WorkerSessions.Result(200,
				"{\"token\":\"" + session.token + "\",\"port\":" + session.port + "}");
	}

	private static String binary() {
		String configured = System.getenv("HELIX_CODE_SERVER");
		if (configured != null && !configured.isBlank()) {
			return configured.strip();
		}
		return "code-server";
	}

	private static boolean waitFor(Running running, int port) {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
		while (System.nanoTime() < deadline) {
			if (!running.alive()) {
				return false;
			}
			try (Socket socket = new Socket()) {
				socket.connect(new InetSocketAddress("127.0.0.1", port), 200);
				return true;
			}
			catch (IOException exception) {
				try {
					Thread.sleep(40);
				}
				catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					return false;
				}
			}
		}
		return false;
	}

	private static int freePort() throws IOException {
		try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
			return socket.getLocalPort();
		}
	}

	static void install(Path extensionsDir) throws IOException {
		Path dest = extensionsDir.resolve("helix.helix-chat-0.2.0");
		Files.createDirectories(dest.resolve("media"));
		for (String name : List.of("package.json", "extension.js", "media/chat.js", "media/chat.css", "media/chat.svg",
				"media/markdown.js")) {
			try (InputStream in = CodeDesk.class.getResourceAsStream("/helix-chat/" + name)) {
				if (in == null) {
					throw new IOException("会话扩展没有装上。");
				}
				Files.copy(in, dest.resolve(name), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
			}
		}
		Path profile = extensionsDir.resolve("extensions.json");
		String path = dest.toAbsolutePath().toString().replace('\\', '/');
		Files.writeString(profile, "[{\"identifier\":{\"id\":\"helix.helix-chat\"},\"version\":\"0.2.0\","
				+ "\"location\":{\"scheme\":\"file\",\"path\":\"" + path + "\"},"
				+ "\"relativeLocation\":\"helix.helix-chat-0.2.0\"}]");
		Files.deleteIfExists(extensionsDir.resolve(".obsolete"));
		Path cache = extensionsDir.getParent().resolve("CachedProfilesData");
		if (Files.isDirectory(cache)) {
			try (var files = Files.walk(cache)) {
				for (Path file : files.filter(item -> item.getFileName().toString().startsWith("extensions.user")).toList()) {
					Files.deleteIfExists(file);
				}
			}
		}
	}

	private static Running process(List<String> command) throws IOException {
		ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
		String port = System.getenv("HELIX_WORKER_PORT");
		builder.environment().put("HELIX_SESSION_URL", "http://127.0.0.1:" + (port == null || port.isBlank() ? "8091" : port.strip()));
		Process process = builder.start();
		return new Running() {
			@Override
			public boolean alive() {
				return process.isAlive();
			}

			@Override
			public void stop() {
				process.destroy();
			}
		};
	}

	private static String detail(String message) {
		return "{\"detail\":\"" + message.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
	}

	interface Launch {
		Running start(List<String> command) throws IOException;
	}

	interface Running {
		boolean alive();

		void stop();
	}

	static final class Session {
		final int port;
		final String token;
		final Running running;
		volatile long seen = System.currentTimeMillis();

		Session(int port, String token, Running running) {
			this.port = port;
			this.token = token;
			this.running = running;
		}

		void touch() {
			seen = System.currentTimeMillis();
		}
	}

}
