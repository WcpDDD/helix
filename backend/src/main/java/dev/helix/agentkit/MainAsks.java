package dev.helix.agentkit;

import java.io.IOException;
import java.io.OutputStream;

/**
 * 对外发起主 agent 请求，并按编号取状态或事件流。
 */
public interface MainAsks {

	AgentRuns.AskView ask(String text);

	AgentRuns.AskView status(String id);

	void stream(String id, OutputStream out) throws IOException;

}
