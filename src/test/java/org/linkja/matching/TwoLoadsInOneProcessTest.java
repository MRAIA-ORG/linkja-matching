package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Checks that two consecutive loads followed by one match inside one JVM
 * process keep every row from both loads and match them cleanly. Guards static
 * {@link GlobalMatchSqlite} fields (such as file filters, database connection,
 * and temp-table flags) across consecutive loads in the same process.
 */
class TwoLoadsInOneProcessTest {

	private static final String HEADER = "siteid,projectid,PIDHASH,hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10";

	// invented values, 64 hex digits
	private static final String P1 = "11".repeat(32);
	private static final String P2 = "22".repeat(32);
	private static final String P3 = "33".repeat(32);
	private static final String P4 = "44".repeat(32);
	private static final String SHARED_H1 = "A1".repeat(32);
	private static final String UNIQUE_H2 = "A2".repeat(32);
	private static final String UNIQUE_H3 = "A3".repeat(32);
	private static final String U1 = "B1".repeat(32);
	private static final String U2 = "B2".repeat(32);
	private static final String U3 = "B3".repeat(32);
	private static final String U4 = "B4".repeat(32);

	@TempDir
	Path root;

	@Test
	void twoConsecutiveLoadsAndOneMatchInOneProcessMatchRowsAcrossBothLoads() throws Exception {
		createProject(root);
		writeInput(root, "hashes_1.csv",
				row("001", "Proj", P1, SHARED_H1, U1),
				row("001", "Proj", P3, UNIQUE_H2, U3));
		writeInput(root, "hashes_2.csv",
				row("002", "Proj", P2, SHARED_H1, U2),
				row("002", "Proj", P4, UNIQUE_H3, U4));

		// First load overrides the static prefix to hashes_1; second load relies on config prefix hashes.
		new GlobalMatchSqlite(root.toString(), 0).processInputFiles(1, "hashes_1", ".csv");
		new GlobalMatchSqlite(root.toString(), 0).processInputFiles(1, "", "");
		new GlobalMatchSqlite(root.toString(), 0).runMatchRules(2, new ArrayList<>(List.of(0)));

		Map<String, Integer> rows = globalMatchRows(root.resolve("data/matching.db"));
		String seedLine = Files.readString(root.resolve("config/global-match-globalId.txt"));

		assertAll(
				() -> assertTrue(Files.isRegularFile(root.resolve("data/processed/hashes_1.csv"))),
				() -> assertTrue(Files.isRegularFile(root.resolve("data/processed/hashes_2.csv"))),
				() -> assertEquals(List.of(P1, P2, P3, P4), List.copyOf(rows.keySet())),
				() -> assertTrue(rows.values().stream().allMatch(id -> id > 0), "all IDs should be positive: " + rows),
				() -> assertEquals(rows.get(P1), rows.get(P2), "rows from load 1 and load 2 should share a Global ID"),
				() -> assertNotEquals(rows.get(P1), rows.get(P3)),
				() -> assertNotEquals(rows.get(P1), rows.get(P4)),
				() -> assertNotEquals(rows.get(P3), rows.get(P4)),
				() -> assertTrue(seedLine.startsWith("3 | "), "expected ending seed 3, got: " + seedLine));
	}

	private static void createProject(Path projectRoot) throws Exception {
		Path data = Files.createDirectories(projectRoot.resolve("data"));
		Files.createDirectories(data.resolve("input"));
		Files.createDirectories(data.resolve("processed"));
		Files.createDirectories(data.resolve("output"));
		Path config = Files.createDirectories(projectRoot.resolve("config"));
		Files.write(config.resolve("global-match.properties"), List.of(
				"InputFilesDirectory=%ProjectRoot%/data/input",
				"OutputFilesDirectory=%ProjectRoot%/data/output",
				"ProcessedFilesDirectory=%ProjectRoot%/data/processed",
				"DbDirectory=%ProjectRoot%/data/",
				"DbName=matching.db",
				"InputFileNamePrefix=hashes",
				"InputFileNameSuffix=.csv",
				"MatchingRules=0"));
		Files.write(config.resolve("global-match-globalId.txt"), List.of("0 | start"));
		createTables(data.resolve("matching.db"));
	}

	private static void writeInput(Path projectRoot, String fileName, String... rows) throws IOException {
		List<String> lines = new ArrayList<>();
		lines.add(HEADER);
		lines.addAll(List.of(rows));
		Files.write(projectRoot.resolve("data/input").resolve(fileName), lines);
	}

	private static String row(String site, String project, String pid, String hash1, String hash4) {
		return site + "," + project + "," + pid + "," + hash1 + ",,," + hash4 + ",,,,,,";
	}

	private static Map<String, Integer> globalMatchRows(Path dbPath) throws SQLException {
		Map<String, Integer> rows = new LinkedHashMap<>();
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
				Statement s = db.createStatement();
				ResultSet rs = s.executeQuery("SELECT pidhash, globalId FROM GlobalMatch ORDER BY pidhash")) {
			while (rs.next()) {
				rows.put(rs.getString(1), rs.getInt(2));
			}
		}
		return rows;
	}

	private static void createTables(Path dbFile) throws Exception {
		String ddl;
		try (InputStream in = TwoLoadsInOneProcessTest.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
			ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
				Statement statement = db.createStatement()) {
			for (String sql : ddl.split(";")) {
				if (sql.trim().toUpperCase().startsWith("CREATE")) {
					statement.execute(sql);
				}
			}
		}
	}
}
