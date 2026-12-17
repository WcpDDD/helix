package dev.helix.board;

import java.util.List;
import java.util.Optional;

import dev.helix.gitlab.GitlabIssueClient;
import dev.helix.gitlab.GitlabIssueClient.IssueDetail;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpStatus.NOT_FOUND;

import org.springframework.web.server.ResponseStatusException;

class TaskShipTest {

	@Test
	void aMaintainerCanMarkAnyTaskShippedWithoutAReleaseDate() {
		GitlabIssueClient gitlab = mock(GitlabIssueClient.class);
		WorkspaceBoard boards = mock(WorkspaceBoard.class);
		ReleasePlanStore releases = mock(ReleasePlanStore.class);
		SpecArchive specs = mock(SpecArchive.class);
		IssueRepository issues = mock(IssueRepository.class);
		ProjectRepository projects = mock(ProjectRepository.class);
		ProjectEntity project = mock(ProjectEntity.class);
		when(project.getGitHost()).thenReturn("gitlab.example");
		when(project.getGitOwner()).thenReturn("qingflow-develop");
		when(project.getGitRepo()).thenReturn("qingflow-workspace");
		when(projects.findById(3L)).thenReturn(Optional.of(project));
		when(boards.current(3L)).thenReturn(BoardFile.empty());
		when(gitlab.detail("tok", "gitlab.example", "qingflow-develop", "qingflow-workspace", 21))
				.thenReturn(new IssueDetail("还在做", List.of("status/in-progress")));
		when(issues.findInProject(3L, 21)).thenReturn(Optional.empty());
		TaskStatusService service = new TaskStatusService(issues, projects, gitlab, boards, releases,
				mock(IssueListCache.class), specs);

		TaskStatusService.Transition result = service.markShipped("tok", 3L, 21);

		assertThat(result.status()).isEqualTo("已上线");
		assertThat(result.stage()).isEqualTo("上线");
		assertThat(result.releaseOn()).isNull();
		verify(gitlab).writeStatus(eq("tok"), eq("gitlab.example"), eq("qingflow-develop"), eq("qingflow-workspace"),
				eq(21), contains("状态：已上线"), isNull(), eq(List.of("status/in-progress")), eq(true));
		verifyNoInteractions(releases, specs);
	}

	@Test
	void aChildIssueCannotBeMarkedShipped() {
		WorkspaceBoard boards = mock(WorkspaceBoard.class);
		when(boards.current(3L)).thenReturn(BoardFile.parse("""
				version: 1
				tasks:
				  - main: 21
				    children:
				      - 22
				"""));
		TaskStatusService service = new TaskStatusService(mock(IssueRepository.class), mock(ProjectRepository.class),
				mock(GitlabIssueClient.class), boards, mock(ReleasePlanStore.class), mock(IssueListCache.class),
				mock(SpecArchive.class));

		assertThatThrownBy(() -> service.markShipped("tok", 3L, 22)).isInstanceOf(ResponseStatusException.class)
				.extracting(error -> ((ResponseStatusException) error).getStatusCode()).isEqualTo(NOT_FOUND);
	}

}
