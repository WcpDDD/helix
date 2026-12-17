package dev.helix.wecom.archive;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

import dev.helix.agentkit.HomeObjectStore;
import javax.crypto.Cipher;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class WecomArchivePull {

	private static final int PAGE = 1000;

	private static final int FILES_PER_TICK = 20;

	private final WecomFinanceSdk sdk;

	private final WecomArchiveStore store;

	private final PrivateKey privateKey;

	private final int retainDays;

	private final HomeObjectStore objects;

	private final JsonMapper json = new JsonMapper();

	WecomArchivePull(WecomFinanceSdk sdk, WecomArchiveStore store, PrivateKey privateKey, int retainDays,
			HomeObjectStore objects) {
		this.sdk = sdk;
		this.store = store;
		this.privateKey = privateKey;
		this.retainDays = retainDays;
		this.objects = objects;
	}

	Result once() throws Exception {
		Counts counts = ingest();
		WecomArchiveStore.Expired expired = store.expire(LocalDate.now(WecomArchiveMessages.SHANGHAI), retainDays);
		StringBuilder fileError = new StringBuilder();
		int files = download(fileError) + publishStored(fileError);
		String firstError = counts.firstError();
		if (firstError.isEmpty()) {
			firstError = fileError.toString();
		}
		return new Result(counts.saved(), counts.failed(), expired.days(), expired.keepFrom().toString(), files,
				counts.cursor(), firstError);
	}

	void chatOnly() {
		ingest();
	}

	/** 把这几条还没落地、或落地了还没有公开地址的附件补齐。 */
	void ready(long msgtime, long seq) {
		try {
			WecomArchiveStore.Pending pending = store.findPending(msgtime, seq);
			if (pending != null) {
				oneFile(pending, new StringBuilder());
			}
			for (WecomArchiveStore.Held held : store.files(msgtime, seq)) {
				if (held.objectKey() != null && !held.objectKey().isBlank()) {
					continue;
				}
				Path path = Path.of(held.path());
				if (!Files.isRegularFile(path)) {
					continue;
				}
				String object = publish(held.seq(), held.ord(), held.name(), path);
				if (!object.isEmpty()) {
					store.object(held.msgtime(), seq, held.ord(), object);
				}
			}
		}
		catch (Exception exception) {
			// 这一条附件失败时，消息正文照常给出去。
		}
	}

	private Counts ingest() {
		long seq = 0;
		int saved = 0;
		int failed = 0;
		String firstError = "";
		try {
			seq = store.cursor();
			while (true) {
				JsonNode page = json.readTree(sdk.chatData(seq, PAGE));
				if (page.path("errcode").asInt(0) != 0) {
					throw new IllegalStateException(page.path("errcode").asInt() + " " + page.path("errmsg").asText(""));
				}
				JsonNode batch = page.path("chatdata");
				if (!batch.isArray() || batch.isEmpty()) {
					break;
				}
				long max = seq;
				for (JsonNode item : batch) {
					long itemSeq = item.path("seq").asLong();
					max = Math.max(max, itemSeq);
					try {
						save(itemSeq, item);
						saved++;
					}
					catch (RuntimeException exception) {
						failed++;
						if (firstError.isEmpty()) {
							Throwable cause = exception.getCause() == null ? exception : exception.getCause();
							firstError = cause.getClass().getSimpleName() + " " + cause.getMessage();
						}
					}
				}
				seq = max;
				store.cursor(seq);
				if (batch.size() < PAGE) {
					break;
				}
			}
		}
		catch (Exception exception) {
			if (firstError.isEmpty()) {
				firstError = exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
			}
		}
		return new Counts(saved, failed, seq, firstError);
	}

	private void save(long seq, JsonNode item) {
		String key = new String(rsa(item.path("encrypt_random_key").asText("")), StandardCharsets.US_ASCII);
		JsonNode body = json.readTree(sdk.decrypt(key, item.path("encrypt_chat_msg").asText("")));
		long msgtime = body.path("msgtime").asLong();
		int files = WecomArchiveMessages.attachments(body).isEmpty() ? 0 : -1;
		try {
			store.save(seq, WecomArchiveMessages.bucket(body), body.path("from").asText(""),
					WecomArchiveMessages.sentAt(msgtime), msgtime, body.path("msgtype").asText(""),
					WecomArchiveMessages.content(body), body.toString(), files);
		}
		catch (Exception exception) {
			throw new IllegalStateException("写入失败 seq=" + seq, exception);
		}
	}

	private byte[] rsa(String encoded) {
		try {
			byte[] cipher = java.util.Base64.getDecoder().decode(encoded);
			Cipher rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding");
			rsa.init(Cipher.DECRYPT_MODE, privateKey);
			byte[] plain = rsa.doFinal(cipher);
			int end = plain.length;
			while (end > 0 && plain[end - 1] == 0) {
				end--;
			}
			return end == plain.length ? plain : java.util.Arrays.copyOf(plain, end);
		}
		catch (Exception exception) {
			throw new IllegalStateException("私钥无法解开这条消息", exception);
		}
	}

	private int download(StringBuilder error) {
		int saved = 0;
		long deadline = System.nanoTime() + 45_000_000_000L;
		try {
			for (WecomArchiveStore.Pending message : store.pending(FILES_PER_TICK)) {
				if (saved > 0 && System.nanoTime() > deadline) {
					break;
				}
				saved += oneFile(message, error);
			}
		}
		catch (Exception exception) {
			if (error.isEmpty()) {
				error.append(exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage());
			}
		}
		return saved;
	}

	private int oneFile(WecomArchiveStore.Pending message, StringBuilder error) {
		try {
			List<WecomArchiveMessages.Attachment> attachments = WecomArchiveMessages
					.attachments(json.readTree(message.body()));
			store.clearFiles(message);
			int ord = 0;
			for (WecomArchiveMessages.Attachment attachment : attachments) {
				Path path = store.file(message, ord, attachment.name());
				sdk.download(attachment.sdkfileid(), path);
				String object = publish(message.seq(), ord, attachment.name(), path);
				store.addFile(message, ord, attachment.name(), Files.size(path), path, object);
				ord++;
			}
			store.markDone(message, ord);
			return ord;
		}
		catch (Exception exception) {
			if (error.isEmpty()) {
				String text = exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
				error.append("seq=").append(message.seq()).append(" ").append(text);
			}
			try {
				store.markTry(message);
			}
			catch (Exception ignored) {
				// 失败次数写不进去时，下一轮仍会再试。
			}
			return 0;
		}
	}

	private int publishStored(StringBuilder error) {
		int saved = 0;
		try {
			for (WecomArchiveStore.Held held : store.unpublished(FILES_PER_TICK)) {
				Path path = Path.of(held.path());
				if (!Files.isRegularFile(path)) {
					continue;
				}
				String object = publish(held.seq(), held.ord(), held.name(), path);
				if (object.isEmpty()) {
					continue;
				}
				store.object(held.msgtime(), held.seq(), held.ord(), object);
				saved++;
			}
		}
		catch (Exception exception) {
			if (error.isEmpty()) {
				error.append(exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage());
			}
		}
		return saved;
	}

	private String publish(long seq, int ord, String name, Path path) {
		if (objects == null) {
			return "";
		}
		String suffix = suffix(name);
		String key = "wecom/" + seq + "-" + ord + (suffix.isEmpty() ? "" : "." + suffix);
		return objects.publish(key, path);
	}

	private static String suffix(String name) {
		int dot = name == null ? -1 : name.lastIndexOf('.');
		if (dot < 0 || dot == name.length() - 1) {
			return "";
		}
		String suffix = name.substring(dot + 1).toLowerCase(Locale.ROOT);
		if (!suffix.chars().allMatch(ch -> (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9'))) {
			return "";
		}
		return suffix.length() > 12 ? suffix.substring(0, 12) : suffix;
	}

	record Result(int saved, int failed, int expired, String keepFrom, int files, long cursor, String firstError) {
	}

	private record Counts(int saved, int failed, long cursor, String firstError) {
	}

}
