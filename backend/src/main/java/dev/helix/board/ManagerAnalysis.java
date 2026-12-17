package dev.helix.board;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import dev.helix.worker.AgentPresence;
import dev.helix.worker.AgentSessionService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class ManagerAnalysis {

	private static final Logger log = LoggerFactory.getLogger(ManagerAnalysis.class);

	private final AgentRepository agents;

	private final AgentSessionService sessions;

	private final MockRuntime runtime;

	private final AgentPresence presence;

	private final ScheduleLog journal;

	private final JsonMapper json = new JsonMapper();

	public ManagerAnalysis(AgentRepository agents, AgentSessionService sessions, MockRuntime runtime, AgentPresence presence,
			ScheduleLog journal) {
		this.agents = agents;
		this.sessions = sessions;
		this.runtime = runtime;
		this.presence = presence;
		this.journal = journal;
	}

	public void analyze(String accessToken, ProjectEntity project, int iid, List<String> labels) {
		analyze(accessToken, project, iid, labels, "");
	}

	public void analyze(String accessToken, ProjectEntity project, int iid, List<String> labels, String goal) {
		analyze(accessToken, project, iid, labels, goal, List.of());
	}

	public void analyze(String accessToken, ProjectEntity project, int iid, List<String> labels, String goal,
			List<GoalService.AttachedFile> files) {
		if (project.getId() == null) {
			return;
		}
		boolean delegated = goal != null && !goal.isBlank();
		if (labels != null && labels.contains(ProposalDraft.HITL)) {
			journal.write("coordinate", Map.of("issue", iid, "action", "stop", "note", "已经派给人。"));
			return;
		}
		Optional<AgentPresence.Run> live = presence.running(iid);
		if (live.isPresent()) {
			String who = who(project, live.get().agent());
			journal.write("coordinate", Map.of("issue", iid, "action", "stop", "tag", who, "note", who + " 还在运行。"));
			return;
		}
		Optional<MockRuntime.Lease> busy = runtime.running(project.getId(), iid);
		if (busy.isPresent()) {
			journal.write("coordinate", Map.of("issue", iid, "action", "stop", "tag", busy.get().tag(), "note",
					busy.get().tag() + " 还在运行，到 " + MockRuntime.format(busy.get().until()) + "。"));
			return;
		}
		AgentEntity manager = agents.findWithSkillsByTag(project.getId(), "manager").orElse(null);
		if (manager == null) {
			journal.write("coordinate", Map.of("issue", iid, "action", "stop", "note", "没有配置 manager。"));
			if (delegated) {
				throw new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT, "没有配置 manager。");
			}
			return;
		}
		try {
			sessions.create(project.getId(), iid, manager.getName());
			ObjectNode body = json.createObjectNode();
			String text = delegated ? "目标：" + goal.strip() + "。做这一轮。" : "做这一轮。";
			body.put("text", text);
			if (files != null && !files.isEmpty()) {
				var listed = body.putArray("files");
				for (GoalService.AttachedFile file : files) {
					if (file == null || file.path() == null || file.path().isBlank()) {
						continue;
					}
					ObjectNode attached = listed.addObject();
					attached.put("path", file.path().strip());
					attached.put("name", file.name() == null || file.name().isBlank() ? "附件" : file.name().strip());
				}
			}
			sessions.say(project.getId(), iid, manager.getName(), json.writeValueAsString(body));
		}
		catch (ResponseStatusException exception) {
			String reason = exception.getReason() == null ? "manager 会话没有送出去。" : exception.getReason();
			log.warn("manager 会话没有送出去 #{}：{}", iid, reason);
			journal.write("coordinate", Map.of("issue", iid, "action", "stop", "tag", "manager", "note", reason));
			if (delegated) {
				throw exception;
			}
			return;
		}
		journal.write("coordinate", Map.of("issue", iid, "action", "ask", "tag", "manager", "note", "交给 manager 的会话。"));
	}

	private String who(ProjectEntity project, String agentName) {
		if (agentName == null || agentName.isBlank()) {
			return "agent";
		}
		return agents.findWithSkillsByName(project.getId(), agentName)
				.map(agent -> {
					String tag = agent.getTag();
					return tag == null || tag.isBlank() ? agent.getName() : tag;
				})
				.orElse("agent");
	}

}
