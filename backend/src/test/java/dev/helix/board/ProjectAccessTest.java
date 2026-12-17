package dev.helix.board;

import dev.helix.auth.GitlabUser;
import dev.helix.gitlab.GitlabDirectoryClient;
import dev.helix.gitlab.GitlabIssueException;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProjectAccessTest {

	@Test
	void workspaceMaintainerComesFromGitlabNotTheStoredRole() {
		AgentAudience audience = mock(AgentAudience.class);
		GitlabDirectoryClient gitlab = mock(GitlabDirectoryClient.class);
		ProjectEntity project = new ProjectEntity("qingflow", "gitlab.example", "qingflow-develop", "qingflow-workspace");
		GitlabUser user = new GitlabUser(7, "chen", "陈", null);
		when(audience.accessOf(project.getId(), "chen")).thenReturn("maintainer");
		when(gitlab.accessLevel("tok", "gitlab.example", "qingflow-develop", "qingflow-workspace", 7L)).thenReturn(30);
		ProjectAccess access = new ProjectAccess(audience, gitlab);

		assertThatThrownBy(() -> access.requireWorkspaceMaintainer("tok", project, user, "只有这个项目的维护者可以删除任务。"))
				.isInstanceOf(ResponseStatusException.class)
				.hasMessageContaining("只有这个项目的维护者可以删除任务。");
	}

	@Test
	void ownerAndMaintainerOnTheWorkspaceProjectMayDelete() {
		GitlabDirectoryClient gitlab = mock(GitlabDirectoryClient.class);
		ProjectEntity project = new ProjectEntity("qingflow", "gitlab.example", "qingflow-develop", "qingflow-workspace");
		GitlabUser user = new GitlabUser(7, "chen", "陈", null);
		when(gitlab.accessLevel("tok", "gitlab.example", "qingflow-develop", "qingflow-workspace", 7L)).thenReturn(40, 50);
		ProjectAccess access = new ProjectAccess(mock(AgentAudience.class), gitlab);

		access.requireWorkspaceMaintainer("tok", project, user, "只有这个项目的维护者可以删除任务。");
		access.requireWorkspaceMaintainer("tok", project, user, "只有这个项目的维护者可以删除任务。");
	}

	@Test
	void aFailedRoleLookupDoesNotTreatTheCallerAsMaintainer() {
		GitlabDirectoryClient gitlab = mock(GitlabDirectoryClient.class);
		ProjectEntity project = new ProjectEntity("qingflow", "gitlab.example", "qingflow-develop", "qingflow-workspace");
		GitlabUser user = new GitlabUser(7, "chen", "陈", null);
		when(gitlab.accessLevel("tok", "gitlab.example", "qingflow-develop", "qingflow-workspace", 7L))
				.thenThrow(new GitlabIssueException(502));
		ProjectAccess access = new ProjectAccess(mock(AgentAudience.class), gitlab);

		assertThatThrownBy(() -> access.requireWorkspaceMaintainer("tok", project, user, "只有这个项目的维护者可以删除任务。"))
				.isInstanceOf(ResponseStatusException.class)
				.hasMessageContaining("没有读到这个项目上的角色。");
	}

}
