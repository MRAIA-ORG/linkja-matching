package org.linkja.matching;

/**
 * Formats one comma-separated report line.
 * Puts a single quote before a site ID or project ID that starts with a formula character.
 * A spreadsheet program then shows the value as text and does not run it.
 * Quotes values that contain a comma, a carriage return or a line feed, or start with a double quote.
 * Keeps every other value unchanged.
 */
final class ReportLineFormat {

	private static final String FORMULA_START = "=+-@\t\r";

	private ReportLineFormat() {
	}

	/** Formats one report line from siteId, projectId, pidhash, and globalId. */
	static String formatRow(String siteId, String projectId, String pidhash, int globalId) {
		return formatField(siteId) + "," + formatField(projectId) + "," + pidhash + "," + globalId;
	}

	/**
	 * Puts a single quote before a value that starts with a formula character.
	 * If the value is already inside valid CSV quotes, the single quote goes inside them.
	 * Otherwise, quotes values that contain a comma, a carriage return or a line feed,
	 * or start with a double quote, and doubles each double quote inside.
	 * Keeps every other value unchanged.
	 */
	static String formatField(String value) {
		if (value == null) {
			return "null";
		}
		if (isAlreadyQuoted(value)) {
			return isFormulaStart(value.charAt(1)) ? "\"'" + value.substring(1) : value;
		}
		String text = !value.isEmpty() && isFormulaStart(value.charAt(0)) ? "'" + value : value;
		// A carriage return or a line feed outside CSV quotes ends the line, and the text after it starts a new cell.
		if (text.indexOf(',') < 0 && text.indexOf('\r') < 0 && text.indexOf('\n') < 0 && !text.startsWith("\"")) {
			return text;
		}
		return "\"" + text.replace("\"", "\"\"") + "\"";
	}

	private static boolean isFormulaStart(char first) {
		return FORMULA_START.indexOf(first) >= 0;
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
