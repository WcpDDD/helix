package dev.helix.api;

import java.util.List;
import java.util.Map;

import dev.helix.auth.AuthController;
import dev.helix.auth.GitlabUser;
import dev.helix.output.OutputChannels;
import dev.helix.output.OutputChannels.ChannelView;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpSession;

@RestController
@RequestMapping("/api/output-channels")
public class OutputChannelController {

	private final OutputChannels channels;

	public OutputChannelController(OutputChannels channels) {
		this.channels = channels;
	}

	@GetMapping
	public List<ChannelView> list(HttpSession session) {
		requireUser(session);
		return channels.describe();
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
