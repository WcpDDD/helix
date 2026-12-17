package dev.helix.board;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import dev.helix.work.ProjectWorkspaces;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class SpecArchive {

	private final WorkspaceSpecService specs;

	private final ProjectWorkspaces workspaces;

	public SpecArchive(WorkspaceSpecService specs, ProjectWorkspaces workspaces) {
		this.specs = specs;
		this.workspaces = workspaces;
	}

	public void publish(ProjectEntity project, int number, String triggeredBy) {
		SpecCheckout checkout;
		try {
			checkout = specs.checkout(project.getId(), number);
		}
		catch (ResponseStatusException exception) {
			int status = exception.getStatusCode().value();
			if (status == 404) {
				return;
			}
			if (status == 503) {
				throw new ResponseStatusException(HttpStatus.CONFLICT, "规格还在 worker 上，现在没有存活的 worker，还不能上线。");
			}
			throw exception;
		}
		if (checkout.files().isEmpty()) {
			return;
		}
		Path directory = workspaces.opened(project);
		if (directory == null) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "workspace 还没准备好，规格没有提交。");
		}
		String prefix = "openspec/changes/issue-" + number + "/";
		List<String> paths = new ArrayList<>();
		for (SpecCheckout.SpecFile file : checkout.files()) {
			if (file.path() == null || !file.path().startsWith(prefix) || file.path().contains("..")) {
				throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "规格路径不对。");
			}
			Path target = directory.resolve(file.path()).normalize();
			if (!target.startsWith(directory)) {
				throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "规格路径不对。");
			}
			try {
				Files.createDirectories(target.getParent());
				Files.writeString(target, file.markdown() == null ? "" : file.markdown());
			}
			catch (IOException exception) {
				throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "规格没有写进 workspace。");
			}
			paths.add(file.path());
		}
		workspaces.publishPaths(project, paths, "提交任务 #" + number + " 的规格", triggeredBy);
	}

}
