package dev.helix.duty;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "agent_duty")
public class DutyEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "project_id", nullable = false)
	private long projectId;

	@Column(nullable = false)
	private String name;

	@Column(nullable = false)
	private boolean enabled;

	@Column(name = "schedule_kind", nullable = false)
	private String kind;

	@Column(name = "every_minutes", nullable = false)
	private int everyMinutes;

	private String clock;

	@Column(name = "day_of_week")
	private Integer weekday;

	@Column(name = "next_run")
	private Instant nextRun;

	@Column(name = "gate_agent", nullable = false)
	private String gateAgent;

	@Column(name = "gate_prompt", nullable = false, columnDefinition = "TEXT")
	private String gatePrompt;

	@Column(nullable = false)
	private String mode;

	@Column(name = "executor_agent", nullable = false)
	private String executorAgent;

	@Column(columnDefinition = "TEXT")
	private String prompt;

	@Column(columnDefinition = "TEXT")
	private String goal;

	@Column(name = "manager_persona", columnDefinition = "TEXT")
	private String managerPersona;

	@Column(name = "output_channel")
	private String outputChannel;

	@Column(name = "output_targets", columnDefinition = "TEXT")
	private String outputTargets;

	@Column(name = "archive_scope")
	private String archiveScope;

	@Column(name = "archive_buckets", columnDefinition = "TEXT")
	private String archiveBuckets;

	@Column(name = "archive_cursor_time")
	private Long archiveCursorTime;

	@Column(name = "archive_cursor_seq")
	private Long archiveCursorSeq;

	protected DutyEntity() {
	}

	public DutyEntity(long projectId, String name) {
		this.projectId = projectId;
		this.name = name;
	}

	public Long getId() {
		return id;
	}

	public long getProjectId() {
		return projectId;
	}

	public String getName() {
		return name;
	}

	public boolean isEnabled() {
		return enabled;
	}

	public String getKind() {
		return kind;
	}

	public int getEveryMinutes() {
		return everyMinutes;
	}

	public String getClock() {
		return clock == null ? "" : clock;
	}

	public Integer getWeekday() {
		return weekday;
	}

	public Instant getNextRun() {
		return nextRun;
	}

	public String getGateAgent() {
		return gateAgent;
	}

	public String getGatePrompt() {
		return gatePrompt;
	}

	public String getMode() {
		return mode;
	}

	public String getExecutorAgent() {
		return executorAgent;
	}

	public String getPrompt() {
		return prompt == null ? "" : prompt;
	}

	public String getGoal() {
		return goal == null ? "" : goal;
	}

	public String getManagerPersona() {
		return managerPersona == null ? "" : managerPersona;
	}

	public String getOutputChannel() {
		return outputChannel == null ? "" : outputChannel;
	}

	public String getOutputTargets() {
		return outputTargets == null ? "" : outputTargets;
	}

	public String getArchiveScope() {
		return archiveScope == null || archiveScope.isBlank() ? "off" : archiveScope;
	}

	public String getArchiveBuckets() {
		return archiveBuckets == null ? "" : archiveBuckets;
	}

	public long getArchiveCursorTime() {
		return archiveCursorTime == null ? 0 : archiveCursorTime;
	}

	public long getArchiveCursorSeq() {
		return archiveCursorSeq == null ? 0 : archiveCursorSeq;
	}

	public boolean listening() {
		return "all".equals(getArchiveScope()) || "buckets".equals(getArchiveScope());
	}

	public void listen(String scope, String buckets, long cursorTime, long cursorSeq) {
		this.archiveScope = scope;
		this.archiveBuckets = buckets;
		this.archiveCursorTime = cursorTime;
		this.archiveCursorSeq = cursorSeq;
	}

	public void cursor(long time, long seq) {
		this.archiveCursorTime = time;
		this.archiveCursorSeq = seq;
	}

	public void rewrite(String name, boolean enabled, String kind, int everyMinutes, String clock, Integer weekday,
			String gateAgent, String gatePrompt, String mode, String executorAgent, String prompt, String goal,
			String managerPersona, String outputChannel, String outputTargets, Instant nextRun) {
		this.name = name;
		this.enabled = enabled;
		this.kind = kind;
		this.everyMinutes = everyMinutes;
		this.clock = clock;
		this.weekday = weekday;
		this.gateAgent = gateAgent;
		this.gatePrompt = gatePrompt;
		this.mode = mode;
		this.executorAgent = executorAgent;
		this.prompt = prompt;
		this.goal = goal;
		this.managerPersona = managerPersona;
		this.outputChannel = outputChannel;
		this.outputTargets = outputTargets;
		this.nextRun = nextRun;
	}

	public void schedule(Instant nextRun) {
		this.nextRun = nextRun;
	}

}
