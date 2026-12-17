package dev.helix.worker;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;

import com.sun.net.httpserver.HttpServer;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import dev.helix.board.CodeDeskService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class CodeDeskTest {

	@TempDir
	Path root;

	@Test
	void aMissingWorkspaceIsRefused() {
		CodeDesk desk = new CodeDesk(root, command -> {
			throw new AssertionError("没有工作区不该启动编辑器");
		});

		WorkerSessions.Result result = desk.open(21, "/code/21");

		assertThat(result.status()).isEqualTo(404);
		assertThat(result.body()).contains(CodeDesk.MISSING);
	}

	@Test
	void aWorktreeStillOpens() throws Exception {
		Path space = root.resolve("issue-57");
		Files.createDirectories(space);
		Files.writeString(space.resolve(".git"), "gitdir: /var/helix/repo/.git/worktrees/issue-57\n");
		CodeDesk desk = new CodeDesk(root, CodeDeskTest::editor);
		try {
			WorkerSessions.Result opened = desk.open(57, "/code/57");
			assertThat(opened.status()).isEqualTo(200);
			assertThat(opened.body()).contains("\"token\":");
			assertThat(Files.readString(root.resolve("code-data/issue-57/extensions/helix.helix-chat-0.2.0/package.json")))
					.contains("helix.chat");
			assertThat(Files.readString(root.resolve("code-data/issue-57/extensions/helix.helix-chat-0.2.0/media/chat.js")))
					.contains("新对话").contains("renderMarkdown");
			assertThat(Files.readString(root.resolve("code-data/issue-57/extensions/helix.helix-chat-0.2.0/media/markdown.js")))
					.contains("renderMarkdown");
			assertThat(Files.readString(root.resolve("code-data/issue-57/extensions/extensions.json")))
					.contains("helix.helix-chat");
			assertThat(Files.exists(root.resolve("code-data/issue-57/extensions/.obsolete"))).isFalse();
		}
		finally {
			desk.close();
		}
	}

	@Test
	void theEditorIsReadOnlyAndStaysInsideTheIssue() throws Exception {
		Path space = root.resolve("issue-21");
		Files.createDirectories(space.resolve(".git"));
		Path data = root.resolve("code-data").resolve("issue-21");
		List<String> command = CodeDesk.command("code-server", 9, data, "/code/21", space);

		assertThat(command.get(command.size() - 1)).isEqualTo(space.toString());
		assertThat(command).contains("--abs-proxy-base-path", "/code/21", "--bind-addr", "127.0.0.1:9", "--disable-workspace-trust");
		assertThat(command).doesNotContain("--disable-extension");
		assertThat(CodeDesk.settings()).contains("\"git.enabled\": true").contains("\"git.path\": \"/usr/bin/git\"");
		assertThat(command).doesNotContain(root.toString());
		assertThat(CodeDesk.settings()).contains("\"files.readOnlyInclude\"").contains("\"chat.disableAIFeatures\": true");
		assertThat(CodeDesk.workspace(root, 21)).isEqualTo(space);
		assertThat(CodeDesk.workspace(root, 0)).isNull();
	}

	@Test
	void aVisitorWithoutTheCookieCannotReadTheWorkspace() throws Exception {
		Path space = root.resolve("issue-21");
		Files.createDirectories(space.resolve(".git"));
		Files.writeString(space.resolve("Readme.md"), "只有这张 issue");
		CodeDesk desk = new CodeDesk(root, CodeDeskTest::editor);
		try (CodeProxy proxy = new CodeProxy(desk, InetAddress.getLoopbackAddress(), 0)) {
			WorkerSessions.Result opened = desk.open(21, "/code/21");
			assertThat(opened.status()).isEqualTo(200);
			String token = token(opened.body());
			assertThat(Files.readString(root.resolve("code-data/issue-21/User/settings.json"))).contains("files.readOnlyInclude");

			HttpClient http = HttpClient.newHttpClient();
			HttpResponse<String> denied = http.send(HttpRequest.newBuilder(url(proxy, "/code/21/")).GET().build(),
					HttpResponse.BodyHandlers.ofString());
			HttpResponse<String> allowed = http.send(HttpRequest.newBuilder(url(proxy, "/code/21/Readme.md"))
					.header("Cookie", "helix-code=" + token).GET().build(), HttpResponse.BodyHandlers.ofString());

			assertThat(denied.statusCode()).isEqualTo(401);
			assertThat(allowed.statusCode()).isEqualTo(200);
			assertThat(allowed.body()).contains("issue-21").contains("/Readme.md");
			assertThat(allowed.body()).doesNotContain("/code/21");
			assertThat(CodeProxy.strip("/code/21/", 21)).isEqualTo("/");
			assertThat(CodeProxy.strip("/code/21/Readme.md?plain=1", 21)).isEqualTo("/Readme.md?plain=1");
			assertThat(allowed.body()).doesNotContain("issue-22");
		}
		finally {
			desk.close();
		}
	}

	@Test
	void theDeskForwardsASocketAfterTheCookie() throws Exception {
		Path space = root.resolve("issue-7");
		Files.createDirectories(space.resolve(".git"));
		CodeDesk desk = new CodeDesk(root, CodeDeskTest::editor);
		try (CodeProxy proxy = new CodeProxy(desk, InetAddress.getLoopbackAddress(), 0)) {
			String token = token(desk.open(7, "/code/7").body());
			try (Socket socket = new Socket()) {
				socket.connect(new InetSocketAddress("127.0.0.1", proxy.port()), 2000);
				socket.setSoTimeout(2000);
				OutputStream out = socket.getOutputStream();
				out.write(("GET /code/7/socket HTTP/1.1\r\nHost: local\r\nCookie: helix-code=" + token
						+ "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
				out.write("ping".getBytes(StandardCharsets.US_ASCII));
				out.flush();
				String heard = new String(socket.getInputStream().readNBytes(160), StandardCharsets.US_ASCII);
				assertThat(heard).contains("101").contains("ping");
			}
		}
		finally {
			desk.close();
		}
	}

	@Test
	void theWorkerOpensOnlyThatIssue() throws Exception {
		Path space = root.resolve("issue-21");
		Files.createDirectories(space.resolve(".git"));
		CodeDesk desk = new CodeDesk(root, CodeDeskTest::editor);
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> WorkerGateway.handle(exchange, null, desk));
		server.start();
		try {
			HttpClient http = HttpClient.newHttpClient();
			URI endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/sessions/21/code");
			HttpResponse<String> opened = http.send(HttpRequest.newBuilder(endpoint)
					.POST(HttpRequest.BodyPublishers.ofString("{\"base\":\"/code/21\"}")).build(),
					HttpResponse.BodyHandlers.ofString());
			HttpResponse<String> refused = http.send(HttpRequest.newBuilder(endpoint)
					.POST(HttpRequest.BodyPublishers.ofString("{\"base\":\"/code/22\"}")).build(),
					HttpResponse.BodyHandlers.ofString());
			assertThat(opened.statusCode()).isEqualTo(200);
			assertThat(opened.body()).contains("\"token\":");
			assertThat(refused.statusCode()).isEqualTo(400);
		}
		finally {
			server.stop(0);
			desk.close();
		}
	}

	@Test
	void theCookieIsLimitedToThatIssue() {
		assertThat(CodeDeskService.cookie(21, "abc")).isEqualTo("helix-code=abc; Path=/code/21; HttpOnly; SameSite=Lax");
	}

	private static CodeDesk.Running editor(List<String> command) throws java.io.IOException {
		int port = Integer.parseInt(command.get(command.indexOf("--bind-addr") + 1).substring("127.0.0.1:".length()));
		String folder = command.get(command.size() - 1);
		ServerSocket server = new ServerSocket(port, 20, InetAddress.getLoopbackAddress());
		Thread.startVirtualThread(() -> accept(server, folder));
		return new CodeDesk.Running() {
			@Override
			public boolean alive() {
				return !server.isClosed();
			}

			@Override
			public void stop() {
				try {
					server.close();
				}
				catch (Exception exception) {
					// 测试结束时关掉即可。
				}
			}
		};
	}

	private static void accept(ServerSocket server, String folder) {
		while (!server.isClosed()) {
			try (Socket socket = server.accept()) {
				InputStream in = socket.getInputStream();
				byte[] head = readHead(in);
				String text = new String(head, StandardCharsets.ISO_8859_1);
				OutputStream out = socket.getOutputStream();
				if (text.toLowerCase().contains("upgrade: websocket")) {
					out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n"
							.getBytes(StandardCharsets.US_ASCII));
					out.write(in.readNBytes(4));
					out.flush();
					continue;
				}
				String path = text.startsWith("GET ") ? text.substring(4, text.indexOf(' ', 4)) : "";
				byte[] body = ("folder " + folder + " " + path).getBytes(StandardCharsets.UTF_8);
				out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n")
						.getBytes(StandardCharsets.US_ASCII));
				out.write(body);
				out.flush();
			}
			catch (Exception exception) {
				if (server.isClosed()) {
					return;
				}
			}
		}
	}

	private static byte[] readHead(InputStream in) throws Exception {
		byte[] buffer = new byte[8192];
		int size = 0;
		while (size < buffer.length) {
			int read = in.read(buffer, size, 1);
			if (read < 0) {
				break;
			}
			size += read;
			if (size >= 4 && buffer[size - 4] == '\r' && buffer[size - 3] == '\n' && buffer[size - 2] == '\r'
					&& buffer[size - 1] == '\n') {
				break;
			}
		}
		byte[] head = new byte[size];
		System.arraycopy(buffer, 0, head, 0, size);
		return head;
	}

	private static URI url(CodeProxy proxy, String path) {
		return URI.create("http://127.0.0.1:" + proxy.port() + path);
	}

	private static String token(String body) {
		int quote = body.indexOf("\"token\":\"");
		int end = body.indexOf('"', quote + 9);
		return body.substring(quote + 9, end);
	}

}
