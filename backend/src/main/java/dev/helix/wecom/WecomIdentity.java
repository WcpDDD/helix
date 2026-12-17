package dev.helix.wecom;

import dev.helix.auth.GitlabUser;

final class WecomIdentity {

	private WecomIdentity() {
	}

	static String caller(String wecomUserId, String gitlabUsername, String ldapGitlabUsername) {
		if (present(gitlabUsername)) {
			return gitlabUsername.strip();
		}
		if (present(ldapGitlabUsername)) {
			return ldapGitlabUsername.strip();
		}
		return wecomUserId == null ? "" : wecomUserId.strip();
	}

	static long externalId(String wecomUserId) {
		long hash = wecomUserId.hashCode() & 0xffffffffL;
		return hash == 0 ? -1L : -hash;
	}

	static GitlabUser room(String chatId) {
		String id = "room:" + (chatId == null ? "" : chatId.strip());
		return new GitlabUser(externalId(id), id, id, "");
	}

	static String speaker(String wecomUserId, String username, String name) {
		return "当前发送人：" + person(wecomUserId, username, name);
	}

	static String person(String wecomUserId, String username, String name) {
		String id = wecomUserId == null ? "" : wecomUserId.strip();
		String login = username == null ? "" : username.strip();
		String display = name == null ? "" : name.strip();
		String who = !display.isEmpty() ? display : !login.isEmpty() ? login : id;
		boolean loginDiffers = !login.isEmpty() && !login.equals(who);
		boolean idDiffers = !id.isEmpty() && !id.equals(who) && !id.equals(login);
		if (!loginDiffers && !idDiffers) {
			return who;
		}
		StringBuilder line = new StringBuilder(who).append('（');
		if (loginDiffers) {
			line.append(login);
		}
		if (idDiffers) {
			if (loginDiffers) {
				line.append('，');
			}
			line.append(id);
		}
		return line.append('）').toString();
	}

	private static boolean present(String value) {
		return value != null && !value.isBlank();
	}

}
