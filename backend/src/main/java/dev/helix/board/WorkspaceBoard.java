package dev.helix.board;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import dev.helix.auth.GitlabGitEnv;
import dev.helix.auth.GitlabSessionCredential;
import dev.helix.config.HelixProperties;
import dev.helix.gitlab.GitlabIssueException;
import dev.helix.gitlab.GitlabRepositoryClient;
import dev.helix.gitlab.GitlabRepositoryClient.RemoteFile;
import dev.helix.work.ProjectWorkspaces;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class WorkspaceBoard {

	private static final Logger log = LoggerFactory.getLogger(WorkspaceBoard.class);

	private static final String FILE = "board.yaml";

	private final HelixProperties properties;

	private final ProjectRepository projects;

	private final GitlabRepositoryClient gitlab;

	private final ProjectWorkspaces workspaces;

	private final GitlabSessionCredential credential;

	private final WorkspaceUpdateLog updates;

	private final ConcurrentMap<Long, BoardFile> cache = new ConcurrentHashMap<>();

	private final ConcurrentMap<String, Object> locks = new ConcurrentHashMap<>();

	private volatile BoardFile local;

	private volatile long localStamp = Long.MIN_VALUE;

	public WorkspaceBoard(HelixProperties properties, ProjectRepository projects, GitlabRepositoryClient gitlab,
			ProjectWorkspaces workspaces, GitlabSessionCredential credential, WorkspaceUpdateLog updates) {
		this.properties = properties;
		this.projects = projects;
		this.gitlab = gitlab;
		this.workspaces = workspaces;
		this.credential = credential;
		this.updates = updates;
	}

	public boolean pinnedClasspath() {
		String location = location();
		return location != null && location.startsWith("classpath:");
	}

	/**
	 * board.yaml 是 server 自己的账本，写远端一律用内部令牌，不借触发人的权限。
	 * triggeredBy 只进更新记录，用来追溯这次是谁的操作。
	 */
	public void record(ProjectEntity project, int number, String author, List<String> owners, String triggeredBy) {
		if (pinnedClasspath() || project == null || number <= 0) {
			return;
		}
		String creator = author == null ? null : author.strip();
		if (creator != null && creator.isEmpty()) {
			creator = null;
		}
		if (creator == null && owners == null) {
			return;
		}
		String detail = "任务 #" + number + " 写入创建人或负责人";
		if (location() != null) {
			Path file = boardPath(project, serverActor());
			synchronized (lock(file.toString())) {
				write(file, people(readCurrent(project, serverActor(), file), number, creator, owners));
				local = null;
				localStamp = Long.MIN_VALUE;
			}
			updates.note(project, "board", FILE, detail, triggeredBy, "", "", true, null);
			return;
		}
		synchronized (lock(Long.toString(project.getId()))) {
			String actor = GitlabGitEnv.offline(properties, credential);
			if (actor == null || actor.isBlank()) {
				updates.note(project, "board", FILE, detail, triggeredBy, "", "", false,
						"没有配置内部的 GitLab 令牌。");
				throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "没有配置内部的 GitLab 令牌，写不了远端的 board.yaml。");
			}
			for (int attempt = 0; attempt < 2; attempt++) {
				RemoteFile remote = remoteFile(project, actor);
				String next = people(remote.content(), number, creator, owners);
				if (next.equals(remote.content())) {
					remember(project, next);
					updates.note(project, "board", FILE, detail, triggeredBy, remote.branch(), "", true, null);
					return;
				}
				try {
					String sha = gitlab.commitFile(actor, project.getGitHost(), project.getGitOwner(), project.getGitRepo(),
							FILE, remote, next, "更新 board.yaml 里的任务 #" + number);
					remember(project, next);
					updates.note(project, "board", FILE, detail, triggeredBy, remote.branch(), sha, true, null);
					return;
				}
				catch (GitlabIssueException exception) {
					if (exception.status() == 400 && attempt == 0) {
						continue;
					}
					updates.note(project, "board", FILE, detail, triggeredBy, remote.branch(), "", false,
							"远端没有接受这次提交（HTTP " + exception.status() + "）。");
					throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "远端的 board.yaml 没有写好。");
				}
			}
			updates.note(project, "board", FILE, detail, triggeredBy, "", "", false, "两次都被远端拒绝，没有写上去。");
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "远端的 board.yaml 没有写好。");
		}
	}

	/**
	 * 从 board.yaml 拿掉一条任务。子 issue 跟着这条记录一起消失。文件里本来没有它，就什么都不写。
	 */
	public void forget(ProjectEntity project, int number, String triggeredBy) {
		if (pinnedClasspath() || project == null || number <= 0) {
			return;
		}
		String detail = "任务 #" + number + " 从 board.yaml 删掉";
		if (location() != null) {
			Path file = boardPath(project, serverActor());
			synchronized (lock(file.toString())) {
				String current = readCurrent(project, serverActor(), file);
				String next = without(current, number);
				if (next.equals(current)) {
					updates.note(project, "board", FILE, detail, triggeredBy, "", "", true, null);
					return;
				}
				write(file, next);
				local = null;
				localStamp = Long.MIN_VALUE;
			}
			updates.note(project, "board", FILE, detail, triggeredBy, "", "", true, null);
			return;
		}
		synchronized (lock(Long.toString(project.getId()))) {
			String actor = GitlabGitEnv.offline(properties, credential);
			if (actor == null || actor.isBlank()) {
				updates.note(project, "board", FILE, detail, triggeredBy, "", "", false, "没有配置内部的 GitLab 令牌。");
				throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "没有配置内部的 GitLab 令牌，写不了远端的 board.yaml。");
			}
			for (int attempt = 0; attempt < 2; attempt++) {
				RemoteFile remote = remoteFile(project, actor);
				String next = without(remote.content(), number);
				if (next.equals(remote.content())) {
					remember(project, next);
					updates.note(project, "board", FILE, detail, triggeredBy, remote.branch(), "", true, null);
					return;
				}
				try {
					String sha = gitlab.commitFile(actor, project.getGitHost(), project.getGitOwner(), project.getGitRepo(),
							FILE, remote, next, "从 board.yaml 删掉任务 #" + number);
					remember(project, next);
					updates.note(project, "board", FILE, detail, triggeredBy, remote.branch(), sha, true, null);
					return;
				}
				catch (GitlabIssueException exception) {
					if (exception.status() == 400 && attempt == 0) {
						continue;
					}
					updates.note(project, "board", FILE, detail, triggeredBy, remote.branch(), "", false,
							"远端没有接受这次提交（HTTP " + exception.status() + "）。");
					throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "远端的 board.yaml 没有写好。");
				}
			}
			updates.note(project, "board", FILE, detail, triggeredBy, "", "", false, "两次都被远端拒绝，没有写上去。");
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "远端的 board.yaml 没有写好。");
		}
	}

	/**
	 * 调试环境地址写在任务上。子 issue 的地址记到它所属的主任务。空地址会清掉这一键。
	 */
	public String saveDebugEnv(ProjectEntity project, int number, String url, String triggeredBy) {
		if (project == null || number <= 0) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "任务编号不对。");
		}
		if (pinnedClasspath()) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "这份 board.yaml 不能改。");
		}
		if (location() != null) {
			Path file = boardPath(project, serverActor());
			synchronized (lock(file.toString())) {
				String current = readCurrent(project, serverActor(), file);
				int task = taskNumber(current, number);
				String next = rewriteDebugEnv(current, task, url);
				String saved = BoardFile.parse(next.isBlank() ? "version: 1\ntasks: []\n" : next).debugEnvOf(task);
				write(file, next);
				local = null;
				localStamp = Long.MIN_VALUE;
				updates.note(project, "board", FILE, "任务 #" + task + " 写入调试环境", triggeredBy, "", "", true, null);
				return saved;
			}
		}
		synchronized (lock(Long.toString(project.getId()))) {
			String actor = GitlabGitEnv.offline(properties, credential);
			if (actor == null || actor.isBlank()) {
				updates.note(project, "board", FILE, "任务 #" + number + " 写入调试环境", triggeredBy, "", "", false,
						"没有配置内部的 GitLab 令牌。");
				throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "没有配置内部的 GitLab 令牌，写不了远端的 board.yaml。");
			}
			for (int attempt = 0; attempt < 2; attempt++) {
				RemoteFile remote = remoteFile(project, actor);
				int task = taskNumber(remote.content(), number);
				String next = rewriteDebugEnv(remote.content(), task, url);
				String saved = BoardFile.parse(next.isBlank() ? "version: 1\ntasks: []\n" : next).debugEnvOf(task);
				String detail = "任务 #" + task + " 写入调试环境";
				if (next.equals(remote.content())) {
					remember(project, next);
					updates.note(project, "board", FILE, detail, triggeredBy, remote.branch(), "", true, null);
					return saved;
				}
				try {
					String sha = gitlab.commitFile(actor, project.getGitHost(), project.getGitOwner(),
							project.getGitRepo(), FILE, remote, next, "更新 board.yaml 里任务 #" + task + " 的调试环境");
					remember(project, next);
					updates.note(project, "board", FILE, detail, triggeredBy, remote.branch(), sha, true, null);
					return saved;
				}
				catch (GitlabIssueException exception) {
					if (exception.status() == 400 && attempt == 0) {
						continue;
					}
					updates.note(project, "board", FILE, detail, triggeredBy, remote.branch(), "", false,
							"远端没有接受这次提交（HTTP " + exception.status() + "）。");
					throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "远端的 board.yaml 没有写好。");
				}
			}
			updates.note(project, "board", FILE, "任务 #" + number + " 写入调试环境", triggeredBy, "", "", false,
					"两次都被远端拒绝，没有写上去。");
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "远端的 board.yaml 没有写好。");
		}
	}

	private static int taskNumber(String yaml, int number) {
		try {
			String text = yaml == null || yaml.isBlank() ? "version: 1\ntasks: []\n" : yaml;
			return BoardFile.parse(text).taskOf(number);
		}
		catch (IllegalArgumentException exception) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "board.yaml 读不了。");
		}
	}

	private static String rewriteDebugEnv(String yaml, int task, String url) {
		try {
			return BoardFile.withDebugEnv(yaml, task, url);
		}
		catch (IllegalArgumentException exception) {
			String message = exception.getMessage() == null ? "" : exception.getMessage();
			if (message.contains("调试环境") || message.contains("地址")) {
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
						message.endsWith("。") ? message : message + "。");
			}
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "board.yaml 写不进调试环境。");
		}
	}

	public String serverActor() {
		return GitlabGitEnv.offline(properties, credential);
	}

	public BoardFile structure(ProjectEntity project, String token) {
		String location = location();
		if (location != null) {
			return readLocal(location);
		}
		BoardFile parsed = remember(project, remoteFile(project, token).content());
		return parsed;
	}

	public BoardFile current(long projectId) {
		String location = location();
		if (location != null) {
			return readLocal(location);
		}
		ProjectEntity project = projects.findById(projectId).orElse(null);
		String token = GitlabGitEnv.offline(properties, credential);
		if (project != null && !token.isBlank()) {
			try {
				return remember(project, remoteFile(project, token).content());
			}
			catch (ResponseStatusException exception) {
				log.warn("没有读到 {} 的远端 board.yaml", project.getName());
			}
		}
		if (project != null) {
			Path directory = workspaces.opened(project);
			if (directory != null) {
				return readCheckout(directory.resolve(FILE));
			}
		}
		return cache.getOrDefault(projectId, BoardFile.empty());
	}

	public void refresh(String accessToken) {
		if (location() != null || accessToken == null || accessToken.isBlank()) {
			return;
		}
		for (ProjectEntity project : projects.findAll()) {
			try {
				String yaml = gitlab.file(accessToken, project.getGitHost(), project.getGitOwner(), project.getGitRepo(),
						FILE);
				cache.put(project.getId(), BoardFile.parse(yaml));
			}
			catch (GitlabIssueException exception) {
				if (exception.status() == 404) {
					cache.put(project.getId(), BoardFile.empty());
					continue;
				}
				log.warn("没有读到 {} 的 board.yaml: {}", project.getName(), exception.status());
			}
			catch (IllegalArgumentException exception) {
				log.warn("{} 的 board.yaml 不能用: {}", project.getName(), exception.getMessage());
			}
		}
	}

	private BoardFile readCheckout(Path path) {
		if (!Files.isRegularFile(path)) {
			return BoardFile.empty();
		}
		try {
			return BoardFile.parse(Files.readString(path));
		}
		catch (IOException exception) {
			throw new IllegalStateException("board.yaml 没有读到", exception);
		}
		catch (IllegalArgumentException exception) {
			log.warn("工作目录里的 board.yaml 不能用: {}", exception.getMessage());
			return BoardFile.empty();
		}
	}

	private BoardFile readLocal(String location) {
		if (location.startsWith("classpath:")) {
			BoardFile snapshot = local;
			if (snapshot != null) {
				return snapshot;
			}
			snapshot = BoardFile.parse(readClasspath(location.substring("classpath:".length())));
			local = snapshot;
			return snapshot;
		}
		Path path = Path.of(location.startsWith("file:") ? location.substring("file:".length()) : location);
		try {
			long stamp = Files.getLastModifiedTime(path).toMillis();
			BoardFile snapshot = local;
			if (snapshot != null && stamp == localStamp) {
				return snapshot;
			}
			snapshot = BoardFile.parse(Files.readString(path));
			local = snapshot;
			localStamp = stamp;
			return snapshot;
		}
		catch (IOException exception) {
			throw new IllegalStateException("board.yaml 没有读到", exception);
		}
	}

	private static String readClasspath(String path) {
		ClassPathResource resource = new ClassPathResource(path.startsWith("/") ? path.substring(1) : path);
		try (InputStream input = resource.getInputStream()) {
			return new String(input.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (IOException exception) {
			throw new IllegalStateException("board.yaml 没有读到", exception);
		}
	}

	private Path boardPath(ProjectEntity project, String token) {
		String location = location();
		if (location == null) {
			return workspaces.await(project, token).resolve(FILE);
		}
		String path = location.startsWith("file:") ? location.substring("file:".length()) : location;
		return Path.of(path);
	}

	private static String without(String current, int number) {
		try {
			return BoardFile.without(current, number);
		}
		catch (IllegalArgumentException exception) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "board.yaml 删不掉这条任务。");
		}
	}

	private static String people(String current, int number, String creator, List<String> owners) {
		try {
			return BoardFile.withPeople(current, number, creator, owners);
		}
		catch (IllegalArgumentException exception) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "board.yaml 写不进创建人或负责人。");
		}
	}

	private RemoteFile remoteFile(ProjectEntity project, String token) {
		if (token == null || token.isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "远端的 board.yaml 没有读到。");
		}
		try {
			return gitlab.repositoryFile(token, project.getGitHost(), project.getGitOwner(), project.getGitRepo(), FILE);
		}
		catch (GitlabIssueException exception) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "远端的 board.yaml 没有读到。");
		}
	}

	private BoardFile remember(ProjectEntity project, String yaml) {
		BoardFile parsed;
		try {
			parsed = yaml == null || yaml.isBlank() ? BoardFile.empty() : BoardFile.parse(yaml);
		}
		catch (IllegalArgumentException exception) {
			log.warn("{} 的 board.yaml 不能用: {}", project.getName(), exception.getMessage());
			parsed = BoardFile.empty();
		}
		cache.put(project.getId(), parsed);
		return parsed;
	}

	private String readCurrent(ProjectEntity project, String token, Path file) {
		if (Files.isRegularFile(file)) {
			try {
				return Files.readString(file);
			}
			catch (IOException exception) {
				throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "工作目录里的 board.yaml 没有读到。");
			}
		}
		if (location() != null) {
			return "";
		}
		try {
			return gitlab.file(token, project.getGitHost(), project.getGitOwner(), project.getGitRepo(), FILE);
		}
		catch (GitlabIssueException exception) {
			if (exception.status() == 404) {
				return "";
			}
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "工作目录里的 board.yaml 没有读到。");
		}
	}

	private void write(Path file, String text) {
		try {
			Files.createDirectories(file.getParent());
			Path temporary = Files.createTempFile(file.getParent(), ".board-", ".tmp");
			Files.writeString(temporary, text);
			try {
				Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			}
			catch (IOException exception) {
				Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
			}
		}
		catch (IOException exception) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "工作目录里的 board.yaml 没有写好。");
		}
	}

	private Object lock(String key) {
		return locks.computeIfAbsent(key, ignored -> new Object());
	}

	private String location() {
		String location = properties.boardFile();
		if (location == null || location.isBlank()) {
			return null;
		}
		return location.trim();
	}

}
