package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Checks that two consecutive loads followed by one match inside one JVM
 * process keep every row from both loads and match them cleanly. Guards
 * {@link GlobalMatchSqlite} against a later load keeping the input file prefix
 * of an earlier load. Also guards the table rebuild deleting old
 * {@code GlobalMatch} rows before copying. This test does not guard removing
 * only the prefix reset in the constructor, because config read sets the input
 * file prefix again.
 */
class TwoLoadsInOneProcessTest {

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
		TwoProjectTestSupport.createProject(root, "0 | start");
		TwoProjectTestSupport.writeInput(root, "hashes_1.csv",
				TwoProjectTestSupport.row("001", "Proj", P1, SHARED_H1, U1),
				TwoProjectTestSupport.row("001", "Proj", P3, UNIQUE_H2, U3));
		TwoProjectTestSupport.writeInput(root, "hashes_2.csv",
				TwoProjectTestSupport.row("002", "Proj", P2, SHARED_H1, U2),
				TwoProjectTestSupport.row("002", "Proj", P4, UNIQUE_H3, U4));

		// First load overrides the static prefix to hashes_1; second load relies on config prefix hashes.
		new GlobalMatchSqlite(root.toString(), 0).processInputFiles(1, "hashes_1", ".csv");
		new GlobalMatchSqlite(root.toString(), 0).processInputFiles(1, "", "");
		new GlobalMatchSqlite(root.toString(), 0).runMatchRules(2, new ArrayList<>(List.of(0)));

		Map<String, Integer> rows = TwoProjectTestSupport.globalMatchRows(root.resolve("data/matching.db"));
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
}
