package dev.helix.board;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import dev.helix.worker.AgentSessionEntity;
import dev.helix.worker.AgentSessionRepository;
import dev.helix.worker.WorkerConversationClient;
import dev.helix.worker.WorkerConversationClient.Exchange;
import dev.helix.worker.WorkerRegistry;
import dev.helix.worker.WorkerRegistry.CallableWorker;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CodeDeskService {

	private final AgentSessionRepository sessions;

	private final WorkerRegistry registry;

	private final WorkerConversationClient workers;

	private final JsonMapper json = new JsonMapper();

	public CodeDeskService(AgentSessionRepository sessions, WorkerRegistry registry, WorkerConversationClient workers) {
		this.sessions = sessions;
		this.registry = registry;
		this.workers = workers;
	}

	public String open(long projectId, int number) {
		if (number <= 0) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "issue 编号不对。");
		}
		List<AgentSessionEntity> bound = sessions.findByProjectIdAndIssueNumberOrderByAgentIdAsc(projectId, number);
		if (bound.isEmpty()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "这张 issue 还没有工作区。");
		}
		Set<String> seen = new LinkedHashSet<>();
		CallableWorker worker = null;
		for (AgentSessionEntity session : bound) {
			if (!seen.add(session.getWorkerId())) {
				continue;
			}
			worker = registry.live(session.getWorkerId()).orElse(null);
			if (worker != null) {
				break;
			}
		}
		if (worker == null) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "还没有存活的 worker。");
		}
		Exchange exchange = workers.post(worker.address(), "/sessions/" + number + "/code",
				"{\"base\":\"/code/" + number + "\"}");
		if (exchange.status() == 404) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, detail(exchange.body(), "这张 issue 还没有工作区。"));
		}
		if (exchange.status() != 200) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, detail(exchange.body(), "在线编辑器没有打开。"));
		}
		try {
			JsonNode node = json.readTree(exchange.body() == null ? "" : exchange.body());
			String token = node.path("token").asString("");
			if (token.isBlank()) {
				throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "在线编辑器没有打开。");
			}
			return token;
		}
		catch (ResponseStatusException exception) {
			throw exception;
		}
		catch (RuntimeException exception) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "在线编辑器没有打开。");
		}
	}

	public static String cookie(int number, String token) {
		return "helix-code=" + token + "; Path=/code/" + number + "; HttpOnly; SameSite=Lax";
	}

	private static String detail(String body, String fallback) {
		if (body == null || body.isBlank()) {
			return fallback;
		}
		int key = body.indexOf("\"detail\"");
		int quote = body.indexOf('"', body.indexOf(':', key) + 1);
		int end = body.indexOf('"', quote + 1);
		if (key < 0 || quote < 0 || end < 0) {
			return fallback;
		}
		String text = body.substring(quote + 1, end);
		return text.isBlank() ? fallback : text;
	}

}
