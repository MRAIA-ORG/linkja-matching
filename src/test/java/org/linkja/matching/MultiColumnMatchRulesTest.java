package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Unit tests for Shape 1 match rules (rules 0, 1, and 2), which scan multiple
 * columns independently through {@code TempTableAllIndex}.
 */
class MultiColumnMatchRulesTest {

	@TempDir
	Path root;

	private static Stream<Arguments> ruleColumns() {
		Stream.Builder<Arguments> builder = Stream.builder();
		for (int col = 1; col <= 10; col++) {
			builder.add(Arguments.of(0, col));
		}
		for (int col : List.of(1, 2, 5, 9, 10)) {
			builder.add(Arguments.of(1, col));
		}
		for (int col : List.of(3, 4, 6)) {
			builder.add(Arguments.of(2, col));
		}
		return builder.build();
	}

	private static Stream<Arguments> excludedRuleColumns() {
		return Stream.of(
				Arguments.of(1, List.of(3, 4, 6, 7, 8)),
				Arguments.of(2, List.of(1, 2, 5, 7, 8, 9, 10)));
	}

	private static List<Integer> columnsForRule(int rule) {
		return switch (rule) {
		case 0 -> List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
		case 1 -> List.of(1, 2, 5, 9, 10);
		case 2 -> List.of(3, 4, 6);
		default -> throw new IllegalArgumentException("unexpected rule: " + rule);
		};
	}

	@ParameterizedTest
	@MethodSource("ruleColumns")
	void matchesLowPairAndLastTriplePerColumn(int rule, int column) throws Exception {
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
	@MethodSource("excludedRuleColumns")
	void ignoresColumnsOutsideRule(int rule, List<Integer> excludedColumns) throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		Map<Integer, String> shared = new HashMap<>();
		for (int col : excludedColumns) {
			shared.put(col, MatchRuleTestSupport.hex(100 + col));
		}

		int rowA = support.insertRow(shared);
		int rowB = support.insertRow(shared);

		support.runMatch(rule);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertTrue(ids.get(rowA) > 0 && ids.get(rowB) > 0, "all IDs should be positive: " + ids),
				() -> assertNotEquals(ids.get(rowA), ids.get(rowB),
						"columns outside rule " + rule + " should not match: " + ids));
	}

	@ParameterizedTest
	@ValueSource(ints = { 0, 1, 2 })
	void doesNotCrossMatchDifferentColumns(int rule) throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String shared12 = MatchRuleTestSupport.hex(10);
		String shared34 = MatchRuleTestSupport.hex(20);

		support.insertRow(Map.of(1, shared12));
		support.insertRow(Map.of(2, shared12));
		support.insertRow(Map.of(3, shared34));
		support.insertRow(Map.of(4, shared34));

		support.runMatch(rule);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertTrue(ids.values().stream().allMatch(id -> id > 0), "all IDs should be positive: " + ids),
				() -> assertEquals(4, new HashSet<>(ids.values()).size(),
						"Shape 1 rule " + rule + " should not cross-match columns: " + ids));
	}

	@ParameterizedTest
	@CsvSource({
			"0, 1, 2",
			"1, 1, 2",
			"2, 3, 4" })
	void doesNotCrossMatchAtColumnScanBoundary(int rule, int firstCol, int secondCol) throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String boundary = MatchRuleTestSupport.hex(10);

		int rowA = support.insertRow(Map.of(firstCol, boundary, secondCol, MatchRuleTestSupport.highHex(99)));
		int rowB = support.insertRow(Map.of(firstCol, MatchRuleTestSupport.hex(1), secondCol, boundary));

		support.runMatch(rule);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertTrue(ids.get(rowA) > 0 && ids.get(rowB) > 0, "all IDs should be positive: " + ids),
				() -> assertNotEquals(ids.get(rowA), ids.get(rowB),
						"Shape 1 rule " + rule + " should not carry state from hash" + firstCol + " to hash"
								+ secondCol + ": " + ids));
	}

	@ParameterizedTest
	@ValueSource(ints = { 0, 1, 2 })
	void ignoresEmptyAndNullLiteralValues(int rule) throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		Map<Integer, String> allEmpty = new HashMap<>();
		Map<Integer, String> allNull = new HashMap<>();
		for (int col : columnsForRule(rule)) {
			allEmpty.put(col, "");
			allNull.put(col, "NULL");
		}

		support.insertRow(allEmpty);
		support.insertRow(allEmpty);
		support.insertRow(allNull);
		support.insertRow(allNull);

		support.runMatch(rule);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertTrue(ids.values().stream().allMatch(id -> id > 0), "all IDs should be positive: " + ids),
				() -> assertEquals(4, new HashSet<>(ids.values()).size(),
						"empty and NULL values should not match under rule " + rule + ": " + ids));
	}

	@ParameterizedTest
	@CsvSource({
			"1, 1, 10",
			"2, 3, 6" })
	void joinsTransitivelyAcrossColumnsWithinRule(int rule, int firstCol, int secondCol) throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String firstHash = MatchRuleTestSupport.hex(30);
		String secondHash = MatchRuleTestSupport.hex(40);

		int rowA = support.insertRow(Map.of(firstCol, firstHash));
		int rowB = support.insertRow(Map.of(firstCol, firstHash, secondCol, secondHash));
		int rowC = support.insertRow(Map.of(secondCol, secondHash));
		int rowD = support.insertRow(Map.of());

		support.runMatch(rule);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertTrue(ids.values().stream().allMatch(id -> id > 0), "all IDs should be positive: " + ids),
				() -> assertEquals(ids.get(rowA), ids.get(rowB), "A and B should match on first column: " + ids),
				() -> assertEquals(ids.get(rowA), ids.get(rowC), "A, B, and C should join transitively: " + ids),
				() -> assertNotEquals(ids.get(rowA), ids.get(rowD), "unrelated D should stay distinct: " + ids));
	}
}
