package dev.helix.wecom.archive;

import java.time.LocalDate;

/** 按上海日历日滚动。保留今天在内的 retainDays 天，更早的那一天整日丢掉。 */
final class WecomArchiveRetention {

	private WecomArchiveRetention() {
	}

	static LocalDate oldestKept(LocalDate today, int retainDays) {
		int days = retainDays < 1 ? 7 : retainDays;
		return today.minusDays(days - 1L);
	}

	static boolean drop(LocalDate day, LocalDate today, int retainDays) {
		return day.isBefore(oldestKept(today, retainDays));
	}

}
