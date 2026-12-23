package dev.helix.api;

import java.util.List;

import dev.helix.auth.AuthController;
import dev.helix.auth.GitlabSessionToken;
import dev.helix.auth.GitlabUser;
import dev.helix.board.CurrentProject;
import dev.helix.board.ProjectAccess;
import dev.helix.board.ProjectEntity;
import dev.helix.board.SpecCheckout;
import dev.helix.board.TaskBoardService;
import dev.helix.board.TaskCreateService;
import dev.helix.board.TaskDeleteService;
import dev.helix.board.TaskStatusService;
import dev.helix.board.TaskView;
import dev.helix.board.WorkspaceBoard;
import dev.helix.board.WorkspaceSpecService;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpSession;

@RestController
@RequestMapping("/api")
public class TaskController {

	private final TaskBoardService taskBoardService;

	private final TaskStatusService taskStatusService;

	private final WorkspaceSpecService specs;

	private final WorkspaceBoard boards;

	private final CurrentProject currentProject;

	private final TaskCreateService taskCreateService;

	private final TaskDeleteService taskDeleteService;

	private final GitlabSessionToken tokens;

	private final ProjectAccess access;

	private final dev.helix.worker.IssueResourceService resources;

	public TaskController(TaskBoardService taskBoardService, TaskStatusService taskStatusService,
			WorkspaceSpecService specs, WorkspaceBoard boards, CurrentProject currentProject,
			TaskCreateService taskCreateService, TaskDeleteService taskDeleteService, GitlabSessionToken tokens,
			ProjectAccess access, dev.helix.worker.IssueResourceService resources) {
		this.taskBoardService = taskBoardService;
		this.taskStatusService = taskStatusService;
		this.specs = specs;
		this.boards = boards;
		this.currentProject = currentProject;
		this.taskCreateService = taskCreateService;
		this.taskDeleteService = taskDeleteService;
		this.tokens = tokens;
		this.access = access;
		this.resources = resources;
	}

	@PostMapping("/tasks")
	public ResponseEntity<CreatedTask> create(@RequestBody CreateTask request, HttpSession session) {
		var created = taskCreateService.create(tokens.require(session), currentProject.resolve(session), request.title(),
				request.kind(), request.fields(), request.attachments(), Boolean.TRUE.equals(request.delegate()),
				author(session), username(session));
		return ResponseEntity.status(HttpStatus.CREATED)
				.body(new CreatedTask(Integer.toString(created.iid()), created.webUrl()));
	}

	@PostMapping(value = "/tasks/uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	public UploadedTaskFile upload(@RequestParam("file") MultipartFile file, HttpSession session) {
		byte[] content = bytes(file);
		var uploaded = taskCreateService.upload(tokens.require(session), currentProject.resolve(session),
				file.getOriginalFilename(), content);
		return new UploadedTaskFile(uploaded.name(), uploaded.markdown());
	}

	@GetMapping("/tasks")
	public List<TaskView> list(HttpSession session) {
		var project = currentProject.resolve(session);
		if (boards.pinnedClasspath()) {
			return taskBoardService.list(project.getId());
		}
		String accessToken = tokens.require(session);
		try {
			return taskBoardService.listCheckout(project, boards.structure(project, accessToken), accessToken);
		}
		catch (ResponseStatusException exception) {
			if (exception.getStatusCode().value() != HttpStatus.UNAUTHORIZED.value()) {
				throw exception;
			}
			String refreshed = tokens.refresh(session);
			return taskBoardService.listCheckout(project, boards.structure(project, refreshed), refreshed);
		}
	}

	@DeleteMapping("/tasks/{code}")
	public ResponseEntity<Void> delete(@PathVariable int code, HttpSession session) {
		ProjectEntity project = currentProject.resolve(session);
		String token = tokens.require(session);
		access.requireWorkspaceMaintainer(token, project, user(session), "只有这个项目的维护者可以删除任务。");
		taskDeleteService.delete(token, project, code, username(session));
		resources.releaseIfFinished(project.getId(), code, "已关闭");
		return ResponseEntity.noContent().build();
	}

	@PutMapping("/tasks/{code}/owners")
	public OwnersResponse owners(@PathVariable int code, @RequestBody OwnersRequest request, HttpSession session) {
		ProjectEntity project = currentProject.resolve(session);
		String token = tokens.require(session);
		List<String> owners = taskStatusService.assignOwners(token, project.getId(), code, request.owners(),
				username(session));
		return new OwnersResponse(owners);
	}

	@PutMapping("/tasks/{code}/debug-env")
	public DebugEnvResponse debugEnv(@PathVariable int code, @RequestBody DebugEnvRequest request, HttpSession session) {
		if (request == null) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "要给出调试环境地址。传空字符串就清掉。");
		}
		ProjectEntity project = currentProject.resolve(session);
		tokens.require(session);
		String url = boards.saveDebugEnv(project, code, request.url(), username(session));
		return new DebugEnvResponse(url);
	}

	@PostMapping("/tasks/{code}/ship")
	public ResponseEntity<StatusResponse> ship(@PathVariable int code, HttpSession session) {
		ProjectEntity project = currentProject.resolve(session);
		String token = tokens.require(session);
		access.requireMaintainer(token, project, user(session), "只有维护者可以标为已上线。");
		TaskStatusService.Transition result = taskStatusService.markShipped(token, project.getId(), code);
		resources.releaseIfFinished(project.getId(), code, result.status());
		return ResponseEntity.ok(new StatusResponse(result.status(), result.stage(), result.releaseOn()));
	}

	@PostMapping("/tasks/{code}/resources/release")
	public dev.helix.worker.IssueResourceService.ReleaseResult releaseResources(@PathVariable int code,
			HttpSession session) {
		ProjectEntity project = currentProject.resolve(session);
		String token = tokens.require(session);
		access.requireMaintainer(token, project, user(session), "只有维护者可以释放任务资源。");
		return resources.releaseTask(project.getId(), code);
	}

	@PutMapping("/tasks/{code}/release")
	public ReleaseResponse schedule(@PathVariable int code, @RequestBody ReleaseRequest request, HttpSession session) {
		ProjectEntity project = currentProject.resolve(session);
		String token = tokens.require(session);
		access.requireMaintainer(token, project, user(session));
		String releaseOn = taskStatusService.schedule(project.getId(), code, request.releaseOn(),
				username(session));
		return new ReleaseResponse(releaseOn);
	}

	@GetMapping("/tasks/{code}/spec")
	public SpecCheckout spec(@PathVariable int code, HttpSession session) {
		return specs.checkout(currentProject.resolve(session).getId(), code);
	}

	@PostMapping("/tasks/{code}/status")
	public ResponseEntity<StatusResponse> transition(@PathVariable int code, @RequestBody StatusRequest request,
			HttpSession session) {
		ProjectEntity project = currentProject.resolve(session);
		TaskStatusService.Transition result = taskStatusService.transition(tokens.require(session),
				project.getId(), code, request.status(), request.releaseOn(), request.owners(),
				username(session));
		if (result.synced()) {
			resources.releaseIfFinished(project.getId(), code, result.status());
		}
		StatusResponse body = new StatusResponse(result.status(), result.stage(), result.releaseOn());
		HttpStatus http = result.synced() ? HttpStatus.OK : HttpStatus.CONFLICT;
		return ResponseEntity.status(http).body(body);
	}

	private static String author(HttpSession session) {
		if (session != null && session.getAttribute(AuthController.SESSION_USER) instanceof GitlabUser user) {
			if (user.name() != null && !user.name().isBlank()) {
				return user.name();
			}
			if (user.username() != null) {
				return user.username();
			}
		}
		return "";
	}

	private static String username(HttpSession session) {
		if (session != null && session.getAttribute(AuthController.SESSION_USER) instanceof GitlabUser user
				&& user.username() != null && !user.username().isBlank()) {
			return user.username();
		}
		return "";
	}

	private static GitlabUser user(HttpSession session) {
		if (session == null || !(session.getAttribute(AuthController.SESSION_USER) instanceof GitlabUser user)) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
		}
		return user;
	}

	private static byte[] bytes(MultipartFile file) {
		if (file == null || file.isEmpty()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "附件是空的。");
		}
		try {
			return file.getBytes();
		}
		catch (java.io.IOException exception) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "附件读不出来。");
		}
	}

	public record CreateTask(String title, String kind, java.util.Map<String, String> fields,
			java.util.List<String> attachments, Boolean delegate) {
	}

	public record UploadedTaskFile(String name, String markdown) {
	}

	public record CreatedTask(String code, String url) {
	}

	public record StatusRequest(String status, String releaseOn, java.util.List<String> owners) {
	}

	public record StatusResponse(String status, String stage, String releaseOn) {
	}

	public record OwnersRequest(java.util.List<String> owners) {
	}

	public record OwnersResponse(java.util.List<String> owners) {
	}

	public record ReleaseRequest(String releaseOn) {
	}

	public record ReleaseResponse(String releaseOn) {
	}

	public record DebugEnvRequest(String url) {
	}

	public record DebugEnvResponse(String url) {
	}

}
