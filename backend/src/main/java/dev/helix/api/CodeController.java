package dev.helix.api;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import dev.helix.auth.GitlabSessionToken;
import dev.helix.board.CodeDeskService;
import dev.helix.board.CurrentProject;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpSession;

@RestController
@RequestMapping("/api")
public class CodeController {

	private final CurrentProject currentProject;

	private final GitlabSessionToken tokens;

	private final CodeDeskService desks;

	public CodeController(CurrentProject currentProject, GitlabSessionToken tokens, CodeDeskService desks) {
		this.currentProject = currentProject;
		this.tokens = tokens;
		this.desks = desks;
	}

	@GetMapping("/tasks/{code}/code")
	public ResponseEntity<Void> open(@PathVariable int code, HttpSession session) {
		tokens.require(session);
		String token;
		try {
			token = desks.open(currentProject.resolve(session).getId(), code);
		}
		catch (ResponseStatusException exception) {
			String reason = exception.getReason();
			String message = reason == null || reason.isBlank() ? "在线编辑器没有打开。" : reason;
			return ResponseEntity.status(HttpStatus.FOUND)
					.location(URI.create("/tasks/" + code + "?codeError="
							+ URLEncoder.encode(message, StandardCharsets.UTF_8)))
					.build();
		}
		return ResponseEntity.status(HttpStatus.FOUND)
				.header(HttpHeaders.SET_COOKIE, CodeDeskService.cookie(code, token))
				.location(URI.create("/code/" + code + "/"))
				.build();
	}

}
