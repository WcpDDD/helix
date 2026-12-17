package dev.helix.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import dev.helix.auth.AuthController;
import dev.helix.auth.GitlabUser;
import dev.helix.board.CurrentProject;
import dev.helix.board.ProjectEntity;
import dev.helix.duty.DutyRunner;
import dev.helix.duty.DutyService;
import dev.helix.duty.DutyService.DutyDraft;
import dev.helix.duty.DutyService.DutyView;
import dev.helix.duty.DutyService.RunView;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpSession;

@RestController
@RequestMapping("/api/duties")
public class DutyController {

	private final DutyService duties;

	private final DutyRunner runner;

	private final CurrentProject currentProject;

	public DutyController(DutyService duties, DutyRunner runner, CurrentProject currentProject) {
		this.duties = duties;
		this.runner = runner;
		this.currentProject = currentProject;
	}

	@GetMapping
	public List<DutyView> list(HttpSession session) {
		requireUser(session);
		return duties.list(currentProject.resolve(session));
	}

	@PostMapping
	public DutyView create(@RequestBody DutyDraft draft, HttpSession session) {
		requireUser(session);
		return duties.create(currentProject.resolve(session), draft);
	}

	@PutMapping("/{id}")
	public DutyView update(@PathVariable long id, @RequestBody DutyDraft draft, HttpSession session) {
		requireUser(session);
		return duties.update(currentProject.resolve(session), id, draft);
	}

	@DeleteMapping("/{id}")
	public void delete(@PathVariable long id, HttpSession session) {
		requireUser(session);
		duties.delete(currentProject.resolve(session), id);
	}

	@GetMapping("/{id}/runs")
	public List<RunView> runs(@PathVariable long id, HttpSession session) {
		requireUser(session);
		return duties.runs(currentProject.resolve(session), id);
	}

	@PostMapping("/{id}/run")
	public void run(@PathVariable long id, HttpSession session) {
		requireUser(session);
		ProjectEntity project = currentProject.resolve(session);
		var duty = duties.required(id);
		if (duty.getProjectId() != project.getId()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "没有这个定时任务。");
		}
		runner.fire(duty, Instant.now(), false);
	}

	@ExceptionHandler(ResponseStatusException.class)
	ResponseEntity<Map<String, String>> failed(ResponseStatusException exception) {
		String message = exception.getReason();
		if (message == null || message.isBlank()) {
			message = "请求没有通过。";
		}
		return ResponseEntity.status(exception.getStatusCode()).body(Map.of("message", message));
	}

	private static GitlabUser requireUser(HttpSession session) {
		if (session == null || !(session.getAttribute(AuthController.SESSION_USER) instanceof GitlabUser user)) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
		}
		return user;
	}

}
