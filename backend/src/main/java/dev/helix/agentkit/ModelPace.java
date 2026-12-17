package dev.helix.agentkit;

/** issue 上的 agent 用 default。服务端对话和全局 agent 用 fast。fast 没配时退回 default。 */
public enum ModelPace {

	DEFAULT,
	FAST

}
