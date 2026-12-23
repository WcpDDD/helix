package dev.helix.worker;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpServer;

import dev.helix.agentkit.AgentKitProperties;
import dev.helix.agentkit.AgentKitRuntime;

public final class WorkerProcess {

	private static final Duration BEAT = Duration.ofSeconds(5);

	public static void main(String[] args) throws Exception {
		String server = setting("HELIX_SERVER", "http://127.0.0.1:8080");
		String id = setting("HELIX_WORKER_ID", "worker-local");
		String name = setting("HELIX_WORKER_NAME", "本机");
		int port = Integer.parseInt(setting("HELIX_WORKER_PORT", "8091"));
		Path root = Path.of(setting("HELIX_WORKER_ROOT", System.getProperty("user.home") + "/helix-workers"));
		String repo = setting("HELIX_REPO", "");
		if (!repo.isEmpty()) {
			WorkerInit.ensure(root, Path.of(repo));
		}
		loadToolchain();
		AgentKitRuntime runtime = new AgentKitRuntime(new AgentKitProperties(
				null, setting("AGENTKIT_MODEL", ""), setting("AGENTKIT_BASE_URL", ""), setting("AGENTKIT_API_KEY", ""), null,
				setting("AGENTKIT_VL_MODEL", ""), setting("AGENTKIT_FAST_MODEL", "")),
				root.resolve("agent-sessions"));
		WorkerSessions sessions = new WorkerSessions(root, System.getenv(), new WorkerSessions.SessionStarter() {
			@Override
			public void start(String thread, String message, Path workspace, java.util.Map<String, String> gitlab,
					dev.helix.agentkit.AgentKitRuntime.RunSink sink, AgentProfile profile) {
				start(thread, message, workspace, gitlab, sink, profile, List.of());
			}

			@Override
			public void start(String thread, String message, Path workspace, java.util.Map<String, String> gitlab,
					dev.helix.agentkit.AgentKitRuntime.RunSink sink, AgentProfile profile, List<URI> files) {
				runtime.begin(thread, instructions(profile.body(), issueOf(workspace), server, id), id, message, workspace,
						gitlab, sink, "", profile.skills(), files == null ? List.of() : files);
			}

			@Override
			public void cancel(String thread) {
				runtime.cancel(thread);
			}
		});
		HttpServer http = HttpServer.create(new InetSocketAddress(setting("HELIX_WORKER_BIND", "127.0.0.1"), port), 0);
		http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		CodeDesk desk = new CodeDesk(root);
		String model = setting("AGENTKIT_MODEL", "");
		DeskBoard chats = new DeskBoard(root, model, new DeskBoard.Runner() {
			@Override
			public void start(String thread, String message, Path workspace, dev.helix.agentkit.AgentKitRuntime.RunSink sink) {
				start(thread, message, workspace, sink, List.of());
			}

			@Override
			public void start(String thread, String message, Path workspace, dev.helix.agentkit.AgentKitRuntime.RunSink sink,
					List<java.net.URI> files) {
				int issue = issueOf(workspace);
				String snapshot = DeskIssue.load(server, id, issue, workspace);
				System.out.println("编辑器会话 issue " + issue + " 上下文 " + (snapshot == null || snapshot.isBlank() ? "没有拉到" : snapshot.length() + " 字"));
				runtime.begin(thread, deskInstructions(issue, server, id, snapshot), id, message, workspace, Map.of(), sink,
						files == null ? List.of() : files);
			}

			@Override
			public void cancel(String thread) {
				runtime.cancel(thread);
			}
		});
		IssueHold hold = new IssueHold(root, System.getenv(), sessions, desk, chats);
		http.createContext("/", exchange -> WorkerGateway.handle(exchange, sessions, desk, chats, hold));
		http.start();
		startCodeProxy(desk);
		String address = advertised(setting("HELIX_WORKER_ADDRESS", ""), http.getAddress().getPort());
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			http.stop(0);
			desk.close();
		}));
		HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
		System.out.println("worker " + id + " 监听 " + address);
		boolean beat = !"0".equals(setting("HELIX_HEARTBEAT", "1"));
		while (true) {
			if (beat) {
				beat(client, server, id, name, address, sessions.running());
			}
			Thread.sleep(BEAT);
		}
	}

	static String deskInstructions(int issue, String server, String workerId, String snapshot) {
		String host = deskOrigin(server);
		String worker = workerId == null || workerId.isBlank() ? "worker-local" : workerId.strip();
		String facts = snapshot == null || snapshot.isBlank()
				? "这一轮没有拉到 issue 原文。先用下面的接口再拉一次，不要凭工作区文件或集群里看到的地址猜这张 issue。"
				: snapshot.strip();
		return """
				你在 issue #%d 独享的工作区里，用户正在编辑器里和你对话。
				工作目录就是这张 issue 的工作区，不要离开它。
				按用户这一句做事。需要看文件就看，需要改文件就改。
				不要改 issue 阶段，也不要调度其他角色。
				环境里有什么、在哪、怎么用，读工作区根的 ENVIRONMENT.md。
				调试环境地址只认下面这张 issue 的 debugEnv。空字符串表示还没有。评论、仓库、集群里看到的地址都不能代替它。
				回答用用户使用的语言。做完后用简短的话说明改了什么。

				# 这张 issue

				当前 issue 是 #%d。下面是这一轮开始时拉到的原文。comments 从早到晚，末尾是最新。
				要再拉一次、提交评论、写调试环境或规格，只用这些接口，范围只限这张 issue。

				GET %s/api/workers/%s/issues/%d

				返回 title、description、labels、comments、mrs 和 debugEnv。mrs 是描述里每个 MR 的实时状态。debugEnv 是调试环境的访问地址。

				POST %s/api/workers/%s/issues/%d/comments
				Content-Type: application/json

				{"body":"评论正文"}

				PUT %s/api/workers/%s/issues/%d/debug-env
				Content-Type: application/json

				{"url":"https://调试环境地址"}

				PUT %s/api/workers/%s/issues/%d/spec
				Content-Type: application/json

				{"files":[{"path":"proposal.md","markdown":"# 规格正文"}]}

				# 当前内容

				%s
				""".formatted(issue, issue, host, worker, issue, host, worker, issue, host, worker, issue, host, worker,
				issue, facts);
	}

	static String deskOrigin(String server) {
		String value = server == null || server.isBlank() ? "http://127.0.0.1:8080" : server.strip();
		while (value.endsWith("/")) {
			value = value.substring(0, value.length() - 1);
		}
		return value;
	}

	static String instructions(String agentBody, int issueNumber, String server, String workerId) {
		boolean lead = manager(agentBody);
		String play = lead ? WorkerGuide.markdown(issueNumber, server, workerId) : WorkerGuide.worker(issueNumber, server, workerId);
		String base = lead ? """
				你在这张 issue 独享的工作区里。
				下面就是这一轮的打法。按「目标」和「调度其他 Agent」行事。
				这次只是叫醒你。issue 自己去拉。不要列目录，也不要到工作区文件里找这套打法。
				这次启用的 skill 以 installed 清单为准，任务没点名的也可以用；派单只指路，不是启用面。
				已经安装的外部资产列在 installed 里，按那里写下的路径使用。环境里有什么、在哪、怎么用，读工作区根的 ENVIRONMENT.md。
				""" : """
				你在这张 issue 独享的工作区里。
				下面就是这一轮的打法。按「工作方式」行事。
				不要调度其他角色，也不要改 issue 阶段。
				不要到工作区文件里找这套打法。
				这次启用的 skill 以 installed 清单为准，任务没点名的也可以用；派单只指路，不是启用面。
				已经安装的外部资产列在 installed 里，按那里写下的路径使用。环境里有什么、在哪、怎么用，读工作区根的 ENVIRONMENT.md。
				""";
		String body = agentBody == null || agentBody.isBlank() ? "" : "\n# 这个 Agent 的定义\n\n按这份定义行事。\n\n" + agentBody.strip() + "\n";
		return base + "\n" + play + body;
	}

	static List<String> toolchainCommand(Path env) {
		String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
		List<String> command = new ArrayList<>();
		command.add("bash");
		command.add("-c");
		command.add("set -a; source \"$1\"; set +a; export HELIX_TOOLCHAIN_LOADED=1; shift; exec \"$@\"");
		command.add("bash");
		command.add(env.toString());
		command.add(javaBin);
		command.addAll(ManagementFactory.getRuntimeMXBean().getInputArguments());
		command.add("-cp");
		command.add(System.getProperty("java.class.path"));
		command.add(entryClass());
		return List.copyOf(command);
	}

	// PropertiesLauncher 把业务类放在 jar 里面。重启用原来的启动类，loader.main 才会再次找到 WorkerProcess。
	static String entryClass() {
		String launched = System.getProperty("sun.java.command", "");
		int space = launched.indexOf(' ');
		String first = space < 0 ? launched : launched.substring(0, space);
		if (first.endsWith("PropertiesLauncher") || first.endsWith("JarLauncher")) {
			return first;
		}
		return WorkerProcess.class.getName();
	}

	private static void loadToolchain() {
		if ("1".equals(System.getenv("HELIX_TOOLCHAIN_LOADED"))) {
			return;
		}
		Path env = Path.of(System.getProperty("user.home"), ".helix", "toolchain", "env.sh");
		if (!Files.isRegularFile(env)) {
			return;
		}
		ProcessBuilder builder = new ProcessBuilder(toolchainCommand(env));
		builder.inheritIO();
		try {
			int code = builder.start().waitFor();
			System.exit(code);
		}
		catch (IOException exception) {
			throw new IllegalStateException("工具环境没有加载。");
		}
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("工具环境没有加载。");
		}
	}

	private static int issueOf(Path workspace) {
		String name = workspace == null || workspace.getFileName() == null ? "" : workspace.getFileName().toString();
		if (!name.startsWith("issue-")) {
			return 0;
		}
		try {
			return Integer.parseInt(name.substring("issue-".length()));
		}
		catch (NumberFormatException exception) {
			return 0;
		}
	}

	private static boolean manager(String agentsMd) {
		if (agentsMd == null) {
			return false;
		}
		for (String line : agentsMd.strip().split("\n")) {
			String stripped = line.strip();
			if (stripped.isEmpty()) {
				continue;
			}
			return stripped.equals("# manager") || stripped.startsWith("# manager ");
		}
		return false;
	}

	static String advertised(String configured, int port) {
		if (configured == null || configured.isBlank()) {
			return "http://127.0.0.1:" + port;
		}
		String text = configured.strip();
		while (text.endsWith("/")) {
			text = text.substring(0, text.length() - 1);
		}
		return text;
	}

	static String heartbeatJson(String id, String name, String address, List<WorkerSessions.Run> runs) {
		StringBuilder body = new StringBuilder();
		body.append("{\"id\":\"").append(json(id)).append("\",\"name\":\"").append(json(name)).append("\",\"address\":\"")
				.append(json(address)).append("\",\"runs\":[");
		if (runs != null) {
			for (int index = 0; index < runs.size(); index++) {
				if (index > 0) {
					body.append(',');
				}
				WorkerSessions.Run run = runs.get(index);
				body.append("{\"issue\":").append(run.issue()).append(",\"agent\":\"").append(json(run.agentId())).append("\"}");
			}
		}
		body.append("]}");
		return body.toString();
	}

	private static void startCodeProxy(CodeDesk desk) {
		int port = Integer.parseInt(setting("HELIX_CODE_PORT", "8092"));
		String bind = setting("HELIX_CODE_BIND", "0.0.0.0");
		try {
			new CodeProxy(desk, java.net.InetAddress.getByName(bind), port);
			System.out.println("代码查看监听 " + port);
		}
		catch (Exception exception) {
			System.out.println("代码查看没有起来，" + exception.getMessage());
		}
	}

	private static void beat(HttpClient client, String server, String id, String name, String address,
			List<WorkerSessions.Run> runs) {
		String payload = heartbeatJson(id, name, address, runs);
		HttpRequest request = HttpRequest.newBuilder(URI.create(server + "/api/workers/heartbeat"))
				.timeout(Duration.ofSeconds(3))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(payload))
				.build();
		try {
			HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
			if (response.statusCode() >= 300) {
				System.out.println("心跳没有登记，状态 " + response.statusCode());
				return;
			}
			System.out.println("心跳已登记");
		}
		catch (IOException | InterruptedException exception) {
			if (exception instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
			System.out.println("心跳没有登记，" + exception.getMessage());
		}
	}

	private static String json(String value) {
		return value.replace("\\", "\\\\").replace("\"", "\\\"");
	}

	private static String setting(String key, String fallback) {
		String value = System.getenv(key);
		if (value == null || value.isBlank()) {
			return fallback;
		}
		return value.strip();
	}

}
