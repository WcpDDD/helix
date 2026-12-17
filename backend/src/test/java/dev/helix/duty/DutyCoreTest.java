package dev.helix.duty;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DutyCoreTest {

	private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

	@Test
	void dailyPicksTheNextClockAndWeeklySkipsToTheChosenDay() {
		Instant mondayMorning = LocalDateTime.of(2026, 11, 30, 9, 0).atZone(SHANGHAI).toInstant();

		Instant laterToday = DutySchedule.next("daily", 0, "18:00", null, mondayMorning);
		Instant tomorrow = DutySchedule.next("daily", 0, "08:00", null, mondayMorning);
		Instant nextMonday = DutySchedule.next("weekly", 0, "09:00", 1, mondayMorning);

		assertThat(laterToday).isEqualTo(LocalDateTime.of(2026, 11, 30, 18, 0).atZone(SHANGHAI).toInstant());
		assertThat(tomorrow).isEqualTo(LocalDateTime.of(2026, 12, 1, 8, 0).atZone(SHANGHAI).toInstant());
		assertThat(nextMonday).isEqualTo(LocalDateTime.of(2026, 12, 7, 9, 0).atZone(SHANGHAI).toInstant());
		assertThat(DutySchedule.due(true, laterToday, mondayMorning)).isFalse();
		assertThat(DutySchedule.due(true, mondayMorning, laterToday)).isTrue();
		assertThat(DutySchedule.due(false, mondayMorning, laterToday)).isFalse();
	}

	@Test
	void intervalAndBrokenClockAreRejected() {
		Instant now = Instant.parse("2026-11-30T01:00:00Z");

		assertThat(DutySchedule.next("interval", 15, "", null, now)).isEqualTo(now.plusSeconds(15 * 60));
		assertThatThrownBy(() -> DutySchedule.check("daily", 0, "25:00", null)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> DutySchedule.check("weekly", 0, "09:00", 0)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void gateVerdictKeepsReasonAndNotesAndRefusesProse() {
		DutyDecision.Verdict met = DutyDecision.read("""
				看完了。
				{"met":true,"reason":"群里有未回复的问题","notes":"最后一条在 16:40"}
				""");
		DutyDecision.Verdict prose = DutyDecision.read("我觉得可以跑");

		assertThat(met.met()).isTrue();
		assertThat(met.reason()).isEqualTo("群里有未回复的问题");
		assertThat(met.notes()).isEqualTo("最后一条在 16:40");
		assertThat(prose.met()).isFalse();
		assertThat(prose.reason()).isEqualTo("判断没有给出可执行的结论。");
		assertThat(prose.notes()).contains("我觉得可以跑");
	}

	@Test
	void goalModeUsesTheManagerPersonaAndPromptModeUsesThePrompt() {
		DutyDecision.Verdict verdict = new DutyDecision.Verdict(true, "有新消息", "来自反馈群");

		String goalSystem = DutyBrief.taskSystem("goal", "执行 agent 的正文", "你是值班 manager。");
		String promptSystem = DutyBrief.taskSystem("prompt", "按清单回复。", "");

		assertThat(goalSystem).contains("你是值班 manager。").doesNotContain("按清单回复");
		assertThat(promptSystem).contains("按清单回复。");
		assertThat(DutyBrief.taskMessage("goal", "", "把未回复的问题处理完", verdict)).contains("目标：把未回复的问题处理完")
				.contains("有新消息").contains("来自反馈群");
		assertThat(DutyBrief.taskMessage("prompt", "只回复最新一条", "", verdict)).contains("只回复最新一条");
		assertThat(DutyBrief.taskMessage("prompt", "只回复最新一条", "", verdict, "坐标 2026-11-30 16:43:19 / seq 12\n桶 room:wr")).contains("桶 room:wr");
	}

	@Test
	void pullAsksForTheNextBatchUntilTheVerdictArrives() {
		assertThat(DutyDecision.wantsPull("{\"pull\":true}")).isTrue();
		assertThat(DutyDecision.wantsPull("{\"pull\":true,\"met\":false,\"reason\":\"没有新消息\",\"notes\":\"\"}")).isFalse();
		assertThat(DutyDecision.read("{\"met\":true,\"reason\":\"有未回复\",\"notes\":\"坐标起点，桶 room:wr，原文在吗\"}").notes())
				.contains("桶 room:wr");
		assertThat(ArchiveQuery.read("{\"query\":{\"bucket\":\"room:wr\",\"afterTime\":5,\"afterSeq\":9,\"text\":\"在吗\"}}").bucket())
				.isEqualTo("room:wr");
		assertThat(ArchiveQuery.read("判断完成，不查了")).isNull();
	}

	@Test
	void emptyTargetsStayEmpty() {
		assertThat(DutyTargets.read(null)).isEmpty();
		assertThat(DutyTargets.read(List.of(" ", "wr1", "wr1"))).containsExactly("wr1");
		assertThat(DutyTargets.parse("")).isEmpty();
		assertThat(DutyTargets.parse(DutyTargets.write(List.of("wr1")))).containsExactly("wr1");
	}

}
