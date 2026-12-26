package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * Checks that {@link GlobalMatchSqlite#GlobalMatchSqlite(String, Integer)}
 * applies a positive seed override directly (the window Match button path,
 * without calling {@code main}), and keeps the seed file value when the seed
 * argument is 0.
 */
class GlobalMatchConstructorSeedTest {

	private static final String HEADER = "siteid,projectid,PIDHASH,hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10";

	// invented values, 64 hex digits
	private static final String P1 = "51".repeat(32);
	private static final String P2 = "52".repeat(32);
	private static final String P3 = "53".repeat(32);
	private static final String H1 = "D1".repeat(32);
	private static final String H2 = "D2".repeat(32);
	private static final String U1 = "E1".repeat(32);
	private static final String U2 = "E2".repeat(32);
	private static final String U3 = "E3".repeat(32);

	@TempDir
	Path root;

	@Test
	void positiveConstructorSeedOverridesSeedFileWithoutMain() throws Exception {
		Path project = createProject(root.resolve("overrideSeed"), "8 | start");
		writeInput(project, "hashes_001.csv",
				row("001", "Proj", P1, H1, U1),
				row("001", "Proj", P2, H1, U2),
				row("001", "Proj", P3, H2, U3));

		new GlobalMatchSqlite(project.toString(), 0).processInputFiles(1, "hashes", ".csv");
		new GlobalMatchSqlite(project.toString(), 500).runMatchRules(2, new ArrayList<>(List.of(0)));

		Map<String, Integer> rows = globalMatchRows(project.resolve("data/matching.db"));
		int firstNewId = rows.values().stream().mapToInt(Integer::intValue).min().orElseThrow();
		String seedLine = Files.readString(project.resolve("config/global-match-globalId.txt"));

		assertAll(
				() -> assertEquals(501, firstNewId, "first new Global ID should start after seed 500: " + rows),
				() -> assertEquals(501, rows.get(P1)),
				() -> assertEquals(501, rows.get(P2)),
				() -> assertEquals(502, rows.get(P3)),
				() -> assertTrue(seedLine.startsWith("502 | "), "expected ending seed 502, got: " + seedLine));
	}

	@Test
	void zeroConstructorSeedUsesSeedFileWithoutMain() throws Exception {
		Path project = createProject(root.resolve("fileSeed"), "8 | start");
		writeInput(project, "hashes_001.csv",
				row("001", "Proj", P1, H1, U1),
				row("001", "Proj", P3, H2, U3));

		new GlobalMatchSqlite(project.toString(), 0).processInputFiles(1, "hashes", ".csv");
		new GlobalMatchSqlite(project.toString(), 0).runMatchRules(2, new ArrayList<>(List.of(0)));

		Map<String, Integer> rows = globalMatchRows(project.resolve("data/matching.db"));
		int firstNewId = rows.values().stream().mapToInt(Integer::intValue).min().orElseThrow();

		assertAll(
				() -> assertEquals(9, firstNewId, "first new Global ID should start after seed file value 8: " + rows),
				() -> assertEquals(9, rows.get(P1)),
				() -> assertEquals(10, rows.get(P3)));
	}

	private static Path createProject(Path projectRoot, String seedLine) throws Exception {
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
		Files.write(config.resolve("global-match-globalId.txt"), List.of(seedLine));
		createTables(data.resolve("matching.db"));
		return projectRoot;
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
		try (InputStream in = GlobalMatchConstructorSeedTest.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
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
