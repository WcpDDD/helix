package dev.helix.api;

import dev.helix.auth.AuthController;
import dev.helix.auth.GitlabSessionToken;
import dev.helix.auth.GitlabUser;
import dev.helix.board.CurrentProject;
import dev.helix.board.ProjectAccess;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpSession;

import tools.jackson.databind.JsonNode;

@RestController
public class DocsController {

	private final ApiCatalog catalog;

	private final SkillPackage skills;

	private final CurrentProject currentProject;

	private final GitlabSessionToken tokens;

	private final ProjectAccess access;

	public DocsController(ApiCatalog catalog, SkillPackage skills, CurrentProject currentProject,
			GitlabSessionToken tokens, ProjectAccess access) {
		this.catalog = catalog;
		this.skills = skills;
		this.currentProject = currentProject;
		this.tokens = tokens;
		this.access = access;
	}

	@GetMapping("/api/docs")
	public ApiCatalog.Document docs(HttpSession session) {
		permit(session);
		return catalog.document();
	}

	@GetMapping(value = "/api/openapi", produces = MediaType.APPLICATION_JSON_VALUE)
	public JsonNode openapi(HttpSession session) {
		permit(session);
		return catalog.openapi();
	}

	@GetMapping(value = "/api/docs/skill.zip", produces = "application/zip")
	public ResponseEntity<byte[]> skillZip(HttpSession session) {
		permit(session);
		byte[] body;
		try {
			body = skills.zip(catalog.openapi());
		}
		catch (IllegalArgumentException exception) {
			throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, exception.getMessage());
		}
		return ResponseEntity.ok()
			.header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"helix-openapi.zip\"")
			.contentType(MediaType.parseMediaType("application/zip"))
			.body(body);
	}

	private void permit(HttpSession session) {
		access.requireMaintainer(tokens.require(session), currentProject.resolve(session), user(session),
				"只有维护者可以看接口文档。");
	}

	private static GitlabUser user(HttpSession session) {
		if (session == null || !(session.getAttribute(AuthController.SESSION_USER) instanceof GitlabUser user)) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
		}
		return user;
	}

}
