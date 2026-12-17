package dev.helix.duty;

import java.nio.file.Path;
import java.util.List;

import dev.helix.agentkit.AgentKitProperties;
import dev.helix.agentkit.AgentKitRuntime;
import dev.helix.agentkit.ModelPace;
import dev.helix.agentkit.AgentKitRuntime.RunResult;

import org.springframework.stereotype.Component;

@Component
class AgentKitDutyHands implements DutyHands {

	private final AgentKitRuntime runtime;

	private final AgentKitRuntime fast;

	AgentKitDutyHands(AgentKitProperties properties) {
		String workspace = properties.workspace();
		Path base = Path.of(workspace == null || workspace.isBlank() ? System.getProperty("user.home") + "/helix-agents" : workspace);
		this.runtime = new AgentKitRuntime(properties, base.resolve("duty-sessions"));
		this.fast = new AgentKitRuntime(properties, base.resolve("duty-sessions-fast"), () -> null, null, ModelPace.FAST);
	}

	@Override
	public String ask(String system, String message, List<String> skills, Path workspace) {
		return run(runtime, system, message, skills, workspace);
	}

	@Override
	public String judge(String system, String message, List<String> skills, Path workspace) {
		return run(fast, system, message, skills, workspace);
	}

	private static String run(AgentKitRuntime runtime, String system, String message, List<String> skills, Path workspace) {
		RunResult result = runtime.execute(system, "duty", message, workspace, java.util.Map.of(),
				skills == null ? List.of() : skills);
		if (result.failure() != null && !result.failure().isBlank() && (result.text() == null || result.text().isBlank())) {
			throw new IllegalStateException(result.failure());
		}
		return result.text() == null ? "" : result.text();
	}

}
