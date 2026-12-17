package dev.helix.wecom.archive;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "helix.wecom.archive")
public record WecomArchiveProperties(Boolean enabled, String corpId, String secret, String privateKey, String library,
		String cert, String database, Integer retainDays) {

	public boolean on() {
		return Boolean.TRUE.equals(enabled) && present(corpId) && present(secret) && present(privateKey)
				&& present(library);
	}

	public int days() {
		return retainDays == null || retainDays < 1 ? 7 : retainDays;
	}

	public String databaseFile() {
		return present(database) ? database : "wecom-archive.db";
	}

	public String certFile() {
		return cert == null ? "" : cert;
	}

	private static boolean present(String value) {
		return value != null && !value.isBlank();
	}

}
