package dev.helix.worker;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DebugEnvDispatchTest {

	@Test
	void anEmptyDebugEnvIsWrittenIntoTheDeveloperTask() {
		String task = AgentSessionService.prepareTask("写方案。", "developer", "");

		assertThat(task).startsWith("写方案。")
				.contains("调试环境还没有地址")
				.contains("只写在评论里不算做完")
				.contains("不要写方案，也不要实现");
	}

	@Test
	void aRecordedDebugEnvLeavesTheTaskAlone() {
		assertThat(AgentSessionService.prepareTask("写方案。", "developer", "https://debug.example"))
				.isEqualTo("写方案。");
	}

	@Test
	void reviewAndTestWaitUntilTheDebugEnvExists() {
		assertThatThrownBy(() -> AgentSessionService.prepareTask("跑冒烟。", "tester", " "))
				.isInstanceOf(ResponseStatusException.class)
				.hasMessageContaining("调试环境还没有地址");
		assertThatThrownBy(() -> AgentSessionService.prepareTask("对齐。", "reviewer", null))
				.isInstanceOf(ResponseStatusException.class);
	}

	@Test
	void proposalCanProceedBeforeTheDebugEnvExists() {
		assertThat(AgentSessionService.prepareTask("写提案。", "proposal", "")).isEqualTo("写提案。");
	}

}
