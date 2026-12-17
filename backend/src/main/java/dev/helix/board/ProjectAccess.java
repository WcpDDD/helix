package dev.helix.board;

import dev.helix.auth.GitlabUser;
import dev.helix.gitlab.GitlabDirectoryClient;
import dev.helix.gitlab.GitlabIssueException;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ProjectAccess {

	private final AgentAudience audience;

	private final GitlabDirectoryClient gitlab;

	public ProjectAccess(AgentAudience audience, GitlabDirectoryClient gitlab) {
		this.audience = audience;
		this.gitlab = gitlab;
	}

	public String of(String accessToken, ProjectEntity project, GitlabUser user) {
		String stored = audience.accessOf(project.getId(), user == null ? "" : user.username());
		if (!stored.isBlank()) {
			return stored;
		}
		if (user == null || user.id() <= 0) {
			return "";
		}
		try {
			return AgentAccess.fromLevel(gitlab.accessLevel(accessToken, project.getGitHost(), project.getGitOwner(),
					project.getGitRepo(), user.id()));
		}
		catch (GitlabIssueException exception) {
			if (exception.status() == 401) {
				throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
			}
			if (exception.status() == 403) {
				return "";
			}
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
		}
	}

	public void requireMaintainer(String accessToken, ProjectEntity project, GitlabUser user) {
		requireMaintainer(accessToken, project, user, "只有维护者可以改预计上线时间。");
	}

	public void requireMaintainer(String accessToken, ProjectEntity project, GitlabUser user, String denied) {
		if (!"maintainer".equals(of(accessToken, project, user))) {
			throw new ResponseStatusException(HttpStatus.FORBIDDEN, denied);
		}
	}

	/**
	 * 只认 GitLab 上这个 workspace 项目的成员级别，不看 Helix 里存下来的角色。
	 * 维护者是 40，所有者是 50。
	 */
	public void requireWorkspaceMaintainer(String accessToken, ProjectEntity project, GitlabUser user, String denied) {
		if (user == null || user.id() <= 0 || accessToken == null || accessToken.isBlank()) {
			throw new ResponseStatusException(HttpStatus.FORBIDDEN, denied);
		}
		int level;
		try {
			level = gitlab.accessLevel(accessToken, project.getGitHost(), project.getGitOwner(), project.getGitRepo(),
					user.id());
		}
		catch (GitlabIssueException exception) {
			if (exception.status() == 401) {
				throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
			}
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "没有读到这个项目上的角色。");
		}
		if (level < 40) {
			throw new ResponseStatusException(HttpStatus.FORBIDDEN, denied);
		}
	}

}
