package org.linkja.matching;

/**
 * Formats one comma-separated report line.
 * Keeps already-quoted site IDs and project IDs unchanged.
 * Quotes values that contain a comma or start with a double quote.
 * Keeps every other value unchanged.
 */
final class ReportLineFormat {

	private ReportLineFormat() {
	}

	/** Formats one report line from siteId, projectId, pidhash, and globalId. */
	static String formatRow(String siteId, String projectId, String pidhash, int globalId) {
		return formatField(siteId) + "," + formatField(projectId) + "," + pidhash + "," + globalId;
	}

	/**
	 * Keeps a value unchanged when it is already inside valid CSV quotes.
	 * Otherwise, quotes values that contain a comma or start with a double quote,
	 * and doubles each double quote inside.
	 * Keeps every other value unchanged.
	 */
	static String formatField(String value) {
		if (value == null) {
			return "null";
		}
		if (isAlreadyQuoted(value)) {
			return value;
		}
		if (value.indexOf(',') < 0 && !value.startsWith("\"")) {
			return value;
		}
		return "\"" + value.replace("\"", "\"\"") + "\"";
	}

	private static boolean isAlreadyQuoted(String value) {
		if (value.length() < 2 || value.charAt(0) != '"' || value.charAt(value.length() - 1) != '"') {
			return false;
		}
		for (int i = 1; i < value.length() - 1; i++) {
			if (value.charAt(i) == '"') {
				if (i + 1 >= value.length() - 1 || value.charAt(i + 1) != '"') {
					return false;
				}
				i++;
			}
		}
		return true;
	}
}
