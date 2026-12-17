package dev.helix.agentkit;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ModelPaceTest {

	@Test
	void workUsesTheDefaultModel() {
		AgentKitProperties properties = properties("glm-5.3", "glm-fast");

		assertThat(properties.modelFor(ModelPace.DEFAULT)).isEqualTo("glm-5.3");
	}

	@Test
	void conversationUsesTheFastModel() {
		AgentKitProperties properties = properties("glm-5.3", "glm-fast");

		assertThat(properties.modelFor(ModelPace.FAST)).isEqualTo("glm-fast");
	}

	@Test
	void fastFallsBackToTheDefaultModelWhenUnset() {
		assertThat(properties("glm-5.3", null).modelFor(ModelPace.FAST)).isEqualTo("glm-5.3");
		assertThat(properties("glm-5.3", "  ").modelFor(ModelPace.FAST)).isEqualTo("glm-5.3");
	}

	private static AgentKitProperties properties(String model, String fast) {
		return new AgentKitProperties(null, model, "https://llm.example/v1", "key", 6, null, fast);
	}

}
