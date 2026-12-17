package dev.helix.api;

import java.io.IOException;
import java.util.Map;

import dev.helix.agentkit.AgentRuns;
import dev.helix.agentkit.MainAsks;
import dev.helix.mcp.McpController;
import dev.helix.mcp.McpIntake;
import dev.helix.mcp.McpIntake.CreatedProposal;
import dev.helix.mcp.McpIntake.HitlAnswer;
import dev.helix.mcp.McpIntake.HitlView;
import dev.helix.mcp.McpIntake.IssuePage;
import dev.helix.mcp.McpIntake.ScheduledGoal;
import dev.helix.mcp.McpProperties;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpServletResponse;

@RestController
public class OpenController {

	private final McpIntake intake;

	private final McpProperties tokens;

	private final MainAsks main;

	public OpenController(McpIntake intake, McpProperties tokens, MainAsks main) {
		this.intake = intake;
		this.tokens = tokens;
		this.main = main;
	}

	@GetMapping("/api/open/issues")
	public IssuePage issues(@RequestHeader(value = "Authorization", required = false) String authorization,
			@RequestParam(required = false) String state, @RequestParam(required = false) Integer limit) {
		permit(authorization);
		return intake.issuePage(state, limit);
	}

	@PostMapping("/api/open/issues/{issue}/goal")
	public ScheduledGoal goal(@RequestHeader(value = "Authorization", required = false) String authorization,
			@PathVariable int issue, @RequestBody(required = false) GoalRequest request) {
		permit(authorization);
		return intake.scheduled(issue, request == null ? "" : request.goal());
	}

	@GetMapping("/api/open/issues/{issue}/hitl")
	public HitlView hitl(@RequestHeader(value = "Authorization", required = false) String authorization,
			@PathVariable int issue) {
		permit(authorization);
		return intake.hitlView(issue);
	}

	@PostMapping("/api/open/issues/{issue}/hitl")
	public HitlAnswer reply(@RequestHeader(value = "Authorization", required = false) String authorization,
			@PathVariable int issue, @RequestBody(required = false) ReplyRequest request) {
		permit(authorization);
		return intake.hitlAnswer(issue, request == null ? "" : request.reply());
	}

	@PostMapping("/api/open/agent")
	public AgentRuns.AskView ask(@RequestHeader(value = "Authorization", required = false) String authorization,
			@RequestBody(required = false) AskRequest request) {
		permit(authorization);
		return main.ask(request == null ? "" : request.text());
	}

	@GetMapping("/api/open/agent/{id}")
	public AgentRuns.AskView agent(@RequestHeader(value = "Authorization", required = false) String authorization,
			@PathVariable String id) {
		permit(authorization);
		return main.status(id);
	}

	@GetMapping(value = "/api/open/agent/{id}/stream", produces = "text/event-stream")
	public void agentStream(@RequestHeader(value = "Authorization", required = false) String authorization,
			@PathVariable String id, HttpServletResponse response) throws IOException {
		permit(authorization);
		response.setCharacterEncoding("UTF-8");
		response.setContentType("text/event-stream");
		main.stream(id, response.getOutputStream());
	}

	@PostMapping("/api/open/proposals")
	public CreatedProposal proposal(@RequestHeader(value = "Authorization", required = false) String authorization,
			@RequestBody(required = false) ProposalRequest request) {
		permit(authorization);
		ProposalRequest body = request == null ? new ProposalRequest(null, null, null) : request;
		try {
			return intake.proposal(body.kind(), body.title(), body.fields(), "openapi");
		}
		catch (IllegalArgumentException exception) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage());
		}
	}

	private void permit(String authorization) {
		if (!tokens.configured() || !McpController.bearerMatches(tokens.bearer(), authorization)) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
		}
	}

	public record AskRequest(String text) {
	}

	public record GoalRequest(String goal) {
	}

	public record ReplyRequest(String reply) {
	}

	public record ProposalRequest(String kind, String title, Map<String, String> fields) {
	}

}
