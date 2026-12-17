package dev.helix.board;

import java.util.ArrayList;
import java.util.List;

import dev.helix.gitlab.GitlabIssueClient;
import dev.helix.gitlab.GitlabIssueException;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class TaskDeleteService {

	private final GitlabIssueClient gitlab;

	private final WorkspaceBoard boards;

	private final ReleasePlanStore releases;

	private final IssueListCache issueLists;

	public TaskDeleteService(GitlabIssueClient gitlab, WorkspaceBoard boards, ReleasePlanStore releases,
			IssueListCache issueLists) {
		this.gitlab = gitlab;
		this.boards = boards;
		this.releases = releases;
		this.issueLists = issueLists;
	}

	public void delete(String accessToken, ProjectEntity project, int number, String triggeredBy) {
		if (number <= 0) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "任务编号不对。");
		}
		BoardFile board = boards.structure(project, accessToken);
		if (board.isChild(number)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		List<Integer> issues = new ArrayList<>(board.childrenOf(number));
		issues.add(number);
		String server = boards.serverActor();
		for (int issue : issues) {
			removeIssue(accessToken, server, project, issue);
		}
		boards.forget(project, number, triggeredBy);
		releases.forget(project, issues, triggeredBy);
		issueLists.drop(project.getId(), issues);
	}

	private void removeIssue(String accessToken, String serverToken, ProjectEntity project, int issue) {
		try {
			gitlab.deleteIssue(accessToken, project.getGitHost(), project.getGitOwner(), project.getGitRepo(), issue);
			return;
		}
		catch (GitlabIssueException exception) {
			if (exception.status() == 404) {
				return;
			}
			if (exception.status() == 401) {
				throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
			}
			if (exception.status() != 403 || serverToken == null || serverToken.isBlank()) {
				throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "issue #" + issue + " 没有删掉。");
			}
		}
		try {
			gitlab.deleteIssue(serverToken, project.getGitHost(), project.getGitOwner(), project.getGitRepo(), issue);
		}
		catch (GitlabIssueException exception) {
			if (exception.status() == 404) {
				return;
			}
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "issue #" + issue + " 没有删掉。");
		}
	}

}
