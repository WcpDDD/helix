package dev.helix.duty;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import dev.helix.board.AgentEntity;
import dev.helix.board.AgentRepository;
import dev.helix.board.AgentSkillEntity;
import dev.helix.board.ProjectEntity;
import dev.helix.output.OutputChannel;
import dev.helix.output.OutputChannels;
import dev.helix.wecom.archive.WecomArchiveCatalog;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class DutyService {

	private final DutyRepository duties;

	private final DutyRunRepository runs;

	private final AgentRepository agents;

	private final OutputChannels channels;

	private final WecomArchiveCatalog archive;

	public DutyService(DutyRepository duties, DutyRunRepository runs, AgentRepository agents, OutputChannels channels,
			WecomArchiveCatalog archive) {
		this.duties = duties;
		this.runs = runs;
		this.agents = agents;
		this.channels = channels;
		this.archive = archive;
	}

	@Transactional(readOnly = true)
	public List<DutyView> list(ProjectEntity project) {
		return duties.findByProjectIdOrderByIdAsc(project.getId()).stream().map(DutyService::view).toList();
	}

	@Transactional
	public DutyView create(ProjectEntity project, DutyDraft draft) {
		checked(project, draft);
		DutyEntity duty = new DutyEntity(project.getId(), draft.name().strip());
		apply(duty, draft, Instant.now());
		return view(duties.save(duty));
	}

	@Transactional
	public DutyView update(ProjectEntity project, long id, DutyDraft draft) {
		DutyEntity duty = owned(project, id);
		checked(project, draft);
		apply(duty, draft, Instant.now());
		return view(duties.save(duty));
	}

	@Transactional
	public void delete(ProjectEntity project, long id) {
		duties.delete(owned(project, id));
	}

	@Transactional(readOnly = true)
	public List<RunView> runs(ProjectEntity project, long id) {
		owned(project, id);
		return runs.findTop20ByDutyIdOrderByIdDesc(id).stream().map(DutyService::run).toList();
	}

	@Transactional(readOnly = true)
	public List<DutyEntity> due(Instant now) {
		return duties.findByEnabledTrueAndNextRunLessThanEqual(now);
	}

	@Transactional(readOnly = true)
	public boolean busy(long dutyId) {
		return runs.existsByDutyIdAndStatusIn(dutyId, List.of("gating", "running"));
	}

	@Transactional
	public DutyRunEntity begin(DutyEntity duty, Instant now, boolean advance) {
		if (advance) {
			duty.schedule(DutySchedule.next(duty.getKind(), duty.getEveryMinutes(), duty.getClock(), duty.getWeekday(), now));
			duties.save(duty);
		}
		return runs.save(new DutyRunEntity(duty.getId(), duty.getProjectId(), now));
	}

	@Transactional(readOnly = true)
	public AgentScript script(long projectId, String name) {
		AgentEntity agent = agents.findWithSkillsByName(projectId, name)
				.orElseThrow(() -> new IllegalStateException("没有这个 agent：" + name));
		List<String> skills = agent.getSkills().stream().map(AgentSkillEntity::getSkillPath).toList();
		return new AgentScript(agent.getBody() == null ? "" : agent.getBody(), skills);
	}

	@Transactional
	public void skip(long runId, DutyDecision.Verdict verdict) {
		DutyRunEntity run = runs.findById(runId).orElseThrow();
		run.skip(verdict, Instant.now());
		runs.save(run);
	}

	@Transactional
	public void running(long runId, DutyDecision.Verdict verdict) {
		DutyRunEntity run = runs.findById(runId).orElseThrow();
		run.running(verdict);
		runs.save(run);
	}

	@Transactional
	public void done(long runId, String output) {
		DutyRunEntity run = runs.findById(runId).orElseThrow();
		run.done(output, Instant.now());
		runs.save(run);
	}

	@Transactional
	public void fail(long runId, String error) {
		DutyRunEntity run = runs.findById(runId).orElseThrow();
		run.fail(error, Instant.now());
		runs.save(run);
	}

	@Transactional
	public void deliver(long runId, String note) {
		DutyRunEntity run = runs.findById(runId).orElseThrow();
		run.deliver(note);
		runs.save(run);
	}

	@Transactional
	public void cursor(long dutyId, long time, long seq) {
		DutyEntity duty = duties.findById(dutyId).orElseThrow();
		duty.cursor(time, seq);
		duties.save(duty);
	}

	@Transactional(readOnly = true)
	public DutyEntity required(long id) {
		return duties.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "没有这个定时任务。"));
	}

	private DutyEntity owned(ProjectEntity project, long id) {
		DutyEntity duty = required(id);
		if (duty.getProjectId() != project.getId()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "没有这个定时任务。");
		}
		return duty;
	}

	private void checked(ProjectEntity project, DutyDraft draft) {
		if (draft == null || draft.name() == null || draft.name().isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "要填写任务名称。");
		}
		try {
			DutySchedule.check(draft.kind(), draft.everyMinutes(), draft.clock(), draft.weekday());
		}
		catch (IllegalArgumentException exception) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage());
		}
		if (draft.gateAgent() == null || draft.gateAgent().isBlank() || draft.gatePrompt() == null || draft.gatePrompt().isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "要选择判断条件的 agent，并写上判断条件。");
		}
		if (draft.executorAgent() == null || draft.executorAgent().isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "要选择执行任务的 agent。");
		}
		requireAgent(project, draft.gateAgent());
		requireAgent(project, draft.executorAgent());
		if ("prompt".equals(draft.mode())) {
			if (draft.prompt() == null || draft.prompt().isBlank()) {
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "提示词模式要填写提示词。");
			}
		}
		else if (!"goal".equals(draft.mode())) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "执行方式只接受提示词或目标。");
		}
		else if (draft.goal() == null || draft.goal().isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "目标模式要填写目标。");
		}
		else if (draft.managerPersona() == null || draft.managerPersona().isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "目标模式要填写 manager 的人设。");
		}
		checkTargets(draft);
		checkArchive(draft);
	}

	private void checkArchive(DutyDraft draft) {
		String scope = scope(draft.archiveScope());
		if ("off".equals(scope)) {
			return;
		}
		if (!"all".equals(scope) && !"buckets".equals(scope)) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "时序监听只接受不监听、指定桶或全部。");
		}
		if (!"buckets".equals(scope)) {
			return;
		}
		List<String> buckets = DutyTargets.read(draft.archiveBuckets());
		if (buckets.isEmpty()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "指定桶时至少选一个。");
		}
		if (buckets.size() > 50) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "指定的桶一次最多 50 个。");
		}
		for (String bucket : buckets) {
			if (!bucket.matches("(room|dm):\\S{1,240}")) {
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "这个不是时序桶。");
			}
		}
	}

	private static String scope(String value) {
		return value == null || value.isBlank() ? "off" : value.strip();
	}

	private void checkTargets(DutyDraft draft) {
		List<String> targets = DutyTargets.read(draft.outputTargets());
		if (targets.isEmpty()) {
			return;
		}
		if (targets.size() > 20) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "推送目标一次最多 20 个。");
		}
		String channelId = draft.outputChannel() == null ? "" : draft.outputChannel().strip();
		OutputChannel channel = channels.find(channelId);
		if (channel == null) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "要选择输出渠道。");
		}
		Set<String> known = new HashSet<>();
		for (OutputChannel.Target target : channel.targets()) {
			known.add(target.id());
		}
		for (String id : targets) {
			if (!known.contains(id)) {
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "这个群当前不在机器人所在的群里。");
			}
		}
	}

	private void requireAgent(ProjectEntity project, String name) {
		if (agents.findByProject_IdAndName(project.getId(), name.strip()).isEmpty()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "没有这个 agent：" + name.strip());
		}
	}

	private void apply(DutyEntity duty, DutyDraft draft, Instant now) {
		String kind = draft.kind();
		int every = draft.everyMinutes();
		String clock = draft.clock() == null ? "" : draft.clock().strip();
		Integer weekday = DutySchedule.WEEKLY.equals(kind) ? draft.weekday() : null;
		List<String> targets = DutyTargets.read(draft.outputTargets());
		String channel = targets.isEmpty() || draft.outputChannel() == null ? "" : draft.outputChannel().strip();
		duty.rewrite(draft.name().strip(), draft.enabled(), kind, Math.max(every, 0), clock, weekday,
				draft.gateAgent().strip(), draft.gatePrompt().strip(), draft.mode(), draft.executorAgent().strip(),
				text(draft.prompt()), text(draft.goal()), text(draft.managerPersona()), channel, DutyTargets.write(targets),
				DutySchedule.next(kind, every, clock, weekday, now));
		String scope = scope(draft.archiveScope());
		List<String> buckets = "buckets".equals(scope) ? DutyTargets.read(draft.archiveBuckets()) : List.of();
		long cursorTime = duty.getArchiveCursorTime();
		long cursorSeq = duty.getArchiveCursorSeq();
		boolean wasOff = !duty.listening();
		if (!"off".equals(scope) && wasOff) {
			WecomArchiveCatalog.Coordinate tip = archive.tip();
			cursorTime = tip.time();
			cursorSeq = tip.seq();
		}
		if ("off".equals(scope)) {
			buckets = List.of();
		}
		duty.listen("buckets".equals(scope) || "all".equals(scope) ? scope : "off", DutyTargets.write(buckets), cursorTime,
				cursorSeq);
	}

	private static String text(String value) {
		return value == null ? "" : value.strip();
	}

	private static DutyView view(DutyEntity duty) {
		return new DutyView(duty.getId(), duty.getName(), duty.isEnabled(), duty.getKind(), duty.getEveryMinutes(),
				duty.getClock(), duty.getWeekday(), duty.getNextRun() == null ? "" : duty.getNextRun().toString(),
				duty.getGateAgent(), duty.getGatePrompt(), duty.getMode(), duty.getExecutorAgent(), duty.getPrompt(),
				duty.getGoal(), duty.getManagerPersona(), duty.getOutputChannel(), DutyTargets.parse(duty.getOutputTargets()),
				duty.getArchiveScope(), DutyTargets.parse(duty.getArchiveBuckets()),
				ArchiveBrief.coordinate(duty.getArchiveCursorTime(), duty.getArchiveCursorSeq()));
	}

	private static RunView run(DutyRunEntity run) {
		return new RunView(run.getId(), run.getStatus(), run.getStartedAt().toString(),
				run.getFinishedAt() == null ? "" : run.getFinishedAt().toString(), run.isGateMet(), run.getGateReason(),
				run.getGateNotes(), run.getOutput(), run.getError(), run.getDelivery());
	}

	public record AgentScript(String body, List<String> skills) {
	}

	public record DutyView(long id, String name, boolean enabled, String kind, int everyMinutes, String clock,
			Integer weekday, String nextRun, String gateAgent, String gatePrompt, String mode, String executorAgent,
			String prompt, String goal, String managerPersona, String outputChannel, List<String> outputTargets,
			String archiveScope, List<String> archiveBuckets, String archiveCursor) {
	}

	public record DutyDraft(String name, boolean enabled, String kind, int everyMinutes, String clock, Integer weekday,
			String gateAgent, String gatePrompt, String mode, String executorAgent, String prompt, String goal,
			String managerPersona, String outputChannel, List<String> outputTargets, String archiveScope,
			List<String> archiveBuckets) {
	}

	public record RunView(long id, String status, String startedAt, String finishedAt, boolean gateMet, String gateReason,
			String gateNotes, String output, String error, String delivery) {
	}

}
