package dev.helix.agentkit;

import java.io.IOException;
import java.io.OutputStream;

import dev.helix.board.CurrentProject;
import dev.helix.board.ProjectEntity;

import org.springframework.stereotype.Service;

/**
 * 开放接口上的首页主 agent。每次请求单独开会话，不占用某个人的首页对话。
 */
@Service
public class OpenMainAgent implements MainAsks {

	private final AgentRuns runs = new AgentRuns();

	private final HomeAgentService home;

	private final CurrentProject projects;

	public OpenMainAgent(HomeAgentService home, CurrentProject projects) {
		this.home = home;
		this.projects = projects;
	}

	@Override
	public AgentRuns.AskView ask(String text) {
		ProjectEntity project = projects.resolve(null);
		return runs.start(text, (id, sink) -> home.askOpen(project, id, text, sink));
	}

	@Override
	public AgentRuns.AskView status(String id) {
		AgentRuns.AskView live = runs.find(id);
		if (live != null) {
			return live;
		}
		return home.savedOpen(id);
	}

	@Override
	public void stream(String id, OutputStream out) throws IOException {
		if (runs.find(id) != null) {
			runs.stream(id, out);
			return;
		}
		runs.replay(home.savedOpen(id), out);
	}

}
