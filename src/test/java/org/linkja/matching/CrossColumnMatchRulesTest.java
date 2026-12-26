package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Unit tests for Shape 3 match rules (rules 4, 5, 6, 7, 9, and 10), which
 * match a source column in {@code GlobalMatch} to a different target column in
 * {@code TempTableAllIndex}.
 */
class CrossColumnMatchRulesTest {

	@TempDir
	Path root;

	@ParameterizedTest
	@CsvSource({
			"4, 1, 2",
			"5, 1, 5",
			"6, 1, 9",
			"7, 1, 10",
			"9, 3, 4",
			"10, 3, 6" })
	void matchesCrossColumnFanOutAndChain(int rule, int sourceCol, int targetCol) throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String first = MatchRuleTestSupport.hex(10);
		String second = MatchRuleTestSupport.hex(20);

		int rowA = support.insertRow(Map.of(sourceCol, first));
		int rowB = support.insertRow(Map.of(targetCol, first));
		int rowC = support.insertRow(Map.of(targetCol, first, sourceCol, second));
		int rowD = support.insertRow(Map.of(targetCol, second));
		int rowE = support.insertRow(Map.of());

		support.runMatch(rule);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertTrue(ids.values().stream().allMatch(id -> id > 0), "all IDs should be positive: " + ids),
				() -> assertEquals(ids.get(rowA), ids.get(rowB), "A source should match B target: " + ids),
				() -> assertEquals(ids.get(rowA), ids.get(rowC), "A source should match C target: " + ids),
				() -> assertEquals(ids.get(rowA), ids.get(rowD), "C source to D target should join chain: " + ids),
				() -> assertNotEquals(ids.get(rowA), ids.get(rowE), "unrelated E should stay distinct: " + ids));
	}

	@ParameterizedTest
	@CsvSource({
			"4, 1, 2",
			"5, 1, 5",
			"6, 1, 9",
			"7, 1, 10",
			"9, 3, 4",
			"10, 3, 6" })
	void doesNotMatchSameColumnEqualities(int rule, int sourceCol, int targetCol) throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String sharedSource = MatchRuleTestSupport.hex(30);
		String sharedTarget = MatchRuleTestSupport.hex(40);

		support.insertRow(Map.of(sourceCol, sharedSource));
		support.insertRow(Map.of(sourceCol, sharedSource));
		support.insertRow(Map.of(targetCol, sharedTarget));
		support.insertRow(Map.of(targetCol, sharedTarget));

		support.runMatch(rule);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertTrue(ids.values().stream().allMatch(id -> id > 0), "all IDs should be positive: " + ids),
				() -> assertEquals(4, new HashSet<>(ids.values()).size(),
						"same-column equalities should not match under rule " + rule + ": " + ids));
	}

	/**
	 * With seed 0 and unrelated row B inserted first (id 1), a guarded self-match
	 * on row A (id 2) leaves both rows unmatched so B gets 1 and A gets 2.
	 * Without the rowId != tempRowId guard, row A enters the matched phase first
	 * and gets 1 while row B gets 2.
	 */
	@ParameterizedTest
	@CsvSource({
			"4, 1, 2",
			"5, 1, 5",
			"6, 1, 9",
			"7, 1, 10",
			"9, 3, 4",
			"10, 3, 6" })
	void selfMatchGuardPreservesUnmatchedIdOrder(int rule, int sourceCol, int targetCol) throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String selfValue = MatchRuleTestSupport.hex(50);

		int rowB = support.insertRow(Map.of());
		int rowA = support.insertRow(Map.of(sourceCol, selfValue, targetCol, selfValue));

		support.runMatch(rule);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertEquals(1, rowB, "unrelated row B should have id 1"),
				() -> assertEquals(2, rowA, "self-matching row A should have id 2"),
				() -> assertEquals(1, ids.get(rowB), "unrelated row B should get Global ID 1: " + ids),
				() -> assertEquals(2, ids.get(rowA), "self-matching row A should get Global ID 2: " + ids));
	}

	@ParameterizedTest
	@CsvSource({
			"4, 1, 2",
			"5, 1, 5",
			"6, 1, 9",
			"7, 1, 10",
			"9, 3, 4",
			"10, 3, 6" })
	void ignoresEmptyAndNullLiteralValues(int rule, int sourceCol, int targetCol) throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");

		support.insertRow(Map.of(sourceCol, "", targetCol, ""));
		support.insertRow(Map.of(sourceCol, "", targetCol, ""));
		support.insertRow(Map.of(sourceCol, "NULL", targetCol, "NULL"));
		support.insertRow(Map.of(sourceCol, "NULL", targetCol, "NULL"));

		support.runMatch(rule);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertTrue(ids.values().stream().allMatch(id -> id > 0), "all IDs should be positive: " + ids),
				() -> assertEquals(4, new HashSet<>(ids.values()).size(),
						"empty and NULL values should not match under rule " + rule + ": " + ids));
	}

	@ParameterizedTest
	@CsvSource({
			"4, 1, 5",
			"9, 3, 6" })
	void ignoresOtherCrossColumnPairs(int rule, int sourceCol, int wrongTargetCol) throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String shared = MatchRuleTestSupport.hex(60);

		int rowA = support.insertRow(Map.of(sourceCol, shared));
		int rowB = support.insertRow(Map.of(wrongTargetCol, shared));

		support.runMatch(rule);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertTrue(ids.get(rowA) > 0 && ids.get(rowB) > 0, "all IDs should be positive: " + ids),
				() -> assertNotEquals(ids.get(rowA), ids.get(rowB),
						"rule " + rule + " should not match column " + sourceCol + " to " + wrongTargetCol + ": "
								+ ids));
	}
}
