package dev.helix.api;

import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import dev.helix.auth.AuthController;
import dev.helix.auth.GitlabUser;
import dev.helix.board.CurrentProject;
import dev.helix.worker.AgentPresence;
import dev.helix.worker.AgentSessionService;
import dev.helix.worker.WorkerIssueRead;
import dev.helix.worker.SubtaskScheduler;
import dev.helix.worker.SubtaskScheduler.AgentSessionView;
import dev.helix.worker.SubtaskScheduler.Dispatch;
import dev.helix.worker.SubtaskScheduler.ScheduleView;
import dev.helix.worker.WorkerRegistry;
import dev.helix.worker.WorkerRegistry.WorkerView;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpSession;

@RestController
@RequestMapping("/api")
public class WorkerController {

	private static final JsonMapper JSON = new JsonMapper();

	private final WorkerRegistry registry;

	private final SubtaskScheduler scheduler;

	private final AgentSessionService agentSessions;

	private final CurrentProject currentProject;

	private final WorkerIssueRead issueRead;

	private final AgentPresence presence;

	private final dev.helix.worker.IssueResourceService resources;

	private final dev.helix.auth.GitlabSessionToken tokens;

	private final dev.helix.board.ProjectAccess access;

	public WorkerController(WorkerRegistry registry, SubtaskScheduler scheduler, AgentSessionService agentSessions,
			CurrentProject currentProject, WorkerIssueRead issueRead, AgentPresence presence,
			dev.helix.worker.IssueResourceService resources, dev.helix.auth.GitlabSessionToken tokens,
			dev.helix.board.ProjectAccess access) {
		this.registry = registry;
		this.scheduler = scheduler;
		this.agentSessions = agentSessions;
		this.currentProject = currentProject;
		this.issueRead = issueRead;
		this.presence = presence;
		this.resources = resources;
		this.tokens = tokens;
		this.access = access;
	}

	@GetMapping("/issues/{number}/agent-session")
	public AgentSessionView session(@PathVariable int number, HttpSession session) {
		return agentSessions.open(currentProject.resolve(session).getId(), number);
	}

	@PostMapping("/issues/{number}/agent-session")
	public ResponseEntity<?> create(@PathVariable int number, HttpSession session) {
		try {
			return ResponseEntity.ok(agentSessions.create(currentProject.resolve(session).getId(), number));
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@GetMapping("/issues/{number}/agent-sessions")
	public List<AgentSessionService.IssueAgentView> roster(@PathVariable int number, HttpSession session) {
		GitlabUser user = user(session);
		return agentSessions.roster(currentProject.resolve(session).getId(), number, user == null ? "" : user.username());
	}

	@PostMapping("/issues/{number}/agents/{name}/session")
	public ResponseEntity<?> createAgent(@PathVariable int number, @PathVariable String name, HttpSession session) {
		try {
			GitlabUser user = user(session);
			return ResponseEntity.ok(agentSessions.create(currentProject.resolve(session).getId(), number, name,
					user == null ? "" : user.username()));
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@GetMapping("/issues/{number}/agents/{name}/work-sessions")
	public ResponseEntity<?> workSessions(@PathVariable int number, @PathVariable String name, HttpSession session) {
		try {
			String body = agentSessions.workSessions(currentProject.resolve(session).getId(), number, name);
			return json(body);
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@PostMapping("/issues/{number}/agents/{name}/work-sessions")
	public ResponseEntity<?> openWork(@PathVariable int number, @PathVariable String name, HttpSession session) {
		try {
			String body = agentSessions.openWork(currentProject.resolve(session).getId(), number, name);
			return json(body);
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@GetMapping("/issues/{number}/agents/{name}/conversations")
	public ResponseEntity<?> agentConversations(@PathVariable int number, @PathVariable String name,
			@RequestParam(required = false) Long before, HttpSession session) {
		try {
			String body = agentSessions.conversations(currentProject.resolve(session).getId(), number, name, before);
			return json(body);
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@GetMapping("/issues/{number}/agents/{name}/conversations/{seq}")
	public ResponseEntity<?> agentConversation(@PathVariable int number, @PathVariable String name, @PathVariable long seq,
			HttpSession session) {
		try {
			String body = agentSessions.conversation(currentProject.resolve(session).getId(), number, name, seq);
			return json(body);
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@PostMapping("/issues/{number}/agents/{name}/messages")
	public ResponseEntity<?> agentSay(@PathVariable int number, @PathVariable String name, @RequestBody String body,
			HttpSession session) {
		try {
			String response = agentSessions.say(currentProject.resolve(session).getId(), number, name, body);
			return json(response);
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@GetMapping("/issues/{number}/agents/{name}/files")
	public ResponseEntity<?> agentFile(@PathVariable int number, @PathVariable String name,
			@RequestParam(required = false) String path, HttpSession session) {
		try {
			String body = agentSessions.file(currentProject.resolve(session).getId(), number, name, path);
			return json(body);
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@GetMapping(value = "/issues/{number}/agents/{name}/conversations/{seq}/stream", produces = "text/event-stream")
	public void agentStream(@PathVariable int number, @PathVariable String name, @PathVariable long seq, HttpSession session,
			jakarta.servlet.http.HttpServletResponse response) throws java.io.IOException {
		response.setCharacterEncoding("UTF-8");
		response.setContentType("text/event-stream");
		response.setHeader("Cache-Control", "no-cache, no-transform");
		response.setHeader("X-Accel-Buffering", "no");
		response.setBufferSize(1);
		try {
			agentSessions.stream(currentProject.resolve(session).getId(), number, name, seq, flushing(response));
		}
		catch (ResponseStatusException exception) {
			if (response.isCommitted()) {
				return;
			}
			response.setStatus(exception.getStatusCode().value());
			response.setContentType("application/json");
			String detail = exception.getReason() == null ? "对话没有读到。" : exception.getReason();
			response.getWriter().write("{\"detail\":\"" + detail.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}");
		}
	}

	@GetMapping("/issues/{number}/conversations")
	public ResponseEntity<?> conversations(@PathVariable int number, @RequestParam(required = false) Long before,
			HttpSession session) {
		try {
			String body = agentSessions.conversations(currentProject.resolve(session).getId(), number, before);
			return json(body);
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@GetMapping("/issues/{number}/conversations/{seq}")
	public ResponseEntity<?> conversation(@PathVariable int number, @PathVariable long seq, HttpSession session) {
		try {
			String body = agentSessions.conversation(currentProject.resolve(session).getId(), number, seq);
			return json(body);
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@PostMapping("/issues/{number}/messages")
	public ResponseEntity<?> say(@PathVariable int number, @RequestBody String body, HttpSession session) {
		try {
			String response = agentSessions.say(currentProject.resolve(session).getId(), number, body);
			return json(response);
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@GetMapping("/issues/{number}/files")
	public ResponseEntity<?> file(@PathVariable int number, @RequestParam(required = false) String path, HttpSession session) {
		try {
			String body = agentSessions.file(currentProject.resolve(session).getId(), number, path);
			return json(body);
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@GetMapping(value = "/issues/{number}/conversations/{seq}/stream", produces = "text/event-stream")
	public void stream(@PathVariable int number, @PathVariable long seq, HttpSession session,
			jakarta.servlet.http.HttpServletResponse response) throws java.io.IOException {
		response.setCharacterEncoding("UTF-8");
		response.setContentType("text/event-stream");
		response.setHeader("Cache-Control", "no-cache, no-transform");
		response.setHeader("X-Accel-Buffering", "no");
		response.setBufferSize(1);
		try {
			agentSessions.stream(currentProject.resolve(session).getId(), number, seq, flushing(response));
		}
		catch (ResponseStatusException exception) {
			if (response.isCommitted()) {
				return;
			}
			response.setStatus(exception.getStatusCode().value());
			response.setContentType("application/json");
			String detail = exception.getReason() == null ? "对话没有读到。" : exception.getReason();
			response.getWriter().write("{\"detail\":\"" + detail.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}");
		}
	}

	@PostMapping("/workers/{id}/issues/{number}/hitl")
	public ResponseEntity<?> hitl(@PathVariable String id, @PathVariable int number) {
		try {
			issueRead.hitl(id, number);
			return ResponseEntity.ok(Map.of("added", "ai/hitl"));
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@PostMapping("/workers/{id}/issues/{number}/unmanage")
	public ResponseEntity<?> unmanage(@PathVariable String id, @PathVariable int number) {
		try {
			issueRead.unmanage(id, number);
			return ResponseEntity.ok(Map.of("removed", "ai/managed"));
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@PostMapping("/workers/{id}/issues/{number}/comments")
	public ResponseEntity<?> comment(@PathVariable String id, @PathVariable int number, @RequestBody CommentRequest request) {
		try {
			return json(issueRead.comment(id, number, request == null ? "" : request.body()));
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@PutMapping("/workers/{id}/issues/{number}/spec")
	public ResponseEntity<?> spec(@PathVariable String id, @PathVariable int number, @RequestBody String body) {
		try {
			return json(issueRead.saveSpec(id, number, body));
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@PutMapping("/workers/{id}/issues/{number}/debug-env")
	public ResponseEntity<?> debugEnv(@PathVariable String id, @PathVariable int number,
			@RequestBody DebugEnvRequest request) {
		try {
			if (request == null) {
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "要给出调试环境地址。传空字符串就清掉。");
			}
			return json(issueRead.saveDebugEnv(id, number, request.url()));
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@GetMapping("/workers/{id}/issues/{number}")
	public ResponseEntity<?> issue(@PathVariable String id, @PathVariable int number) {
		try {
			return json(issueRead.read(id, number));
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@PostMapping("/workers/{id}/issues/{number}/agents/{agent}/tasks")
	public ResponseEntity<?> task(@PathVariable String id, @PathVariable int number, @PathVariable String agent,
			@RequestBody String body) {
		try {
			return json(agentSessions.dispatch(id, number, agent, body));
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@GetMapping("/workers/{id}/issues/{number}/agents/{agent}/conversations")
	public ResponseEntity<?> catalog(@PathVariable String id, @PathVariable int number, @PathVariable String agent,
			@RequestParam(required = false) Long before) {
		try {
			return json(agentSessions.catalog(id, number, agent, before));
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@GetMapping("/workers/{id}/issues/{number}/agents/{agent}/conversations/{seq}")
	public ResponseEntity<?> transcript(@PathVariable String id, @PathVariable int number, @PathVariable String agent,
			@PathVariable long seq) {
		try {
			return json(agentSessions.transcript(id, number, agent, seq));
		}
		catch (ResponseStatusException exception) {
			return failure(exception);
		}
	}

	@GetMapping("/workers")
	public List<dev.helix.worker.IssueResourceService.WorkerResources> list() {
		return resources.workers();
	}

	@PostMapping("/workers/resources/sweep")
	public dev.helix.worker.IssueResourceService.SweepResult sweep(HttpSession session) {
		dev.helix.board.ProjectEntity project = currentProject.resolve(session);
		String token = tokens.require(session);
		access.requireMaintainer(token, project, user(session), "只有维护者可以清理已结束任务的资源。");
		return resources.releaseFinished();
	}

	@PostMapping("/workers/heartbeat")
	public WorkerView heartbeat(@RequestBody HeartbeatRequest request) {
		String id = request == null ? null : request.id();
		String name = request == null ? null : request.name();
		String address = request == null ? null : request.address();
		WorkerView view = registry.heartbeat(id, name, address);
		if (request != null && request.runs() != null) {
			presence.replace(id, request.runs().stream()
					.map(run -> new AgentPresence.Reported(run.issue(), run.agent()))
					.toList());
		}
		return view;
	}

	@GetMapping("/workers/{id}/dispatches")
	public List<Dispatch> dispatches(@PathVariable String id) {
		return scheduler.dispatches(id);
	}

	@PostMapping("/workers/{id}/bindings")
	public ScheduleView bind(@PathVariable String id, @RequestBody BindingRequest request) {
		long issueId = request == null || request.issueId() == null ? 0 : request.issueId();
		String workspace = request == null ? null : request.workspace();
		return scheduler.bind(id, issueId, workspace);
	}

	@PostMapping("/workers/{id}/subtasks/{issueId}/result")
	public ScheduleView finish(@PathVariable String id, @PathVariable long issueId, @RequestBody ResultRequest request) {
		String phase = request == null ? null : request.phase();
		String text = request == null ? null : request.text();
		String failure = request == null ? null : request.failure();
		return scheduler.finish(id, issueId, phase, text, failure);
	}

	@PostMapping("/subtasks/{issueId}/schedule")
	public ResponseEntity<ScheduleView> schedule(@PathVariable long issueId, @RequestBody ScheduleRequest request) {
		String agent = request == null ? null : request.agent();
		String message = request == null ? null : request.message();
		ScheduleView view = scheduler.schedule(issueId, agent, message);
		HttpStatus status = "interrupted".equals(view.state()) ? HttpStatus.CONFLICT : HttpStatus.OK;
		return ResponseEntity.status(status).body(view);
	}

	public record CommentRequest(String body) {
	}

	public record HeartbeatRequest(String id, String name, String address, List<RunReport> runs) {
	}

	public record RunReport(int issue, String agent) {
	}

	public record BindingRequest(Long issueId, String workspace) {
	}

	public record ResultRequest(String phase, String text, String failure) {
	}

	public record ScheduleRequest(String agent, String message) {
	}

	public record DebugEnvRequest(String url) {
	}

	private static java.io.OutputStream flushing(jakarta.servlet.http.HttpServletResponse response) throws java.io.IOException {
		java.io.OutputStream raw = response.getOutputStream();
		return new java.io.OutputStream() {
			@Override
			public void write(int value) throws java.io.IOException {
				raw.write(value);
			}

			@Override
			public void write(byte[] buffer, int offset, int length) throws java.io.IOException {
				raw.write(buffer, offset, length);
			}

			@Override
			public void flush() throws java.io.IOException {
				raw.flush();
				response.flushBuffer();
			}
		};
	}

	private static GitlabUser user(HttpSession session) {
		if (session == null || !(session.getAttribute(AuthController.SESSION_USER) instanceof GitlabUser user)) {
			return null;
		}
		return user;
	}

	private static ResponseEntity<Map<String, String>> failure(ResponseStatusException exception) {
		String detail = exception.getReason() == null ? "对话没有读到。" : exception.getReason();
		return ResponseEntity.status(exception.getStatusCode()).body(Map.of("detail", detail));
	}

	private static ResponseEntity<JsonNode> json(String body) {
		return ResponseEntity.ok(JSON.readTree(body));
	}

}
