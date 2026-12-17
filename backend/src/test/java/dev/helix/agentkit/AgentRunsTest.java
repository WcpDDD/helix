package dev.helix.agentkit;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentRunsTest {

	@Test
	void aRequestReturnsImmediatelyAndALaterReadSeesTheResult() throws Exception {
		AgentRuns runs = new AgentRuns();
		CountDownLatch started = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AgentRuns.AskView opened = runs.start("看一下发布", (id, sink) -> Thread.startVirtualThread(() -> {
			started.countDown();
			try {
				if (!release.await(2, TimeUnit.SECONDS)) {
					sink.finish("failed", "超时", List.of());
					return;
				}
				sink.tool("兜底答疑", "running");
				sink.text("正在看。");
				sink.finish("done", "发布已经完成。", List.of(new AgentRuns.AskTool("兜底答疑", "done")));
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				sink.finish("failed", "中断", List.of());
			}
		}));

		assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
		assertThat(opened.status()).isEqualTo("running");
		assertThat(opened.text()).isEmpty();
		assertThat(runs.find(opened.id()).status()).isEqualTo("running");

		release.countDown();
		AgentRuns.AskView done = waitUntil(runs, opened.id(), "done");
		assertThat(done.text()).isEqualTo("发布已经完成。");
		assertThat(done.tools()).containsExactly(new AgentRuns.AskTool("兜底答疑", "done"));
	}

	@Test
	void theEventStreamFollowsARunningRequestUntilItFinishes() throws Exception {
		AgentRuns runs = new AgentRuns();
		CountDownLatch streaming = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicReference<String> body = new AtomicReference<>();
		AgentRuns.AskView opened = runs.start("继续", (id, sink) -> Thread.startVirtualThread(() -> {
			try {
				if (!streaming.await(2, TimeUnit.SECONDS)) {
					sink.finish("failed", "超时", List.of());
					return;
				}
				if (!release.await(2, TimeUnit.SECONDS)) {
					sink.finish("failed", "超时", List.of());
					return;
				}
				sink.text("结果是 42");
				sink.finish("done", "结果是 42", List.of());
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				sink.finish("failed", "中断", List.of());
			}
		}));
		Thread reader = Thread.startVirtualThread(() -> {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			try {
				streaming.countDown();
				runs.stream(opened.id(), out);
				body.set(out.toString(StandardCharsets.UTF_8));
			}
			catch (Exception exception) {
				body.set(exception.toString());
			}
		});

		assertThat(streaming.await(2, TimeUnit.SECONDS)).isTrue();
		Thread.sleep(50);
		release.countDown();
		reader.join(2000);
		assertThat(body.get()).contains("event: snapshot").contains("event: text").contains("结果是 42").contains("event: done");
	}

	@Test
	void aSavedRunningTurnIsReportedAsInterrupted() {
		AgentRuns.AskView view = AgentRuns.fromSaved("session-1", """
				[{"role":"user","status":"done","text":"你好","tools":[]},
				 {"role":"assistant","status":"running","text":"","tools":[{"name":"兜底答疑","status":"running"}]}]
				""");

		assertThat(view.status()).isEqualTo("failed");
		assertThat(view.text()).isEqualTo("这轮中断了。");
		assertThat(view.tools()).containsExactly(new AgentRuns.AskTool("兜底答疑", "failed"));
	}

	@Test
	void aBlankRequestIsRejected() {
		AgentRuns runs = new AgentRuns();
		assertThatThrownBy(() -> runs.start("  ", (id, sink) -> {
		})).isInstanceOf(ResponseStatusException.class).hasMessageContaining("要说一句");
	}

	@Test
	void anUnknownRequestIsMissing() {
		AgentRuns runs = new AgentRuns();
		assertThat(runs.find("missing")).isNull();
		assertThatThrownBy(() -> runs.stream("missing", new ByteArrayOutputStream())).isInstanceOf(ResponseStatusException.class)
				.hasMessageContaining("没有这个请求");
	}

	private static AgentRuns.AskView waitUntil(AgentRuns runs, String id, String status) throws InterruptedException {
		for (int i = 0; i < 50; i++) {
			AgentRuns.AskView current = runs.find(id);
			if (current != null && status.equals(current.status())) {
				return current;
			}
			Thread.sleep(20);
		}
		return runs.find(id);
	}

}
