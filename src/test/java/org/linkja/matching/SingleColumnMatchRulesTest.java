package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Unit tests for Shape 2 match rules (rules 3, 8, 11, and 12), which scan one
 * column directly through a {@code GlobalMatch} index.
 */
class SingleColumnMatchRulesTest {

	@TempDir
	Path root;

	@ParameterizedTest
	@CsvSource({
			"3, 1",
			"8, 3",
			"11, 7",
			"12, 8" })
	void matchesLowPairAndLastTriple(int rule, int column) throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String low = MatchRuleTestSupport.hex(1);
		String high = MatchRuleTestSupport.highHex(1);

		int lowA = support.insertRow(Map.of(column, low));
		int lowB = support.insertRow(Map.of(column, low));
		int single = support.insertRow(Map.of());
		int highA = support.insertRow(Map.of(column, high));
		int highB = support.insertRow(Map.of(column, high));
		int highC = support.insertRow(Map.of(column, high));

		support.runMatch(rule);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertTrue(ids.values().stream().allMatch(id -> id > 0), "all IDs should be positive: " + ids),
				() -> assertEquals(ids.get(lowA), ids.get(lowB), "low pair should share an ID: " + ids),
				() -> assertEquals(ids.get(highA), ids.get(highB), "last triple should flush at EOF: " + ids),
				() -> assertEquals(ids.get(highA), ids.get(highC), "last triple should include third row: " + ids),
				() -> assertEquals(3, Stream.of(ids.get(lowA), ids.get(single), ids.get(highA)).distinct().count(),
						"two groups and singleton should have 3 distinct IDs: " + ids));
	}

	@ParameterizedTest
	@CsvSource({
			"3, 1",
			"8, 3",
			"11, 7",
			"12, 8" })
	void ignoresMatchesInAllOtherHashColumns(int rule, int column) throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		Map<Integer, String> otherColumns = new HashMap<>();
		for (int col = 1; col <= 10; col++) {
			if (col != column) {
				otherColumns.put(col, MatchRuleTestSupport.hex(200 + col));
			}
		}

		int rowA = support.insertRow(otherColumns);
		int rowB = support.insertRow(otherColumns);

		support.runMatch(rule);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertTrue(ids.get(rowA) > 0 && ids.get(rowB) > 0, "all IDs should be positive: " + ids),
				() -> assertNotEquals(ids.get(rowA), ids.get(rowB),
						"rule " + rule + " should ignore non-target columns: " + ids));
	}

	@ParameterizedTest
	@CsvSource({
			"3, 1",
			"8, 3",
			"11, 7",
			"12, 8" })
	void ignoresEmptyAndNullLiteralValues(int rule, int column) throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");

		support.insertRow(Map.of(column, ""));
		support.insertRow(Map.of(column, ""));
		support.insertRow(Map.of(column, "NULL"));
		support.insertRow(Map.of(column, "NULL"));

		support.runMatch(rule);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertTrue(ids.values().stream().allMatch(id -> id > 0), "all IDs should be positive: " + ids),
				() -> assertEquals(4, new HashSet<>(ids.values()).size(),
						"empty and NULL values should not match under rule " + rule + ": " + ids));
	}

	@ParameterizedTest
	@CsvSource({
			"3, 1",
			"8, 3",
			"11, 7",
			"12, 8" })
	void matchesRowsAcrossDifferentSites(int rule, int column) throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String shared = MatchRuleTestSupport.hex(50);

		int site1 = support.insertRow("001", "ProjA", Map.of(column, shared));
		int site2 = support.insertRow("002", "ProjB", Map.of(column, shared));
		int other = support.insertRow("002", "ProjB", Map.of());

		support.runMatch(rule);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertTrue(ids.values().stream().allMatch(id -> id > 0), "all IDs should be positive: " + ids),
				() -> assertEquals(ids.get(site1), ids.get(site2),
						"rule " + rule + " should link rows across sites: " + ids),
				() -> assertNotEquals(ids.get(site1), ids.get(other), "unrelated row should stay distinct: " + ids));
	}
}
