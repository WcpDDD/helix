package dev.helix.wecom.archive;

import java.nio.file.Path;
import java.security.PrivateKey;
import java.util.List;

import dev.helix.agentkit.HomeObjectStore;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "helix.wecom.archive.enabled", havingValue = "true")
public class WecomArchiveJob {

	private static final Logger log = LoggerFactory.getLogger(WecomArchiveJob.class);

	private final WecomArchiveProperties properties;

	private final HomeObjectStore objects;

	private WecomArchiveStore store;

	private WecomFinanceSdk sdk;

	private WecomArchivePull pull;

	public WecomArchiveJob(WecomArchiveProperties properties, HomeObjectStore objects) {
		this.properties = properties;
		this.objects = objects;
	}

	public synchronized boolean catchUp() {
		if (!properties.on()) {
			return false;
		}
		try {
			open();
			pull.chatOnly();
		}
		catch (Exception exception) {
			log.warn("会话存档补齐失败 {}", exception.getMessage());
		}
		return true;
	}

	/** 窗口里的附件先落到对象存储，再把可打开的地址交给这一轮。 */
	public synchronized void materialize(List<WecomArchiveCatalog.Line> lines) {
		if (!properties.on() || lines == null || lines.isEmpty()) {
			return;
		}
		try {
			open();
			for (WecomArchiveCatalog.Line line : lines) {
				pull.ready(line.msgtime(), line.seq());
			}
		}
		catch (Exception exception) {
			log.warn("会话附件没有备好 {}", exception.getMessage());
		}
	}

	@Scheduled(fixedDelay = 60_000, initialDelay = 5_000)
	public synchronized void pull() {
		if (!properties.on()) {
			return;
		}
		try {
			open();
			WecomArchivePull.Result result = pull.once();
			log.info("会话存档 saved={} failed={} files={} expiredDays={} keepFrom={} cursor={} {}", result.saved(),
					result.failed(), result.files(), result.expired(), result.keepFrom(), result.cursor(),
					result.firstError());
		}
		catch (Exception exception) {
			log.warn("会话存档拉取失败 {}", exception.getMessage());
		}
	}

	private void open() throws Exception {
		if (pull != null) {
			return;
		}
		PrivateKey key = WecomArchiveKeys.read(Path.of(properties.privateKey()));
		store = new WecomArchiveStore(Path.of(properties.databaseFile()));
		sdk = WecomFinanceSdk.open(properties.library(), properties.corpId(), properties.secret(), properties.certFile());
		pull = new WecomArchivePull(sdk, store, key, properties.days(), objects);
	}

}
