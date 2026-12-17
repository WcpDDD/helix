package dev.helix.board;

import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;

/**
 * 记下 server 每一次对 workspace 文件的更新：谁触发的、动了什么、结果如何。
 * 记录本身写不进去不影响业务，只留一条告警。
 */
@Component
public class WorkspaceUpdateLog {

	private static final Logger log = LoggerFactory.getLogger(WorkspaceUpdateLog.class);

	private final WorkspaceUpdateRepository records;

	public WorkspaceUpdateLog(WorkspaceUpdateRepository records) {
		this.records = records;
	}

	public void note(ProjectEntity project, String operation, String target, String detail, String triggeredBy,
			String branch, String commit, boolean ok, String error) {
		if (project == null) {
			return;
		}
		try {
			records.save(new WorkspaceUpdateEntity(project.getId(), operation, target, detail, triggeredBy, branch,
					commit, ok ? "ok" : "failed", error, Instant.now()));
		}
		catch (RuntimeException exception) {
			log.warn("workspace 更新记录没有写进去：{}", exception.getMessage());
		}
	}

}
