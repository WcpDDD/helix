package dev.helix.agentkit;

import java.util.Map;

import io.agentkit.infra.llm.ConfiguredModels;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class AgentKitRuntimeModelTest {

	@Test
	void theSameVisionModelStaysOnTheChatModel() {
		Map<String, String> env = AgentKitRuntime.modelEnv("glm-5.3-flash", "key", "http://127.0.0.1/v1", "glm-5.3-flash");

		assertThat(env).doesNotContainKey("AGENTKIT_VL_MODEL");
		assertThat(env.get(ConfiguredModels.VISION)).isEqualTo("true");
		assertThatCode(() -> ConfiguredModels.plan(env, "http://127.0.0.1/v1", 8192, 65536)).doesNotThrowAnyException();
	}

	@Test
	void aDifferentVisionModelStaysBesideTheChatModel() {
		Map<String, String> env = AgentKitRuntime.modelEnv("glm-5.3", "key", "http://127.0.0.1/v1", "glm-5.3-flash");

		assertThat(env.get("AGENTKIT_VL_MODEL")).isEqualTo("glm-5.3-flash");
		assertThatCode(() -> ConfiguredModels.plan(env, "http://127.0.0.1/v1", 8192, 65536)).doesNotThrowAnyException();
	}

}
