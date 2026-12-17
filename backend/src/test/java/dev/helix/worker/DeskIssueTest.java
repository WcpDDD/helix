package dev.helix.worker;

import java.net.InetSocketAddress;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DeskIssueTest {

	@Test
	void theDeskPromptCarriesTheIssueAndItsDebugEnv() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/api/workers/worker-k8s/issues/236", exchange -> {
			byte[] body = """
					{"title":"调试环境","description":"目标：把地址写上","labels":["ai/managed"],"comments":[{"id":9,"body":"工作记录：还没有地址"}],"mrs":[],"debugEnv":"https://debug.example/app"}
					""".getBytes(java.nio.charset.StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
		try {
			String host = "http://127.0.0.1:" + server.getAddress().getPort();
			String snapshot = DeskIssue.load(host, "worker-k8s", 236);
			String prompt = WorkerProcess.deskInstructions(236, host, "worker-k8s", snapshot);

			assertThat(prompt).contains("issue #236").contains("标题：调试环境").contains("目标：把地址写上")
					.contains("debugEnv：https://debug.example/app")
					.contains("集群里看到的地址都不能代替")
					.contains("/api/workers/worker-k8s/issues/236");
			assertThat(prompt).doesNotContain("调度其他 Agent");
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	void theWorkspaceRemoteIdentifiesTheIssueProject() {
		assertThat(DeskIssue.remote(java.nio.file.Path.of("/tmp/helix-desk-root/issue-236")))
				.isEqualTo("hackers.oalite.com/qingflow-develop/qingflow-workspace");
	}

	@Test
	void workspaceCopiesStandInWhenTheIssueCannotBeLoaded() throws Exception {
		java.nio.file.Path workspace = java.nio.file.Files.createTempDirectory("desk-issue");
		java.nio.file.Files.writeString(workspace.resolve("issue236_description.md"), "目标：同一用户的多个 thread 复用同一沙箱。");
		java.nio.file.Files.writeString(workspace.resolve("ENVIRONMENT.md"), "集群里有 agent-feat-* 各分支测试环境。");
		String snapshot = DeskIssue.load("http://127.0.0.1:9", "worker-k8s", 236, workspace);
		String prompt = WorkerProcess.deskInstructions(236, "http://127.0.0.1:9", "worker-k8s", snapshot);

		assertThat(prompt).contains("同一用户的多个 thread 复用同一沙箱")
				.contains("agent-feat-*")
				.contains("debugEnv：没有")
				.contains("issue #236");
		assertThat(prompt).doesNotContain("这一轮没有拉到 issue 原文");
	}

	@Test
	void aMissingIssueSaysSoInsteadOfInventingOne() {
		String prompt = WorkerProcess.deskInstructions(236, "http://127.0.0.1:9", "worker-k8s", "");

		assertThat(prompt).contains("这一轮没有拉到 issue 原文").contains("issue #236");
	}
}
