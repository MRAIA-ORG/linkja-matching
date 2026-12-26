package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
		Path project = TwoProjectTestSupport.createProject(root.resolve("overrideSeed"), "8 | start");
		TwoProjectTestSupport.writeInput(project, "hashes_001.csv",
				TwoProjectTestSupport.row("001", "Proj", P1, H1, U1),
				TwoProjectTestSupport.row("001", "Proj", P2, H1, U2),
				TwoProjectTestSupport.row("001", "Proj", P3, H2, U3));

		new GlobalMatchSqlite(project.toString(), 0).processInputFiles(1, "hashes", ".csv");
		new GlobalMatchSqlite(project.toString(), 500).runMatchRules(2, new ArrayList<>(List.of(0)));

		Map<String, Integer> rows = TwoProjectTestSupport.globalMatchRows(project.resolve("data/matching.db"));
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
		Path project = TwoProjectTestSupport.createProject(root.resolve("fileSeed"), "8 | start");
		TwoProjectTestSupport.writeInput(project, "hashes_001.csv",
				TwoProjectTestSupport.row("001", "Proj", P1, H1, U1),
				TwoProjectTestSupport.row("001", "Proj", P3, H2, U3));

		new GlobalMatchSqlite(project.toString(), 0).processInputFiles(1, "hashes", ".csv");
		new GlobalMatchSqlite(project.toString(), 0).runMatchRules(2, new ArrayList<>(List.of(0)));

		Map<String, Integer> rows = TwoProjectTestSupport.globalMatchRows(project.resolve("data/matching.db"));
		int firstNewId = rows.values().stream().mapToInt(Integer::intValue).min().orElseThrow();

		assertAll(
				() -> assertEquals(9, firstNewId, "first new Global ID should start after seed file value 8: " + rows),
				() -> assertEquals(9, rows.get(P1)),
				() -> assertEquals(10, rows.get(P3)));
	}
}
