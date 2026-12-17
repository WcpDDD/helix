package dev.helix.duty;

import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.web.server.ResponseStatusException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;

@Component
public class DutyScheduler {

	private static final Logger log = LoggerFactory.getLogger(DutyScheduler.class);

	private final DutyService duties;

	private final DutyRunner runner;

	private final ScheduledExecutorService executor;

	private final AtomicBoolean running = new AtomicBoolean(false);

	public DutyScheduler(DutyService duties, DutyRunner runner) {
		this.duties = duties;
		this.runner = runner;
		this.executor = Executors.newSingleThreadScheduledExecutor(thread -> {
			Thread worker = new Thread(thread, "helix-duty");
			worker.setDaemon(true);
			return worker;
		});
		executor.scheduleWithFixedDelay(this::tick, 20, 20, TimeUnit.SECONDS);
	}

	void tick() {
		if (!running.compareAndSet(false, true)) {
			return;
		}
		try {
			Instant now = Instant.now();
			for (DutyEntity duty : duties.due(now)) {
				try {
					runner.fire(duty, now, true);
				}
				catch (ResponseStatusException busy) {
					continue;
				}
			}
		}
		catch (RuntimeException exception) {
			log.warn("定时任务这一轮没有扫完 {}", exception.getMessage());
		}
		finally {
			running.set(false);
		}
	}

	@PreDestroy
	void close() {
		executor.shutdown();
	}

}
