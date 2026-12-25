package org.linkja.matching;

import java.util.regex.Pattern;

/**
 * Checks that the pidhash and hash columns of one input row have a known form.
 * The messages name the line and the column, and never the value.
 */
final class HashFormCheck {

	private static final int HASH_COLUMNS = 10;
	// 64 or 128 ASCII hex characters
	private static final Pattern HEX = Pattern.compile("(?:[0-9A-Fa-f]{64}){1,2}");

	private HashFormCheck() {
	}

	/**
	 * @param row the cells of one line. hash1 to hash10 follow pidhash.
	 * @throws IllegalArgumentException at the first column with an unknown form
	 */
	static void check(String[] row, int pidhashColumn, int lineNumber) {
		if (!HEX.matcher(row[pidhashColumn]).matches()) {
			throw unknownForm("pidhash", lineNumber);
		}
		// A short row has fewer cells. The load step stops at that row later.
		for (int i = 1; i <= HASH_COLUMNS && pidhashColumn + i < row.length; i++) {
			String value = row[pidhashColumn + i];
			if (!value.isEmpty() && !value.equals("NULL") && !HEX.matcher(value).matches()) {
				throw unknownForm("hash" + i, lineNumber);
			}
		}
	}

	private static IllegalArgumentException unknownForm(String column, int lineNumber) {
		return new IllegalArgumentException("line " + lineNumber + ": column " + column + " has an unknown hash form");
	}
}
