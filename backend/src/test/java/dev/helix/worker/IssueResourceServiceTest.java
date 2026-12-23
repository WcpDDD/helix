package dev.helix.worker;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class IssueResourceServiceTest {

	@Test
	void onlyOnlineAndClosedTasksReleaseResources() {
		assertThat(IssueResourceService.finished("已上线")).isTrue();
		assertThat(IssueResourceService.finished("已关闭")).isTrue();
		assertThat(IssueResourceService.finished("已驳回")).isFalse();
		assertThat(IssueResourceService.finished("实现中")).isFalse();
		assertThat(IssueResourceService.finished(null)).isFalse();
	}

}
