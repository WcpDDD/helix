package dev.helix.duty;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.helix.config.HelixProperties;
import dev.helix.output.OutputChannels;
import dev.helix.wecom.archive.WecomArchiveCatalog;
import dev.helix.wecom.archive.WecomArchiveCatalog.Line;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import jakarta.annotation.PreDestroy;

@Service
public class DutyRunner {

	private static final Logger log = LoggerFactory.getLogger(DutyRunner.class);

	private final DutyService duties;

	private final DutyHands hands;

	private final OutputChannels channels;

	private final WecomArchiveCatalog archive;

	private final Path root;

	private final ExecutorService jobs = Executors.newSingleThreadExecutor(thread -> {
		Thread worker = new Thread(thread, "helix-duty-run");
		worker.setDaemon(true);
		return worker;
	});

	private final ConcurrentHashMap<Long, Object> locks = new ConcurrentHashMap<>();

	public DutyRunner(DutyService duties, DutyHands hands, OutputChannels channels, WecomArchiveCatalog archive,
			HelixProperties properties) {
		this.duties = duties;
		this.hands = hands;
		this.channels = channels;
		this.archive = archive;
		String work = properties.workRoot();
		this.root = Path.of(work == null || work.isBlank() ? System.getProperty("user.home") + "/helix-work" : work)
				.resolve("duties");
	}

	public void fire(DutyEntity duty, Instant now, boolean scheduled) {
		synchronized (locks.computeIfAbsent(duty.getId(), id -> new Object())) {
			if (duties.busy(duty.getId())) {
				throw new ResponseStatusException(HttpStatus.CONFLICT, "这一轮还没结束。");
			}
			DutyRunEntity run = duties.begin(duty, now, scheduled);
			jobs.submit(() -> execute(duty, run.getId()));
		}
	}

	private void execute(DutyEntity duty, long runId) {
		try {
			Path workspace = workspace(duty);
			StringBuilder feed = new StringBuilder();
			DutyService.AgentScript gate = duties.script(duty.getProjectId(), duty.getGateAgent());
			DutyDecision.Verdict verdict = judge(duty, gate, workspace, feed);
			if (!verdict.met()) {
				duties.skip(runId, verdict);
				return;
			}
			duties.running(runId, verdict);
			DutyService.AgentScript executor = duties.script(duty.getProjectId(), duty.getExecutorAgent());
			String output = executeTask(duty, executor, verdict, feed.toString(), workspace);
			duties.done(runId, output);
			deliver(duty, runId, output);
		}
		catch (RuntimeException exception) {
			log.warn("定时任务没有跑完 {} {}", duty.getId(), exception.getMessage());
			duties.fail(runId, exception.getMessage() == null ? "执行失败。" : exception.getMessage());
		}
	}

	private DutyDecision.Verdict judge(DutyEntity duty, DutyService.AgentScript gate, Path workspace, StringBuilder feed) {
		if (!duty.listening()) {
			String judged = hands.judge(DutyBrief.gateSystem(gate.body()), duty.getGatePrompt(), gate.skills(), workspace);
			return DutyDecision.read(judged);
		}
		long time = duty.getArchiveCursorTime();
		long seq = duty.getArchiveCursorSeq();
		List<String> buckets = "all".equals(duty.getArchiveScope()) ? null : DutyTargets.parse(duty.getArchiveBuckets());
		List<Line> window = new ArrayList<>();
		for (int page = 0; page < 80; page++) {
			List<Line> batch = archive.next(time, seq, buckets, 50);
			if (batch.isEmpty()) {
				break;
			}
			window.addAll(batch);
			Line end = batch.get(batch.size() - 1);
			time = end.msgtime();
			seq = end.seq();
			if (batch.size() < 50) {
				break;
			}
		}
		List<Line> rooms = window.stream().filter(line -> line.bucket().startsWith("room:")).toList();
		if (rooms.size() > 30) {
			String file = writeIndex(workspace, rooms);
			String judged = hands.judge(DutyBrief.gateSystem(gate.body()),
					ArchiveBrief.backlog(duty.getGatePrompt(), duty.getArchiveScope(), buckets,
							duty.getArchiveCursorTime(), duty.getArchiveCursorSeq(), rooms, file),
					gate.skills(), workspace);
			duties.cursor(duty.getId(), time, seq);
			feed.append("本轮群消息索引：").append(file)
					.append("\n坐标：").append(ArchiveBrief.coordinate(rooms.get(0).msgtime(), rooms.get(0).seq()))
					.append(" → ").append(ArchiveBrief.coordinate(rooms.get(rooms.size() - 1).msgtime(), rooms.get(rooms.size() - 1).seq()))
					.append("\n共 ").append(rooms.size()).append(" 条群消息。全文在这个文件里，需要原文时按桶和坐标查询。\n");
			return DutyDecision.read(judged);
		}
		String judged = "";
		time = duty.getArchiveCursorTime();
		seq = duty.getArchiveCursorSeq();
		for (int pull = 0; pull < 6; pull++) {
			List<Line> batch = archive.next(time, seq, buckets, 30);
			judged = hands.judge(DutyBrief.gateSystem(gate.body()),
					ArchiveBrief.batch(duty.getGatePrompt(), duty.getArchiveScope(), buckets, time, seq, batch, pull == 5),
					gate.skills(), workspace);
			if (!batch.isEmpty()) {
				Line end = batch.get(batch.size() - 1);
				time = end.msgtime();
				seq = end.seq();
				duties.cursor(duty.getId(), time, seq);
				feed.append(ArchiveBrief.lines(batch)).append('\n');
			}
			if (DutyDecision.wantsPull(judged) && !batch.isEmpty() && pull < 5) {
				continue;
			}
			if (DutyDecision.wantsPull(judged)) {
				judged = hands.judge(DutyBrief.gateSystem(gate.body()), ArchiveBrief.noMore(time, seq), gate.skills(),
						workspace);
			}
			break;
		}
		return DutyDecision.read(judged);
	}

	private String executeTask(DutyEntity duty, DutyService.AgentScript executor, DutyDecision.Verdict verdict, String feed,
			Path workspace) {
		String system = DutyBrief.taskSystem(duty.getMode(), executor.body(), duty.getManagerPersona())
				+ "\n" + DutyBrief.querySystem();
		String message = DutyBrief.taskMessage(duty.getMode(), duty.getPrompt(), duty.getGoal(), verdict, feed);
		String output = "";
		for (int attempt = 0; attempt < 4; attempt++) {
			output = hands.ask(system, message, executor.skills(), workspace);
			ArchiveQuery.Request query = ArchiveQuery.read(output);
			if (query == null) {
				return output;
			}
			List<Line> found = archive.find(query.bucket(), query.afterTime(), query.afterSeq(), query.beforeTime(),
					query.sender(), query.text(), query.limit());
			message = message + "\n\n" + ArchiveBrief.queryResult(found)
					+ "\n还要查就再输出一个 query JSON。不需要再查就直接写出执行结果。";
		}
		return output;
	}

	private void deliver(DutyEntity duty, long runId, String output) {
		try {
			String note = channels.deliver(duty.getOutputChannel(), DutyTargets.parse(duty.getOutputTargets()),
					"**" + duty.getName() + "**\n\n" + output);
			if (!note.isEmpty()) {
				duties.deliver(runId, note);
			}
		}
		catch (RuntimeException exception) {
			log.warn("定时任务结果没有推出去 {} {}", duty.getId(), exception.getMessage());
			duties.deliver(runId, "推送没有发出去。");
		}
	}

	@PreDestroy
	void close() {
		jobs.shutdown();
	}

	private static String writeIndex(Path workspace, List<Line> rooms) {
		Path file = workspace.resolve("archive/messages.tsv");
		StringBuilder text = new StringBuilder();
		for (Line line : rooms) {
			text.append(line.msgtime()).append('\t')
					.append(line.seq()).append('\t')
					.append(line.bucket()).append('\t')
					.append(cell(line.sender())).append('\t')
					.append(cell(line.sentAt())).append('\t')
					.append(cell(clip(line.content()))).append('\n');
		}
		try {
			Files.createDirectories(file.getParent());
			Files.writeString(file, text.toString());
		}
		catch (IOException exception) {
			throw new IllegalStateException("群消息索引没有写出来。");
		}
		return "archive/messages.tsv";
	}

	private static String clip(String value) {
		if (value == null) {
			return "";
		}
		String text = value.strip();
		return text.length() <= 400 ? text : text.substring(0, 400);
	}

	private static String cell(String value) {
		if (value == null || value.isBlank()) {
			return "";
		}
		return value.strip().replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
	}

	private Path workspace(DutyEntity duty) {
		try {
			return Files.createDirectories(root.resolve(String.valueOf(duty.getProjectId())).resolve(String.valueOf(duty.getId())));
		}
		catch (Exception exception) {
			throw new IllegalStateException("定时任务的工作区没有建起来。");
		}
	}

}
