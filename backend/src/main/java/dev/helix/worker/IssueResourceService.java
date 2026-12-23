package dev.helix.worker;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import dev.helix.board.BoardFile;
import dev.helix.board.IssueEntity;
import dev.helix.board.IssueRepository;
import dev.helix.board.WorkspaceBoard;
import dev.helix.worker.WorkerRegistry.CallableWorker;
import dev.helix.worker.WorkerRegistry.WorkerView;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class IssueResourceService {

	private static final Logger log = LoggerFactory.getLogger(IssueResourceService.class);

	private static final JsonMapper JSON = new JsonMapper();

	private final WorkerRegistry registry;

	private final WorkerConversationClient workers;

	private final WorkspaceBoard boards;

	private final IssueRepository issues;

	private final AgentSessionRepository sessions;

	public IssueResourceService(WorkerRegistry registry, WorkerConversationClient workers, WorkspaceBoard boards,
			IssueRepository issues, AgentSessionRepository sessions) {
		this.registry = registry;
		this.workers = workers;
		this.boards = boards;
		this.issues = issues;
		this.sessions = sessions;
	}

	public List<WorkerResources> workers() {
		List<WorkerResources> views = new ArrayList<>();
		for (WorkerView worker : registry.list()) {
			views.add(new WorkerResources(worker.id(), worker.name(), worker.alive(), worker.lastHeartbeat(),
					workspaces(worker.id())));
		}
		return views;
	}

	public ReleaseResult releaseTask(long projectId, int number) {
		Set<Integer> targets = new LinkedHashSet<>();
		targets.add(number);
		BoardFile board = boards.current(projectId);
		if (board != null) {
			targets.addAll(board.childrenOf(number));
		}
		List<Integer> released = new ArrayList<>();
		for (int issue : targets) {
			if (releaseIssue(issue)) {
				released.add(issue);
			}
		}
		return new ReleaseResult(number, List.copyOf(released));
	}

	public void releaseIfFinished(long projectId, int number, String status) {
		if (!finished(status)) {
			return;
		}
		try {
			releaseTask(projectId, number);
		}
		catch (RuntimeException exception) {
			log.warn("issue {} 的资源没有释放: {}", number, exception.getMessage());
		}
	}

	public SweepResult releaseFinished() {
		Set<Integer> present = new LinkedHashSet<>();
		for (WorkerView worker : registry.list()) {
			for (WorkspaceView space : workspaces(worker.id())) {
				present.add(space.issue());
			}
		}
		List<Integer> released = new ArrayList<>();
		for (IssueEntity issue : issues.findAllFetched()) {
			if (!issue.isMainIssue()) {
				continue;
			}
			String status = issue.getTask() == null ? issue.getStatus() : issue.getTask().getRollupStatus();
			if (!finished(status) && !finished(issue.getStatus())) {
				continue;
			}
			if (!stillHeld(issue.getProject().getId(), issue.getGitIssueNumber(), present)) {
				continue;
			}
			try {
				ReleaseResult result = releaseTask(issue.getProject().getId(), issue.getGitIssueNumber());
				released.addAll(result.released());
			}
			catch (RuntimeException exception) {
				log.warn("issue {} 的资源没有释放: {}", issue.getGitIssueNumber(), exception.getMessage());
			}
		}
		return new SweepResult(List.copyOf(released));
	}

	private boolean stillHeld(long projectId, int number, Set<Integer> present) {
		if (present.contains(number)) {
			return true;
		}
		BoardFile board = boards.current(projectId);
		if (board == null) {
			return false;
		}
		for (int child : board.childrenOf(number)) {
			if (present.contains(child)) {
				return true;
			}
		}
		return false;
	}

	private boolean releaseIssue(int issue) {
		boolean released = false;
		for (WorkerView worker : registry.list()) {
			CallableWorker live = registry.live(worker.id()).orElse(null);
			if (live == null) {
				continue;
			}
			WorkerConversationClient.Exchange exchange = workers.post(live.address(), "/workspaces/" + issue + "/release",
					"{}");
			if (exchange.status() >= 200 && exchange.status() < 300) {
				released = true;
			}
			else if (exchange.status() != 404) {
				log.warn("worker {} 没有释放 issue {}: {}", worker.id(), issue, exchange.status());
			}
		}
		List<AgentSessionEntity> bound = new ArrayList<>();
		for (IssueEntity row : issues.findAllFetched()) {
			if (row.getGitIssueNumber() == issue) {
				bound.addAll(sessions.findByProjectIdAndIssueNumberOrderByAgentIdAsc(row.getProject().getId(), issue));
			}
		}
		if (!bound.isEmpty()) {
			sessions.deleteAll(bound);
		}
		return released;
	}

	private List<WorkspaceView> workspaces(String workerId) {
		CallableWorker live = registry.live(workerId).orElse(null);
		if (live == null) {
			return List.of();
		}
		WorkerConversationClient.Exchange exchange = workers.get(live.address(), "/workspaces");
		if (exchange.status() < 200 || exchange.status() >= 300 || exchange.body() == null || exchange.body().isBlank()) {
			return List.of();
		}
		try {
			JsonNode root = JSON.readTree(exchange.body());
			List<WorkspaceView> views = new ArrayList<>();
			for (JsonNode node : root.path("workspaces")) {
				int issue = node.path("issue").asInt();
				if (issue > 0) {
					views.add(new WorkspaceView(issue, node.path("name").asString("issue-" + issue)));
				}
			}
			return List.copyOf(views);
		}
		catch (RuntimeException exception) {
			return List.of();
		}
	}

	static boolean finished(String status) {
		return "已上线".equals(status) || "已关闭".equals(status);
	}

	public record WorkspaceView(int issue, String name) {
	}

	public record WorkerResources(String id, String name, boolean alive, java.time.Instant lastHeartbeat,
			List<WorkspaceView> workspaces) {
	}

	public record ReleaseResult(int issue, List<Integer> released) {
	}

	public record SweepResult(List<Integer> released) {
	}

}
