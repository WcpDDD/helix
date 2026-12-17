package dev.helix.worker;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import dev.helix.auth.GitlabGitEnv;
import dev.helix.auth.LdapAccountService;
import dev.helix.board.AgentAudience;
import dev.helix.board.AgentEntity;
import dev.helix.board.AgentRepository;
import dev.helix.board.BoardFile;
import dev.helix.board.WorkspaceBoard;
import dev.helix.agentkit.HomeObjectStore;
import dev.helix.worker.WorkerRegistry.CallableWorker;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentSessionDispatchTest {

	@Test
	void dispatchWritesTheNoteBeforeTheAgentHearsTheTask() {
		Harness harness = Harness.open();

		harness.service.dispatch("worker-local", 264, "developer", "{\"text\":\"修复模型空白\"}");

		var order = inOrder(harness.issues, harness.conversations);
		order.verify(harness.issues).assignment("worker-local", 264, "developer", "修复模型空白");
		order.verify(harness.conversations).post(eq(URI.create("http://127.0.0.1:8091")),
				eq("/sessions/264/messages?agent=developer"), anyString());
		verify(harness.conversations, never()).post(eq(URI.create("http://127.0.0.1:8091")),
				eq("/sessions/264/work-sessions?agent=developer"), anyString());
	}

	@Test
	void aFinishedRecordOpensANewSessionBeforeTheTask() {
		Harness harness = Harness.open();
		when(harness.conversations.post(eq(URI.create("http://127.0.0.1:8091")),
				eq("/sessions/264/work-sessions?agent=developer"), eq("{}")))
				.thenReturn(new WorkerConversationClient.Exchange(200, "{\"id\":\"s2\"}"));

		harness.service.dispatch("worker-local", 264, "developer", "{\"text\":\"修复模型空白\",\"newSession\":true}");

		var order = inOrder(harness.issues, harness.conversations);
		order.verify(harness.issues).assignment("worker-local", 264, "developer", "修复模型空白");
		order.verify(harness.conversations).post(eq(URI.create("http://127.0.0.1:8091")),
				eq("/sessions/264/work-sessions?agent=developer"), eq("{}"));
		order.verify(harness.conversations).post(eq(URI.create("http://127.0.0.1:8091")),
				eq("/sessions/264/messages?agent=developer"), anyString());
	}

	@Test
	void aMissingNoteStopsTheDispatch() {
		Harness harness = Harness.open();
		when(harness.issues.assignment("worker-local", 264, "developer", "修复模型空白"))
				.thenThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "派单评论没有写上。"));

		assertThatThrownBy(() -> harness.service.dispatch("worker-local", 264, "developer", "{\"text\":\"修复模型空白\"}"))
				.isInstanceOf(ResponseStatusException.class)
				.hasMessageContaining("派单评论没有写上。");

		verify(harness.conversations, never()).post(org.mockito.ArgumentMatchers.any(), anyString(), anyString());
	}

	private static final class Harness {
		private final WorkerIssueRead issues;
		private final WorkerConversationClient conversations;
		private final AgentSessionService service;

		private Harness(WorkerIssueRead issues, WorkerConversationClient conversations, AgentSessionService service) {
			this.issues = issues;
			this.conversations = conversations;
			this.service = service;
		}

		private static Harness open() {
			AgentSessionRepository sessions = mock(AgentSessionRepository.class);
			WorkerRegistry registry = mock(WorkerRegistry.class);
			WorkerConversationClient conversations = mock(WorkerConversationClient.class);
			AgentRepository definitions = mock(AgentRepository.class);
			LdapAccountService ldap = mock(LdapAccountService.class);
			GitlabGitEnv git = mock(GitlabGitEnv.class);
			WorkspaceBoard boards = mock(WorkspaceBoard.class);
			WorkerIssueRead issues = mock(WorkerIssueRead.class);
			AgentEntity agent = new AgentEntity(null, "developer", "你是开发。");
			agent.retag("developer");
			when(registry.live("worker-local"))
					.thenReturn(Optional.of(new CallableWorker("worker-local", "本机", URI.create("http://127.0.0.1:8091"))));
			when(sessions.findByWorkerIdAndIssueNumber("worker-local", 264))
					.thenReturn(List.of(new AgentSessionEntity(3L, 264, "manager", "worker-local")));
			when(definitions.findWithSkillsByName(3L, "developer")).thenReturn(Optional.of(agent));
			when(sessions.findByProjectIdAndIssueNumberAndAgentName(3L, 264, "developer"))
					.thenReturn(Optional.of(new AgentSessionEntity(3L, 264, "developer", "worker-local")));
			when(ldap.env()).thenReturn(Map.of());
			when(git.current()).thenReturn(Map.of());
			BoardFile board = mock(BoardFile.class);
			when(boards.current(3L)).thenReturn(board);
			when(board.debugEnvOf(264)).thenReturn("https://example.dev");
			when(conversations.post(eq(URI.create("http://127.0.0.1:8091")), eq("/sessions/264/messages?agent=developer"),
					anyString())).thenReturn(new WorkerConversationClient.Exchange(200, "{\"ok\":true}"));
			AgentSessionService service = new AgentSessionService(sessions, registry, mock(WorkerSessionClient.class),
					conversations, mock(SubtaskScheduler.class), definitions, mock(AgentAudience.class), ldap, git, boards,
					mock(HomeObjectStore.class), issues);
			return new Harness(issues, conversations, service);
		}
	}

}
