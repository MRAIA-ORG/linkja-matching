package org.linkja.matching;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Stores the rows of one input file in one transaction. The file replaces the
 * stored rows of each site and project that it has a valid row for. The caller
 * rolls back when {@link #load} throws.
 */
final class InputFileLoader {

	private static final String TXT_EXTENSION = ".txt";
	private static final String NULL_ENTRY = "NULL";
	private static final int RECORDS_TO_SKIP = 1; // the header line

	// columns of an input row
	private static final int SITEID_IDX = 0;
	private static final int PROJECTID_IDX = 1;
	private static final int PIDHASH_IDX = 2;
	private static final int HASH1_IDX = 3; // hash2 to hash10 follow
	private static final int HASH3_IDX = 5;
	private static final int HASH4_IDX = 6;
	private static final int COLUMNS = 13;
	private static final int LOG_INFO = 0; // the level of a normal log message

	private static final String INSERT_COLUMNS = " (siteId,projectId,pidhash,hash1,hash2,hash3,hash4,hash5,hash6,"
			+ "hash7,hash8,hash9,hash10,globalId) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,0)";

	private InputFileLoader() {
	}

	/** Writes one rejected line, and returns true when the line is in the file. */
	@FunctionalInterface
	interface InvalidRowWriter {
		boolean write(String badFile, String line);
	}

	@FunctionalInterface
	interface LogWriter {
		void write(int level, String message, boolean echoConsole);
	}

	private record SiteProjectKey(String siteId, String projectId) {
	}

	/** The prior rows that one file removed for one site and project. */
	record Replacement(String siteId, String projectId, int inclusionRemoved, int exclusionRemoved) {
		int totalRemoved() {
			return inclusionRemoved + exclusionRemoved;
		}

		String logMessage() {
			return "replaced prior rows for site " + siteId + ", project " + projectId + ": removed " + totalRemoved()
					+ " row(s) (" + inclusionRemoved + " from InclusionPatients, " + exclusionRemoved
					+ " from ExclusionPatients)";
		}
	}

	record Result(int recordsRead, List<Replacement> replacements) {
	}

	static Result load(Connection db, String inputFile, String invalidDataFile, InvalidRowWriter badWriter,
			LogWriter log) throws IOException, SQLException {
		List<String[]> exclusionPats = new ArrayList<>(); // holds exclusion pats of this file
		Map<SiteProjectKey, Replacement> cleared = new LinkedHashMap<>();
		int recordsRead = 0;
		int storedCount = 0; // rows that the inserts stored for matching
		int invalidCount = 0; // rows written to the .bad file
		String delimiter = inputFile.endsWith(TXT_EXTENSION) ? "\\|" : ",";

		try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(inputFile), "UTF-8"))) {
			db.setAutoCommit(false); // one commit for the whole file

			try (PreparedStatement deleteIncluded = db.prepareStatement(
					"DELETE FROM InclusionPatients WHERE siteId = ? AND projectId = ?");
					PreparedStatement deleteExcluded = db.prepareStatement(
							"DELETE FROM ExclusionPatients WHERE siteId = ? AND projectId = ?");
					PreparedStatement insert = db.prepareStatement(
							"INSERT INTO InclusionPatients" + INSERT_COLUMNS)) {
				String line = null;
				while ((line = br.readLine()) != null) { // read until end of file
					recordsRead++;
					if (recordsRead <= RECORDS_TO_SKIP) {
						System.out.println("skipping record " + recordsRead);
						continue;
					}
					String lineIn = line.trim().replaceAll("\\s+", " "); // reduce multiple spaces to single space
					String[] splitLine = lineIn.split(delimiter, -1); // -1 means even blanks at end

					// site id, project id and pidhash must be filled in. The single | reads all
					// three columns, so a line that is too short stops the file.
					if (isMissing(splitLine[SITEID_IDX]) | isMissing(splitLine[PROJECTID_IDX])
							| isMissing(splitLine[PIDHASH_IDX])) {
						if (badWriter.write(invalidDataFile, lineIn)) { // write out bad data for later
							invalidCount++;
						}
						continue; // skip to next record
					}
					HashFormCheck.check(splitLine, PIDHASH_IDX, recordsRead); // a wrong value stops the file
					upperCaseHashes(splitLine);

					// Before the exclusion check, so a file with only excluded rows also replaces.
					SiteProjectKey key = new SiteProjectKey(splitLine[SITEID_IDX], splitLine[PROJECTID_IDX]);
					if (!cleared.containsKey(key)) {
						cleared.put(key, new Replacement(key.siteId(), key.projectId(),
								delete(deleteIncluded, key), delete(deleteExcluded, key)));
					}

					// check if patient should be excluded from matching
					if (isMissing(splitLine[HASH3_IDX]) && isMissing(splitLine[HASH4_IDX])) {
						exclusionPats.add(splitLine);
						continue; // skip to next record
					}
					storedCount += insertRow(insert, splitLine);
					if ((recordsRead % 10000) == 0) {
						log.write(LOG_INFO, recordsRead + " records read", true);
					}
				}
			}
			System.out.println("after commitCount: " + storedCount);
		}

		log.write(LOG_INFO, "storing " + exclusionPats.size() + " exclusion patient(s)", true);
		int excludedCount = 0; // rows that the inserts stored for exclusion
		try (PreparedStatement insert = db.prepareStatement("INSERT INTO ExclusionPatients" + INSERT_COLUMNS)) {
			for (String[] splitLine : exclusionPats) {
				excludedCount += insertRow(insert, splitLine);
			}
		}

		int dataRows = Math.max(recordsRead - RECORDS_TO_SKIP, 0);
		if (dataRows != storedCount + invalidCount + excludedCount) {
			throw new IllegalStateException(dataRows + " data rows, but " + storedCount + " stored for matching, "
					+ invalidCount + " written to the .bad file and " + excludedCount + " held for exclusion");
		}
		db.commit();
		db.setAutoCommit(true);
		return new Result(recordsRead, List.copyOf(cleared.values()));
	}

	private static boolean isMissing(String value) {
		return value.isEmpty() || value.equals(NULL_ENTRY);
	}

	/** The match rules compare hash values as text, so each value is stored in one letter case. */
	private static void upperCaseHashes(String[] row) {
		for (int column = PIDHASH_IDX; column < Math.min(row.length, COLUMNS); column++) {
			row[column] = row[column].toUpperCase(Locale.ROOT);
		}
	}

	private static int delete(PreparedStatement statement, SiteProjectKey key) throws SQLException {
		statement.setString(1, key.siteId());
		statement.setString(2, key.projectId());
		return statement.executeUpdate();
	}

	/** A short row throws here, which stops the file. */
	private static int insertRow(PreparedStatement insert, String[] row) throws SQLException {
		insert.setString(1, row[SITEID_IDX]);
		insert.setString(2, row[PROJECTID_IDX]);
		insert.setString(3, row[PIDHASH_IDX]);
		for (int column = HASH1_IDX; column < COLUMNS; column++) {
			insert.setString(column + 1, row[column]);
		}
		return insert.executeUpdate();
	}
}
