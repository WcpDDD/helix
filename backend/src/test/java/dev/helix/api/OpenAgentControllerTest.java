package dev.helix.api;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import dev.helix.agentkit.AgentRuns;
import dev.helix.agentkit.MainAsks;
import dev.helix.mcp.McpProperties;

import org.junit.jupiter.api.Test;

import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenAgentControllerTest {

	@Test
	void anOpenCallStartsTheMainAgentAndALaterReadReturnsTheResult() throws Exception {
		AgentRuns runs = new AgentRuns();
		CountDownLatch release = new CountDownLatch(1);
		OpenController controller = controller(runs, release);
		AgentRuns.AskView opened = controller.ask("Bearer secret", new OpenController.AskRequest("交给主 agent"));

		assertThat(opened.status()).isEqualTo("running");
		assertThat(controller.agent("Bearer secret", opened.id()).status()).isEqualTo("running");

		release.countDown();
		AgentRuns.AskView done = null;
		for (int i = 0; i < 50; i++) {
			AgentRuns.AskView current = controller.agent("Bearer secret", opened.id());
			if ("done".equals(current.status())) {
				done = current;
				break;
			}
			Thread.sleep(20);
		}
		assertThat(done).isNotNull();
		assertThat(done.text()).isEqualTo("主 agent 的答复");

		MockHttpServletResponse response = new MockHttpServletResponse();
		controller.agentStream("Bearer secret", opened.id(), response);
		String stream = response.getContentAsString(StandardCharsets.UTF_8);
		assertThat(response.getContentType()).startsWith("text/event-stream");
		assertThat(stream).contains("event: snapshot").contains("event: done").contains("主 agent 的答复");
	}

	@Test
	void aMissingTokenAndABlankRequestAreRejected() {
		OpenController controller = controller(new AgentRuns(), new CountDownLatch(0));
		assertThatThrownBy(() -> controller.ask(null, new OpenController.AskRequest("你好")))
				.isInstanceOf(ResponseStatusException.class);
		assertThatThrownBy(() -> controller.ask("Bearer secret", new OpenController.AskRequest("  ")))
				.isInstanceOf(ResponseStatusException.class)
				.hasMessageContaining("要说一句");
		assertThatThrownBy(() -> controller.agent("Bearer secret", "missing")).isInstanceOf(ResponseStatusException.class)
				.hasMessageContaining("没有这个请求");
	}

	private static OpenController controller(AgentRuns runs, CountDownLatch release) {
		MainAsks asks = new MainAsks() {

			@Override
			public AgentRuns.AskView ask(String text) {
				return runs.start(text, (id, sink) -> Thread.startVirtualThread(() -> {
					try {
						if (release.getCount() > 0 && !release.await(2, TimeUnit.SECONDS)) {
							sink.finish("failed", "超时", List.of());
							return;
						}
						sink.text("主 agent 的答复");
						sink.finish("done", "主 agent 的答复", List.of());
					}
					catch (InterruptedException exception) {
						Thread.currentThread().interrupt();
						sink.finish("failed", "中断", List.of());
					}
				}));
			}

			@Override
			public AgentRuns.AskView status(String id) {
				AgentRuns.AskView live = runs.find(id);
				if (live == null) {
					throw new ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "没有这个请求。");
				}
				return live;
			}

			@Override
			public void stream(String id, OutputStream out) throws IOException {
				if (runs.find(id) == null) {
					throw new ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "没有这个请求。");
				}
				runs.stream(id, out);
			}

		};
		return new OpenController(null, new McpProperties("secret"), asks);
	}

}
