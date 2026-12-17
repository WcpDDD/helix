package dev.helix.worker;

import java.net.URI;
import java.util.List;
import java.util.Optional;

import dev.helix.auth.GitlabSessionCredential;
import dev.helix.board.BoardFile;
import dev.helix.board.ProjectEntity;
import dev.helix.board.ProjectRepository;
import dev.helix.board.WorkspaceBoard;
import dev.helix.gitlab.GitlabComment;
import dev.helix.gitlab.GitlabIssueClient;
import dev.helix.worker.WorkerRegistry.CallableWorker;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkerIssueReadTest {

	@Test
	void theWorkerReadsTheIssueInsteadOfReceivingIt() {
		WorkerRegistry registry = mock(WorkerRegistry.class);
		AgentSessionRepository sessions = mock(AgentSessionRepository.class);
		ProjectRepository projects = mock(ProjectRepository.class);
		GitlabIssueClient gitlab = mock(GitlabIssueClient.class);
		GitlabSessionCredential credential = mock(GitlabSessionCredential.class);
		ProjectEntity project = new ProjectEntity("轻流", "hackers.oalite.com", "qingflow-develop", "qingflow-workspace");
		when(registry.live("worker-local"))
				.thenReturn(Optional.of(new CallableWorker("worker-local", "本机", URI.create("http://127.0.0.1:8091"))));
		when(sessions.findByWorkerIdAndIssueNumber("worker-local", 232))
				.thenReturn(List.of(new AgentSessionEntity(3L, 232, "manager", "worker-local")));
		when(projects.findById(3L)).thenReturn(Optional.of(project));
		when(credential.current()).thenReturn("tok");
		when(gitlab.detail("tok", "hackers.oalite.com", "qingflow-develop", "qingflow-workspace", 232))
				.thenReturn(new GitlabIssueClient.IssueDetail(
						"目标：核对托管流程 MR https://hackers.oalite.com/root/pc-fe/-/merge_requests/23392",
						List.of("ai/managed", "status/proposal")));
		when(gitlab.comments("tok", "hackers.oalite.com", "qingflow-develop", "qingflow-workspace", 232))
				.thenReturn(List.of(new GitlabComment(11, "人", "2026-10-21T00:00:00Z", "打回：背景不清楚")));
		when(gitlab.mergeRequest("tok", "hackers.oalite.com", "root", "pc-fe", 23392))
				.thenReturn(new GitlabIssueClient.MrDetail(23392, "精简建区字段", "opened",
						"feat/oauth2-workspace-simplify-fields", "5a796df98b", "success", 6,
						List.of("a.ts", "b.ts")));
		WorkerIssueRead read = new WorkerIssueRead(registry, sessions, projects, gitlab, credential,
				mock(WorkspaceBoard.class), mock(WorkerConversationClient.class));

		String body = read.read("worker-local", 232);

		assertThat(body).contains("目标：核对托管流程").contains("\"id\":11").contains("打回：背景不清楚")
				.contains("\"debugEnv\":\"\"")
				.contains("ai/managed").contains("status/proposal")
				.contains("root/pc-fe").contains("\"state\":\"opened\"")
				.contains("feat/oauth2-workspace-simplify-fields").contains("5a796df98b")
				.contains("\"changes\":6").contains("a.ts");
	}

	@Test
	void unmanageRemovesOnlyTheManagedLabel() {
		WorkerRegistry registry = mock(WorkerRegistry.class);
		AgentSessionRepository sessions = mock(AgentSessionRepository.class);
		ProjectRepository projects = mock(ProjectRepository.class);
		GitlabIssueClient gitlab = mock(GitlabIssueClient.class);
		GitlabSessionCredential credential = mock(GitlabSessionCredential.class);
		ProjectEntity project = new ProjectEntity("轻流", "hackers.oalite.com", "qingflow-develop", "qingflow-workspace");
		when(registry.live("worker-local"))
				.thenReturn(Optional.of(new CallableWorker("worker-local", "本机", URI.create("http://127.0.0.1:8091"))));
		when(sessions.findByWorkerIdAndIssueNumber("worker-local", 232))
				.thenReturn(List.of(new AgentSessionEntity(3L, 232, "manager", "worker-local")));
		when(projects.findById(3L)).thenReturn(Optional.of(project));
		when(credential.current()).thenReturn("tok");
		WorkerIssueRead read = new WorkerIssueRead(registry, sessions, projects, gitlab, credential,
				mock(WorkspaceBoard.class), mock(WorkerConversationClient.class));

		read.unmanage("worker-local", 232);

		verify(gitlab).removeLabel("tok", "hackers.oalite.com", "qingflow-develop", "qingflow-workspace", 232, "ai/managed");
	}

	@Test
	void hitlAddsOnlyTheHumanLabel() {
		WorkerRegistry registry = mock(WorkerRegistry.class);
		AgentSessionRepository sessions = mock(AgentSessionRepository.class);
		ProjectRepository projects = mock(ProjectRepository.class);
		GitlabIssueClient gitlab = mock(GitlabIssueClient.class);
		GitlabSessionCredential credential = mock(GitlabSessionCredential.class);
		ProjectEntity project = new ProjectEntity("轻流", "hackers.oalite.com", "qingflow-develop", "qingflow-workspace");
		when(registry.live("worker-local"))
				.thenReturn(Optional.of(new CallableWorker("worker-local", "本机", URI.create("http://127.0.0.1:8091"))));
		when(sessions.findByWorkerIdAndIssueNumber("worker-local", 232))
				.thenReturn(List.of(new AgentSessionEntity(3L, 232, "manager", "worker-local")));
		when(projects.findById(3L)).thenReturn(Optional.of(project));
		when(credential.current()).thenReturn("tok");
		WorkerIssueRead read = new WorkerIssueRead(registry, sessions, projects, gitlab, credential,
				mock(WorkspaceBoard.class), mock(WorkerConversationClient.class));

		read.hitl("worker-local", 232);

		verify(gitlab).addLabel("tok", "hackers.oalite.com", "qingflow-develop", "qingflow-workspace", 232, "ai/hitl");
	}

	@Test
	void aCommentIsPostedOntoTheIssue() {
		WorkerRegistry registry = mock(WorkerRegistry.class);
		AgentSessionRepository sessions = mock(AgentSessionRepository.class);
		ProjectRepository projects = mock(ProjectRepository.class);
		GitlabIssueClient gitlab = mock(GitlabIssueClient.class);
		GitlabSessionCredential credential = mock(GitlabSessionCredential.class);
		ProjectEntity project = new ProjectEntity("轻流", "hackers.oalite.com", "qingflow-develop", "qingflow-workspace");
		when(registry.live("worker-local"))
				.thenReturn(Optional.of(new CallableWorker("worker-local", "本机", URI.create("http://127.0.0.1:8091"))));
		when(sessions.findByWorkerIdAndIssueNumber("worker-local", 232))
				.thenReturn(List.of(new AgentSessionEntity(3L, 232, "manager", "worker-local")));
		when(projects.findById(3L)).thenReturn(Optional.of(project));
		when(credential.current()).thenReturn("tok");
		when(gitlab.comment("tok", "hackers.oalite.com", "qingflow-develop", "qingflow-workspace", 232, "工作记录：写完了"))
				.thenReturn(new GitlabComment(12, "人", "2026-10-27T00:00:00Z", "工作记录：写完了"));
		WorkerIssueRead read = new WorkerIssueRead(registry, sessions, projects, gitlab, credential,
				mock(WorkspaceBoard.class), mock(WorkerConversationClient.class));

		String body = read.comment("worker-local", 232, "工作记录：写完了");

		assertThat(body).contains("\"id\":12").contains("工作记录：写完了");
	}

	@Test
	void aCommentMentionsTheOwner() {
		assertThat(WorkerIssueRead.mention("工作记录：写完了", "chenxinpei"))
				.isEqualTo("@chenxinpei\n\n工作记录：写完了");
		assertThat(WorkerIssueRead.mention("@chenxinpei 已看过", "chenxinpei")).isEqualTo("@chenxinpei 已看过");
		assertThat(WorkerIssueRead.mention("写给 @chenxinpei2", "chenxinpei"))
				.isEqualTo("@chenxinpei\n\n写给 @chenxinpei2");
		assertThat(WorkerIssueRead.mention("工作记录：写完了", "")).isEqualTo("工作记录：写完了");
		assertThat(WorkerIssueRead.mention("工作记录：写完了", List.of("chenxinpei", "shitianpei")))
				.isEqualTo("@chenxinpei @shitianpei\n\n工作记录：写完了");
		assertThat(WorkerIssueRead.mention("@shitianpei 已看过", List.of("shitianpei", "chenxinpei")))
				.isEqualTo("@chenxinpei\n\n@shitianpei 已看过");
	}

	@Test
	void postingACommentMentionsOwnersFromTheRemoteBoard() {
		WorkerRegistry registry = mock(WorkerRegistry.class);
		AgentSessionRepository sessions = mock(AgentSessionRepository.class);
		ProjectRepository projects = mock(ProjectRepository.class);
		GitlabIssueClient gitlab = mock(GitlabIssueClient.class);
		GitlabSessionCredential credential = mock(GitlabSessionCredential.class);
		WorkspaceBoard boards = mock(WorkspaceBoard.class);
		ProjectEntity project = mock(ProjectEntity.class);
		when(project.getGitHost()).thenReturn("hackers.oalite.com");
		when(project.getGitOwner()).thenReturn("qingflow-develop");
		when(project.getGitRepo()).thenReturn("qingflow-workspace");
		when(registry.live("worker-local"))
				.thenReturn(Optional.of(new CallableWorker("worker-local", "本机", URI.create("http://127.0.0.1:8091"))));
		when(sessions.findByWorkerIdAndIssueNumber("worker-local", 233))
				.thenReturn(List.of(new AgentSessionEntity(3L, 233, "developer", "worker-local")));
		when(projects.findById(3L)).thenReturn(Optional.of(project));
		when(credential.current()).thenReturn("tok");
		when(boards.structure(project, "tok")).thenReturn(BoardFile.parse("""
				version: 1
				tasks:
				  - main: 232
				    children: [233]
				    owners:
				      - shitianpei
				"""));
		when(gitlab.comment("tok", "hackers.oalite.com", "qingflow-develop", "qingflow-workspace", 233,
				"@shitianpei\n\n工作记录：写完了"))
				.thenReturn(new GitlabComment(13, "人", "2026-10-27T00:00:00Z", "@shitianpei\n\n工作记录：写完了"));
		WorkerIssueRead read = new WorkerIssueRead(registry, sessions, projects, gitlab, credential, boards,
				mock(WorkerConversationClient.class));

		String body = read.comment("worker-local", 233, "工作记录：写完了");

		assertThat(body).contains("@shitianpei");
	}

	@Test
	void aDispatchWritesANoteBeforeTheRoleStarts() {
		WorkerRegistry registry = mock(WorkerRegistry.class);
		AgentSessionRepository sessions = mock(AgentSessionRepository.class);
		ProjectRepository projects = mock(ProjectRepository.class);
		GitlabIssueClient gitlab = mock(GitlabIssueClient.class);
		GitlabSessionCredential credential = mock(GitlabSessionCredential.class);
		WorkspaceBoard boards = mock(WorkspaceBoard.class);
		ProjectEntity project = new ProjectEntity("轻流", "hackers.oalite.com", "qingflow-develop", "qingflow-workspace");
		String note = WorkerIssueRead.assignmentNote("developer", "修复模型空白");
		when(registry.live("worker-local"))
				.thenReturn(Optional.of(new CallableWorker("worker-local", "本机", URI.create("http://127.0.0.1:8091"))));
		when(sessions.findByWorkerIdAndIssueNumber("worker-local", 264))
				.thenReturn(List.of(new AgentSessionEntity(3L, 264, "manager", "worker-local")));
		when(projects.findById(3L)).thenReturn(Optional.of(project));
		when(credential.current()).thenReturn("tok");
		when(gitlab.comment("tok", "hackers.oalite.com", "qingflow-develop", "qingflow-workspace", 264, note))
				.thenReturn(new GitlabComment(188300, "helix", "2026-12-09T08:00:00Z", note));
		WorkerIssueRead read = new WorkerIssueRead(registry, sessions, projects, gitlab, credential, boards,
				mock(WorkerConversationClient.class));

		String body = read.assignment("worker-local", 264, "developer", "修复模型空白");

		assertThat(note).startsWith("派单\n派给：developer\n这一件：\n修复模型空白\n")
				.contains("这条是派单，不是工作记录")
				.doesNotContain("工作记录：")
				.doesNotContain("希望处理的问题");
		assertThat(body).contains("\"id\":188300");
		verify(boards, org.mockito.Mockito.never()).structure(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
	}

}
