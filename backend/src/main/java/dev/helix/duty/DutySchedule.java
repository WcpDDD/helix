package dev.helix.duty;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;

/** 定时点。间隔从现在往后推；每天、每周取严格晚于给定时刻的下一次。 */
final class DutySchedule {

	static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

	static final String INTERVAL = "interval";

	static final String DAILY = "daily";

	static final String WEEKLY = "weekly";

	private DutySchedule() {
	}

	static void check(String kind, int everyMinutes, String clock, Integer weekday) {
		if (!INTERVAL.equals(kind) && !DAILY.equals(kind) && !WEEKLY.equals(kind)) {
			throw new IllegalArgumentException("定时方式只接受间隔、每天或每周。");
		}
		if (INTERVAL.equals(kind) && (everyMinutes < 1 || everyMinutes > 7 * 24 * 60)) {
			throw new IllegalArgumentException("间隔要在 1 分钟到 7 天之间。");
		}
		if (!INTERVAL.equals(kind)) {
			parseClock(clock);
		}
		if (WEEKLY.equals(kind) && (weekday == null || weekday < 1 || weekday > 7)) {
			throw new IllegalArgumentException("每周要选一天。");
		}
	}

	static Instant next(String kind, int everyMinutes, String clock, Integer weekday, Instant after) {
		check(kind, everyMinutes, clock, weekday);
		ZonedDateTime now = after.atZone(SHANGHAI);
		if (INTERVAL.equals(kind)) {
			return now.plusMinutes(everyMinutes).toInstant();
		}
		LocalTime time = parseClock(clock);
		if (DAILY.equals(kind)) {
			ZonedDateTime candidate = now.toLocalDate().atTime(time).atZone(SHANGHAI);
			if (!candidate.isAfter(now)) {
				candidate = candidate.plusDays(1);
			}
			return candidate.toInstant();
		}
		DayOfWeek want = DayOfWeek.of(weekday);
		ZonedDateTime candidate = now.toLocalDate().atTime(time).atZone(SHANGHAI);
		int add = (want.getValue() - candidate.getDayOfWeek().getValue() + 7) % 7;
		candidate = candidate.plusDays(add);
		if (!candidate.isAfter(now)) {
			candidate = candidate.plusWeeks(1);
		}
		return candidate.toInstant();
	}

	static boolean due(boolean enabled, Instant nextRun, Instant now) {
		return enabled && nextRun != null && !nextRun.isAfter(now);
	}

	private static LocalTime parseClock(String clock) {
		if (clock == null || clock.isBlank()) {
			throw new IllegalArgumentException("要填写时间，格式是 HH:mm。");
		}
		try {
			LocalTime time = LocalTime.parse(clock.strip());
			if (time.getSecond() != 0 || time.getNano() != 0) {
				throw new IllegalArgumentException("时间只精确到分钟。");
			}
			return time;
		}
		catch (DateTimeParseException exception) {
			throw new IllegalArgumentException("时间格式是 HH:mm。");
		}
	}

}
