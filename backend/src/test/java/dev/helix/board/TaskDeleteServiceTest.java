package dev.helix.board;

import java.util.List;

import dev.helix.gitlab.GitlabIssueClient;
import dev.helix.gitlab.GitlabIssueException;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TaskDeleteServiceTest {

	@Test
	void deletingATaskRemovesItsIssuesTheBoardAndTheReleaseDate() {
		GitlabIssueClient gitlab = mock(GitlabIssueClient.class);
		WorkspaceBoard boards = mock(WorkspaceBoard.class);
		ReleasePlanStore releases = mock(ReleasePlanStore.class);
		IssueListCache lists = mock(IssueListCache.class);
		ProjectEntity project = mock(ProjectEntity.class);
		when(project.getId()).thenReturn(3L);
		when(project.getGitHost()).thenReturn("gitlab.example");
		when(project.getGitOwner()).thenReturn("qingflow-develop");
		when(project.getGitRepo()).thenReturn("qingflow-workspace");
		when(boards.structure(project, "user")).thenReturn(BoardFile.parse("""
				version: 1
				tasks:
				  - main: 21
				    children:
				      - 22
				      - 36
				"""));
		when(boards.serverActor()).thenReturn("server");
		TaskDeleteService service = new TaskDeleteService(gitlab, boards, releases, lists);

		service.delete("user", project, 21, "chen");

		verify(gitlab).deleteIssue("user", "gitlab.example", "qingflow-develop", "qingflow-workspace", 22);
		verify(gitlab).deleteIssue("user", "gitlab.example", "qingflow-develop", "qingflow-workspace", 36);
		verify(gitlab).deleteIssue("user", "gitlab.example", "qingflow-develop", "qingflow-workspace", 21);
		verify(boards).forget(project, 21, "chen");
		verify(releases).forget(project, List.of(22, 36, 21), "chen");
		verify(lists).drop(3L, List.of(22, 36, 21));
	}

	@Test
	void aMaintainerTokenThatGitlabRefusesFallsBackToTheServerToken() {
		GitlabIssueClient gitlab = mock(GitlabIssueClient.class);
		WorkspaceBoard boards = mock(WorkspaceBoard.class);
		ProjectEntity project = mock(ProjectEntity.class);
		when(project.getId()).thenReturn(3L);
		when(project.getGitHost()).thenReturn("gitlab.example");
		when(project.getGitOwner()).thenReturn("qingflow-develop");
		when(project.getGitRepo()).thenReturn("qingflow-workspace");
		when(boards.structure(project, "user")).thenReturn(BoardFile.parse("""
				version: 1
				tasks:
				  - main: 21
				"""));
		when(boards.serverActor()).thenReturn("server");
		doThrow(new GitlabIssueException(403)).when(gitlab)
				.deleteIssue("user", "gitlab.example", "qingflow-develop", "qingflow-workspace", 21);
		TaskDeleteService service = new TaskDeleteService(gitlab, boards, mock(ReleasePlanStore.class),
				mock(IssueListCache.class));

		service.delete("user", project, 21, "chen");

		verify(gitlab).deleteIssue("server", "gitlab.example", "qingflow-develop", "qingflow-workspace", 21);
	}

	@Test
	void anExpiredTokenDoesNotUseTheServerToken() {
		GitlabIssueClient gitlab = mock(GitlabIssueClient.class);
		WorkspaceBoard boards = mock(WorkspaceBoard.class);
		ProjectEntity project = mock(ProjectEntity.class);
		when(project.getGitHost()).thenReturn("gitlab.example");
		when(project.getGitOwner()).thenReturn("qingflow-develop");
		when(project.getGitRepo()).thenReturn("qingflow-workspace");
		when(boards.structure(project, "user")).thenReturn(BoardFile.empty());
		when(boards.serverActor()).thenReturn("server");
		doThrow(new GitlabIssueException(401)).when(gitlab)
				.deleteIssue("user", "gitlab.example", "qingflow-develop", "qingflow-workspace", 21);
		TaskDeleteService service = new TaskDeleteService(gitlab, boards, mock(ReleasePlanStore.class),
				mock(IssueListCache.class));

		assertThatThrownBy(() -> service.delete("user", project, 21, "chen"))
				.isInstanceOf(ResponseStatusException.class);
		verify(gitlab).deleteIssue("user", "gitlab.example", "qingflow-develop", "qingflow-workspace", 21);
	}

	@Test
	void aChildIssueIsNotATask() {
		WorkspaceBoard boards = mock(WorkspaceBoard.class);
		ProjectEntity project = mock(ProjectEntity.class);
		when(boards.structure(project, "user")).thenReturn(BoardFile.parse("""
				version: 1
				tasks:
				  - main: 21
				    children:
				      - 22
				"""));
		TaskDeleteService service = new TaskDeleteService(mock(GitlabIssueClient.class), boards,
				mock(ReleasePlanStore.class), mock(IssueListCache.class));

		assertThatThrownBy(() -> service.delete("user", project, 22, "chen"))
				.isInstanceOf(ResponseStatusException.class);
	}

}
