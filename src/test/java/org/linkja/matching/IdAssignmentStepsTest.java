package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for Global ID assignment steps in {@link GlobalMatchSqlite}:
 * alias scoping, cutoff rounding and precedence, base progression, multi-rule
 * transitive joins, re-match reset, and non-contiguous unmatched row IDs.
 */
class IdAssignmentStepsTest {

	@TempDir
	Path root;

	@Test
	void aliasScopingRequiresMatchingPidSiteAndProject() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String sharedPid = MatchRuleTestSupport.hex(1);

		int aliasA = support.insertRow("001", "ProjA", sharedPid, Map.of());
		int aliasB = support.insertRow("001", "ProjA", sharedPid, Map.of());
		int otherSite = support.insertRow("002", "ProjA", sharedPid, Map.of());
		int otherProject = support.insertRow("001", "ProjB", sharedPid, Map.of());

		support.runMatch(3);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertEquals(1, ids.get(aliasA), "first alias row should get ID 1: " + ids),
				() -> assertEquals(1, ids.get(aliasB), "second alias row should get ID 1: " + ids),
				() -> assertTrue(ids.get(otherSite) > 100, "different site should be above cutoff 100: " + ids),
				() -> assertTrue(ids.get(otherProject) > 100, "different project should be above cutoff 100: " + ids),
				() -> assertEquals(3,
						Stream.of(ids.get(aliasA), ids.get(otherSite), ids.get(otherProject)).distinct().count(),
						"alias pair, other site, and other project should have 3 distinct IDs: " + ids));
	}

	@Test
	void aliasCutoffRoundsToHundredAndTakesPrecedence() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String aliasPid = MatchRuleTestSupport.hex(2);
		String linkedHash = MatchRuleTestSupport.hex(10);
		String pairHash = MatchRuleTestSupport.hex(20);

		int aliasA = support.insertRow("001", "Proj", aliasPid, Map.of(1, linkedHash));
		int aliasB = support.insertRow("001", "Proj", aliasPid, Map.of());
		int linked = support.insertRow("001", "Proj", Map.of(1, linkedHash));
		int pairA = support.insertRow("001", "Proj", Map.of(1, pairHash));
		int pairB = support.insertRow("001", "Proj", Map.of(1, pairHash));
		int unmatched = support.insertRow("001", "Proj", Map.of());

		support.runMatch(3);
		Map<Integer, Integer> ids = support.globalIdsByRowId();
		int savedSeed = support.readSeed();

		assertAll(
				() -> assertEquals(1, ids.get(aliasA), "aliasA should keep alias ID 1: " + ids),
				() -> assertEquals(1, ids.get(aliasB), "aliasB should keep alias ID 1: " + ids),
				() -> assertEquals(1, ids.get(linked), "linked non-alias row should adopt alias ID 1: " + ids),
				() -> assertEquals(101, ids.get(pairA), "matched pair should start after cutoff 100: " + ids),
				() -> assertEquals(101, ids.get(pairB), "matched pair should share ID 101: " + ids),
				() -> assertEquals(102, ids.get(unmatched), "unmatched row should get ID 102: " + ids),
				() -> assertEquals(102, savedSeed, "seed file should save 102"));
	}

	@Test
	void exactHundredAliasCutoffRoundsToTwoHundred() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "99 | start");
		String aliasPid = MatchRuleTestSupport.hex(3);

		int aliasA = support.insertRow("001", "Proj", aliasPid, Map.of());
		int aliasB = support.insertRow("001", "Proj", aliasPid, Map.of());
		int unmatched = support.insertRow("001", "Proj", Map.of());

		support.runMatch(3);
		Map<Integer, Integer> ids = support.globalIdsByRowId();
		int savedSeed = support.readSeed();

		assertAll(
				() -> assertEquals(100, ids.get(aliasA), "aliasA should get ID 100: " + ids),
				() -> assertEquals(100, ids.get(aliasB), "aliasB should get ID 100: " + ids),
				() -> assertEquals(201, ids.get(unmatched), "cutoff 200 should give unmatched ID 201: " + ids),
				() -> assertEquals(201, savedSeed, "seed file should save 201"));
	}

	@Test
	void noAliasUsesBaseSeedProgression() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "10 | start");
		String sharedHash = MatchRuleTestSupport.hex(30);

		int pairA = support.insertRow(Map.of(1, sharedHash));
		int pairB = support.insertRow(Map.of(1, sharedHash));
		int unmatched = support.insertRow(Map.of());

		support.runMatch(3);
		Map<Integer, Integer> ids = support.globalIdsByRowId();
		int savedSeed = support.readSeed();

		assertAll(
				() -> assertEquals(11, ids.get(pairA), "matched pair should get 11 without alias jump: " + ids),
				() -> assertEquals(11, ids.get(pairB), "matched pair should share 11: " + ids),
				() -> assertEquals(12, ids.get(unmatched), "unmatched row should get 12: " + ids),
				() -> assertEquals(12, savedSeed, "seed file should save 12"));
	}

	@Test
	void multiRuleCrossSiteTransitiveJoinLinksFourRows() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String hash1Shared = MatchRuleTestSupport.hex(40);
		String hashCross = MatchRuleTestSupport.hex(50);
		String hash3Shared = MatchRuleTestSupport.hex(60);

		int row1 = support.insertRow("001", "ProjA", Map.of(1, hash1Shared));
		int row2 = support.insertRow("002", "ProjB", Map.of(1, hash1Shared, 3, hashCross));
		int row3 = support.insertRow("001", "ProjA", Map.of(4, hashCross, 3, hash3Shared));
		int row4 = support.insertRow("002", "ProjB", Map.of(3, hash3Shared));
		int singleton = support.insertRow("001", "ProjA", Map.of());

		support.runMatch(3, 8, 9);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertTrue(ids.values().stream().allMatch(id -> id > 0), "all IDs should be positive: " + ids),
				() -> assertEquals(ids.get(row1), ids.get(row2), "rule 3 should link row1 and row2: " + ids),
				() -> assertEquals(ids.get(row1), ids.get(row3), "rule 9 should merge row3 into group: " + ids),
				() -> assertEquals(ids.get(row1), ids.get(row4), "rule 8 should link row4 into group: " + ids),
				() -> assertEquals(2, Stream.of(ids.get(row1), ids.get(singleton)).distinct().count(),
						"linked group and singleton should have 2 distinct IDs: " + ids));
	}

	@Test
	void rematchResetsOldGlobalIdsAndStartsAtNewSeed() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "51 | start");
		support.insertRowWithId(1, 50);
		support.insertRowWithId(2, 51);

		support.runMatchWithSeed(200, 3);
		Map<Integer, Integer> ids = support.globalIdsByRowId();
		int savedSeed = support.readSeed();

		assertAll(
				() -> assertEquals(201, ids.get(1), "first row should reset and start at 201: " + ids),
				() -> assertEquals(202, ids.get(2), "second row should reset and get 202: " + ids),
				() -> assertEquals(202, savedSeed, "seed file should save 202"));
	}

	@Test
	void unmatchedAssignsSequentialIdsForNonContiguousRowIds() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		support.insertRowWithId(10, 0);
		support.insertRowWithId(25, 0);
		support.insertRowWithId(40, 0);

		support.runMatch(3);
		Map<Integer, Integer> ids = support.globalIdsByRowId();
		int savedSeed = support.readSeed();

		assertAll(
				() -> assertTrue(ids.values().stream().allMatch(id -> id > 0), "zero rows should stay at 0: " + ids),
				() -> assertEquals(1, ids.get(10), "row id 10 should get Global ID 1: " + ids),
				() -> assertEquals(2, ids.get(25), "row id 25 should get Global ID 2: " + ids),
				() -> assertEquals(3, ids.get(40), "row id 40 should get Global ID 3: " + ids),
				() -> assertEquals(3, Stream.of(ids.get(10), ids.get(25), ids.get(40)).distinct().count(),
						"all three non-contiguous rows should have distinct IDs: " + ids),
				() -> assertEquals(3, savedSeed, "seed file should save 3"));
	}
}
