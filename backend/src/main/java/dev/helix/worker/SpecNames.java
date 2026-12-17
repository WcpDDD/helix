package dev.helix.worker;

public final class SpecNames {

	private SpecNames() {
	}

	public static String directory(int issueNumber) {
		return "openspec/changes/issue-" + issueNumber;
	}

}
