package dev.helix.board;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "workspace_update")
public class WorkspaceUpdateEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false)
	private Long projectId;

	@Column(nullable = false)
	private String operation;

	@Column(nullable = false)
	private String target;

	@Column(nullable = false)
	private String detail;

	@Column(name = "triggered_by", nullable = false)
	private String triggeredBy;

	@Column(nullable = false)
	private String branch;

	@Column(name = "commit_sha", nullable = false)
	private String commit;

	@Column(nullable = false)
	private String outcome;

	@Column(nullable = false)
	private String error;

	@Column(nullable = false)
	private Instant at;

	protected WorkspaceUpdateEntity() {
	}

	public WorkspaceUpdateEntity(Long projectId, String operation, String target, String detail, String triggeredBy,
			String branch, String commit, String outcome, String error, Instant at) {
		this.projectId = projectId;
		this.operation = operation == null ? "" : operation;
		this.target = target == null ? "" : target;
		this.detail = detail == null ? "" : detail;
		this.triggeredBy = triggeredBy == null ? "" : triggeredBy;
		this.branch = branch == null ? "" : branch;
		this.commit = commit == null ? "" : commit;
		this.outcome = outcome == null ? "" : outcome;
		this.error = error == null ? "" : error;
		this.at = at;
	}

	public Long getId() {
		return id;
	}

	public Long getProjectId() {
		return projectId;
	}

	public String getOperation() {
		return operation;
	}

	public String getTarget() {
		return target;
	}

	public String getDetail() {
		return detail;
	}

	public String getTriggeredBy() {
		return triggeredBy;
	}

	public String getBranch() {
		return branch;
	}

	public String getCommit() {
		return commit;
	}

	public String getOutcome() {
		return outcome;
	}

	public String getError() {
		return error;
	}

	public Instant getAt() {
		return at;
	}

}
