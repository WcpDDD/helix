package dev.helix.duty;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "agent_duty_run")
public class DutyRunEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "duty_id", nullable = false)
	private long dutyId;

	@Column(name = "project_id", nullable = false)
	private long projectId;

	@Column(nullable = false)
	private String status;

	@Column(name = "started_at", nullable = false)
	private Instant startedAt;

	@Column(name = "finished_at")
	private Instant finishedAt;

	@Column(name = "gate_met", nullable = false)
	private boolean gateMet;

	@Column(name = "gate_reason", columnDefinition = "TEXT")
	private String gateReason;

	@Column(name = "gate_notes", columnDefinition = "TEXT")
	private String gateNotes;

	@Column(columnDefinition = "TEXT")
	private String output;

	@Column(columnDefinition = "TEXT")
	private String error;

	@Column(columnDefinition = "TEXT")
	private String delivery;

	protected DutyRunEntity() {
	}

	public DutyRunEntity(long dutyId, long projectId, Instant startedAt) {
		this.dutyId = dutyId;
		this.projectId = projectId;
		this.status = "gating";
		this.startedAt = startedAt;
		this.gateReason = "";
		this.gateNotes = "";
		this.output = "";
		this.error = "";
		this.delivery = "";
	}

	public Long getId() {
		return id;
	}

	public long getDutyId() {
		return dutyId;
	}

	public long getProjectId() {
		return projectId;
	}

	public String getStatus() {
		return status;
	}

	public Instant getStartedAt() {
		return startedAt;
	}

	public Instant getFinishedAt() {
		return finishedAt;
	}

	public boolean isGateMet() {
		return gateMet;
	}

	public String getGateReason() {
		return gateReason == null ? "" : gateReason;
	}

	public String getGateNotes() {
		return gateNotes == null ? "" : gateNotes;
	}

	public String getOutput() {
		return output == null ? "" : output;
	}

	public String getError() {
		return error == null ? "" : error;
	}

	public String getDelivery() {
		return delivery == null ? "" : delivery;
	}

	public void deliver(String note) {
		this.delivery = clip(note);
	}

	public void skip(DutyDecision.Verdict verdict, Instant at) {
		this.status = "skipped";
		this.gateMet = false;
		this.gateReason = clip(verdict.reason());
		this.gateNotes = clip(verdict.notes());
		this.finishedAt = at;
	}

	public void running(DutyDecision.Verdict verdict) {
		this.status = "running";
		this.gateMet = true;
		this.gateReason = clip(verdict.reason());
		this.gateNotes = clip(verdict.notes());
	}

	public void done(String output, Instant at) {
		this.status = "done";
		this.output = clip(output);
		this.finishedAt = at;
	}

	public void fail(String error, Instant at) {
		this.status = "failed";
		this.error = clip(error);
		this.finishedAt = at;
	}

	private static String clip(String text) {
		if (text == null) {
			return "";
		}
		String stripped = text.strip();
		return stripped.length() <= 8000 ? stripped : stripped.substring(0, 8000);
	}

}
