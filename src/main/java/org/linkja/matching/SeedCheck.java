package org.linkja.matching;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Reads the Global ID seed file, parses seed options, and checks that the
 * database holds no negative ID or ID above it.
 */
final class SeedCheck {

	record State(AtomicInteger globalId, String error, String reportError, Throwable cause, boolean fromOverride) {
	}

	private SeedCheck() {
	}

	static String failureMessage(String path, Throwable cause) {
		return "seed file step failed for file " + path + ": " + cause;
	}

	static State read(String path, String delimPipe) {
		try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(path)))) {
			String line = br.readLine();
			if (line == null || line.trim().isEmpty()) {
				throw new IOException("seed file is empty");
			}
			int pipeIndex = line.indexOf(delimPipe);
			if (pipeIndex < 0) {
				throw new IllegalArgumentException("missing '" + delimPipe + "' in seed line");
			}
			int seed = Integer.valueOf(line.substring(0, pipeIndex).trim());
			if (seed < 0) {
				String error = negativeSeedMessage(path, seed);
				return new State(null, error, error, null, false);
			}
			return new State(new AtomicInteger(seed), null, null, null, false);
		} catch (IOException | RuntimeException e) {
			String error = failureMessage(path, e);
			String reportError = Files.notExists(Path.of(path), LinkOption.NOFOLLOW_LINKS)
					? missingSeedReportMessage(path)
					: error;
			return new State(null, error, reportError, e, false);
		}
	}

	private static String negativeSeedMessage(String path, int seed) {
		return "seed file step failed for file " + path + ": seed is negative (" + seed + ")."
				+ " Run the match step with a seed above 0 (--seed, or the seed box in the window)."
				+ " Use a seed no lower than the highest Global ID already used."
				+ " Check the highest Global ID in any earlier report and the highest number on a \"Global Id ending seed\" line in the match logs."
				+ " Always replace all earlier reports, because the match step gives new Global IDs."
				+ " New Global IDs can repeat earlier ones when no such seed is left below "
				+ Integer.MAX_VALUE + ".";
	}

	private static String missingSeedReportMessage(String path) {
		return "report step failed: seed file " + path
				+ " does not exist. Run the match step with a seed above 0."
				+ " Use a seed no lower than the highest Global ID already used."
				+ " Check earlier reports or the highest number on a \"Global Id ending seed\" line in the match logs.";
	}

	static String stepError(State state) {
		return state == null ? null : state.error();
	}

	static String reportError(State state) {
		return state == null ? null : state.reportError();
	}

	static State override(State current, int idSeed) {
		if (idSeed > 0) {
			return new State(new AtomicInteger(idSeed), null, null, null, true);
		}
		return current;
	}

	/**
	 * Parses a seed value after trimming spaces at both ends.
	 * Accepts whole numbers from 0 to 2147483647 (0 means use the seed file).
	 */
	static int parseSeed(String label, String value) {
		String trimmed = value.strip();
		if (trimmed.isEmpty()) {
			throw new IllegalArgumentException(
					"Invalid " + label + ": \"" + value + "\" (empty; enter a whole number from 0 to "
							+ Integer.MAX_VALUE + ")");
		}
		if (!trimmed.matches("[0-9]+")) {
			throw new IllegalArgumentException(
					"Invalid " + label + ": \"" + value + "\" (enter a whole number from 0 to "
							+ Integer.MAX_VALUE + ")");
		}
		try {
			return Integer.parseInt(trimmed);
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(
					"Invalid " + label + ": \"" + value + "\" (out of range; enter a whole number from 0 to "
							+ Integer.MAX_VALUE + ")",
					e);
		}
	}

	static String checkDatabase(Connection db, State state, int lastUsedId) throws SQLException {
		try (PreparedStatement stmt = db.prepareStatement(
				"SELECT COALESCE(MIN(globalId), 0), COALESCE(MAX(globalId), 0) FROM GlobalMatch");
				ResultSet rs = stmt.executeQuery()) {
			rs.next();
			int lowestId = rs.getInt(1);
			if (lowestId < 0) {
				return "report step failed: GlobalMatch holds a negative Global ID (" + lowestId
						+ "). Run the match step with a new seed above 0 (--seed, or the seed box in the window)."
						+ " The new Global IDs can repeat IDs from earlier reports, so replace all earlier reports with new reports.";
			}
			int highestId = rs.getInt(2);
			if (highestId > lastUsedId) {
				boolean overridden = state != null && state.fromOverride();
				return "report step failed: highest Global ID in GlobalMatch (" + highestId
						+ ") is higher than the last used ID (" + lastUsedId + ")"
						+ (overridden ? "; the --seed value is too low" : "")
						+ ". Run the match step again.";
			}
			return null;
		}
	}
}
