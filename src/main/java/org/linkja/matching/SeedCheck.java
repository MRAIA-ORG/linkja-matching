package org.linkja.matching;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Reads the Global ID seed file and checks that the database holds no ID above it.
 */
final class SeedCheck {

	record State(AtomicInteger globalId, String error, Throwable cause, boolean fromOverride) {
	}

	private SeedCheck() {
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
				throw new IllegalArgumentException("seed must be 0 or greater: " + seed);
			}
			return new State(new AtomicInteger(seed), null, null, false);
		} catch (IOException | RuntimeException e) {
			return new State(null, "seed file step failed for file " + path + ": " + e, e, false);
		}
	}

	static State override(State current, int idSeed) {
		if (idSeed > 0) {
			return new State(new AtomicInteger(idSeed), null, null, true);
		}
		return current;
	}

	static String checkDatabase(Connection db, State state, int lastUsedId) throws SQLException {
		try (PreparedStatement stmt = db.prepareStatement("SELECT COALESCE(MAX(globalId), 0) FROM GlobalMatch");
				ResultSet rs = stmt.executeQuery()) {
			rs.next();
			int highestId = rs.getInt(1);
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
