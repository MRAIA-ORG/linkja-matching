package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests {@link MatchGroups} directly and checks that {@code GlobalMatch} rows
 * sharing one {@code (pidhash, siteId, projectId)} keep one Global ID after
 * match rules join alias groups.
 */
class PidhashGlobalIdTest {

	@TempDir
	Path root;

	@Test
	void twoAliasPairsLinkedByRuleThreeShareOneGlobalId() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String pid1 = MatchRuleTestSupport.hex(1);
		String pid2 = MatchRuleTestSupport.hex(2);
		String sharedHash1 = MatchRuleTestSupport.hex(100);

		int p1Row1 = support.insertRow("001", "Proj", pid1, Map.of(1, sharedHash1));
		int p1Row2 = support.insertRow("001", "Proj", pid1, Map.of());
		int p2Row1 = support.insertRow("001", "Proj", pid2, Map.of(1, sharedHash1));
		int p2Row2 = support.insertRow("001", "Proj", pid2, Map.of());

		support.runMatch(3);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertEquals(ids.get(p1Row1), ids.get(p1Row2), "pid1 rows must share one Global ID: " + ids),
				() -> assertEquals(ids.get(p2Row1), ids.get(p2Row2), "pid2 rows must share one Global ID: " + ids),
				() -> assertEquals(ids.get(p1Row1), ids.get(p2Row1), "linked alias pairs must share one Global ID: " + ids),
				() -> assertEquals(1, ids.get(p1Row1), "merged alias group must keep smallest alias ID 1: " + ids));
	}

	@Test
	void crossSiteTwoAliasPairsShareOneGlobalId() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String pid1 = MatchRuleTestSupport.hex(10);
		String pid2 = MatchRuleTestSupport.hex(20);
		String sharedHash1 = MatchRuleTestSupport.hex(101);

		int s1Row1 = support.insertRow("001", "Proj", pid1, Map.of(1, sharedHash1));
		int s1Row2 = support.insertRow("001", "Proj", pid1, Map.of());
		int s2Row1 = support.insertRow("002", "Proj", pid2, Map.of(1, sharedHash1));
		int s2Row2 = support.insertRow("002", "Proj", pid2, Map.of());

		support.runMatch(3);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertEquals(Set.of(1), new HashSet<>(ids.values()), "all four cross-site alias rows share ID 1: " + ids);
		assertEquals(4, Stream.of(s1Row1, s1Row2, s2Row1, s2Row2).distinct().count());
	}

	@Test
	void threeAliasPairsChainAcrossRulesThreeAndEight() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String pid1 = MatchRuleTestSupport.hex(30);
		String pid2 = MatchRuleTestSupport.hex(31);
		String pid3 = MatchRuleTestSupport.hex(32);
		String hash1Bridge = MatchRuleTestSupport.hex(102);
		String hash3Bridge = MatchRuleTestSupport.hex(103);

		support.insertRow("001", "Proj", pid1, Map.of(1, hash1Bridge));
		support.insertRow("001", "Proj", pid1, Map.of());
		support.insertRow("001", "Proj", pid2, Map.of(1, hash1Bridge));
		support.insertRow("001", "Proj", pid2, Map.of(3, hash3Bridge));
		support.insertRow("001", "Proj", pid3, Map.of(3, hash3Bridge));
		support.insertRow("001", "Proj", pid3, Map.of());

		support.runMatch(3, 8);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertEquals(6, ids.size());
		assertEquals(Set.of(1), new HashSet<>(ids.values()), "all six chained alias rows share ID 1: " + ids);
	}

	@Test
	void aliasPairLinkedToTwoNonAliasRowsSharesAliasGlobalId() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String aliasPid = MatchRuleTestSupport.hex(40);
		String hashA = MatchRuleTestSupport.hex(104);
		String hashB = MatchRuleTestSupport.hex(105);

		int aliasRow1 = support.insertRow("001", "Proj", aliasPid, Map.of(1, hashA));
		int aliasRow2 = support.insertRow("001", "Proj", aliasPid, Map.of(1, hashB));
		int singleA = support.insertRow("001", "Proj", Map.of(1, hashA));
		int singleB = support.insertRow("001", "Proj", Map.of(1, hashB));

		support.runMatch(3);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertEquals(1, ids.get(aliasRow1)),
				() -> assertEquals(1, ids.get(aliasRow2)),
				() -> assertEquals(1, ids.get(singleA)),
				() -> assertEquals(1, ids.get(singleB)));
	}

	@Test
	void samePidhashInOtherSiteOrProjectStaysDistinctWithoutRuleMatch() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String sharedPid = MatchRuleTestSupport.hex(50);

		int alias1 = support.insertRow("001", "ProjA", sharedPid, Map.of());
		int alias2 = support.insertRow("001", "ProjA", sharedPid, Map.of());
		int otherSite = support.insertRow("002", "ProjA", sharedPid, Map.of());
		int otherProject = support.insertRow("001", "ProjB", sharedPid, Map.of());

		support.runMatch(3);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertEquals(ids.get(alias1), ids.get(alias2), "same site and project share alias ID: " + ids),
				() -> assertNotEquals(ids.get(alias1), ids.get(otherSite), "other site stays distinct: " + ids),
				() -> assertNotEquals(ids.get(alias1), ids.get(otherProject), "other project stays distinct: " + ids),
				() -> assertNotEquals(ids.get(otherSite), ids.get(otherProject), "other rows stay distinct: " + ids));
	}

	@Test
	void eofAliasPairFlushesAndReportShowsOneGlobalIdPerPidhash() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String lowPid = MatchRuleTestSupport.hex(60);
		String highPid = MatchRuleTestSupport.highHex(60);
		String sharedHash1 = MatchRuleTestSupport.hex(106);

		support.insertRow("001", "Proj", lowPid, Map.of(1, sharedHash1));
		support.insertRow("001", "Proj", lowPid, Map.of());
		support.insertRow("001", "Proj", Map.of());
		support.insertRow("001", "Proj", highPid, Map.of(1, sharedHash1));
		support.insertRow("001", "Proj", highPid, Map.of());

		support.runMatch(3);
		Path report = support.runReport("All");
		List<String> lines = Files.readAllLines(report);

		Map<String, Set<String>> idsByKey = new HashMap<>();
		for (String line : lines.subList(1, lines.size())) {
			String[] cols = line.split(",");
			idsByKey.computeIfAbsent(cols[0] + "|" + cols[1] + "|" + cols[2], k -> new HashSet<>()).add(cols[3]);
		}

		assertAll(
				() -> assertEquals(6, lines.size(), "header plus five rows: " + lines),
				() -> assertEquals(Set.of("1"), idsByKey.get("001|Proj|" + lowPid), "lowPid report IDs: " + idsByKey),
				() -> assertEquals(Set.of("1"), idsByKey.get("001|Proj|" + highPid), "highPid report IDs: " + idsByKey),
				() -> assertTrue(idsByKey.values().stream().allMatch(s -> s.size() == 1),
						"every (siteId, projectId, pathash) has one ID: " + idsByKey));
	}

	@Test
	void aliasTransactionRollsBackAllRowsWhenGlobalIdExhausts() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "2147483646 | start");
		String pid1 = MatchRuleTestSupport.hex(70);
		String pid2 = MatchRuleTestSupport.hex(71);

		support.insertRow("001", "Proj", pid1, Map.of());
		support.insertRow("001", "Proj", pid1, Map.of());
		support.insertRow("001", "Proj", pid2, Map.of());
		support.insertRow("001", "Proj", pid2, Map.of());

		StepFailedException failure = assertThrows(StepFailedException.class, () -> support.runMatch(3));
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertTrue(failure.getMessage().contains("alias patients"), failure.getMessage()),
				() -> assertTrue(failure.getMessage().contains("no more Global IDs"), failure.getMessage()),
				() -> assertEquals(Set.of(0), new HashSet<>(ids.values()), "rollback leaves all rows at 0: " + ids),
				() -> assertEquals(2147483646, support.readSeed(), "seed file stays unchanged"));
	}

	@Test
	void matchGroupsJoinsTwoAndThreeGroupsAndDrainsState() {
		MatchGroups matchGroups = new MatchGroups(new HashMap<>(), new HashMap<>());

		matchGroups.join(null);
		matchGroups.join(List.of());
		assertEquals(0, matchGroups.size());

		matchGroups.join(List.of(1, 2));
		matchGroups.join(List.of(3, 4));
		matchGroups.join(List.of(5, 6));
		assertEquals(3, matchGroups.size());

		matchGroups.join(List.of(2, 3, 5));
		assertEquals(1, matchGroups.size());

		List<Set<Integer>> drained = matchGroups.drainGroups();
		assertAll(
				() -> assertEquals(List.of(Set.of(1, 2, 3, 4, 5, 6)), drained),
				() -> assertEquals(0, matchGroups.size(), "drainGroups clears groups map"));

		matchGroups.join(List.of(1, 10));
		matchGroups.join(List.of(2, 20));
		matchGroups.join(List.of(10, 20));
		assertEquals(List.of(Set.of(1, 2, 10, 20)), matchGroups.drainGroups(), "two-group join after drain");
	}

	@Test
	void aliasTransactionRollsBackOnErrorDuringCommit() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String aliasPid = MatchRuleTestSupport.hex(80);
		support.insertRow("001", "Proj", aliasPid, Map.of());
		support.insertRow("001", "Proj", aliasPid, Map.of());
		support.insertRow("001", "Proj", aliasPid, Map.of());

		GlobalMatchSqlite matcher = new GlobalMatchSqlite(root.toString(), 0);
		boolean restoredAutoCommit;
		try (Connection realDb = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("data/matching.db"))) {
			setStaticDb(failingConnectionProxy(realDb, false));
			try {
				AssertionError error = assertThrows(AssertionError.class, matcher::assignPatientAliasGlobalIds);
				assertEquals("forced commit error", error.getMessage());
				restoredAutoCommit = realDb.getAutoCommit();
			} finally {
				setStaticDb(null);
			}
		}

		Map<Integer, Integer> ids = support.globalIdsByRowId();
		assertAll(
				() -> assertTrue(restoredAutoCommit, "auto-commit must be restored after rollback"),
				() -> assertEquals(List.of(0, 0, 0), new ArrayList<>(ids.values()),
						"commit error must roll back all alias rows: " + ids));
	}

	@Test
	void aliasTransactionClosesDbWhenRollbackFails() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String aliasPid = MatchRuleTestSupport.hex(81);
		support.insertRow("001", "Proj", aliasPid, Map.of());
		support.insertRow("001", "Proj", aliasPid, Map.of());
		support.insertRow("001", "Proj", aliasPid, Map.of());

		GlobalMatchSqlite matcher = new GlobalMatchSqlite(root.toString(), 0);
		boolean dbClosed;
		Connection dbAfterFailure;
		AssertionError error;
		try (Connection realDb = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("data/matching.db"))) {
			setStaticDb(failingConnectionProxy(realDb, true));
			try {
				error = assertThrows(AssertionError.class, matcher::assignPatientAliasGlobalIds);
				dbClosed = realDb.isClosed();
				dbAfterFailure = staticDb();
			} finally {
				setStaticDb(null);
			}
		}

		Map<Integer, Integer> ids = support.globalIdsByRowId();
		assertAll(
				() -> assertEquals("forced commit error", error.getMessage()),
				() -> assertEquals(1, error.getSuppressed().length, "rollback error must be suppressed"),
				() -> assertTrue(error.getSuppressed()[0] instanceof SQLException, "suppressed rollback SQLException"),
				() -> assertTrue(dbClosed, "underlying SQLite connection must close when rollback fails"),
				() -> assertNull(dbAfterFailure, "static db reference must clear when rollback fails"),
				() -> assertEquals(List.of(0, 0, 0), new ArrayList<>(ids.values()),
						"failed rollback must leave all alias rows at 0: " + ids));
	}

	@Test
	void threeRowAliasGroupSharesOneGlobalIdAcrossMatchedRow() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String aliasPid = MatchRuleTestSupport.hex(82);
		String sharedHash1 = MatchRuleTestSupport.hex(108);

		int aliasRow1 = support.insertRow("001", "Proj", aliasPid, Map.of(1, sharedHash1));
		int aliasRow2 = support.insertRow("001", "Proj", aliasPid, Map.of());
		int aliasRow3 = support.insertRow("001", "Proj", aliasPid, Map.of());
		int matchedRow = support.insertRow("001", "Proj", Map.of(1, sharedHash1));
		int unrelatedRow = support.insertRow("001", "Proj", Map.of());

		support.runMatch(3);
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertEquals(1, ids.get(aliasRow1), "aliasRow1 ID: " + ids),
				() -> assertEquals(1, ids.get(aliasRow2), "aliasRow2 ID: " + ids),
				() -> assertEquals(1, ids.get(aliasRow3), "aliasRow3 ID: " + ids),
				() -> assertEquals(1, ids.get(matchedRow), "matchedRow ID: " + ids),
				() -> assertNotEquals(1, ids.get(unrelatedRow), "unrelatedRow stays distinct: " + ids));
	}

	@Test
	void aliasTransactionRollsBackOnForcedSqlExceptionTrigger() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		String aliasPid = MatchRuleTestSupport.hex(83);
		support.insertRow("001", "Proj", aliasPid, Map.of());
		support.insertRow("001", "Proj", aliasPid, Map.of());
		int thirdRowId = support.insertRow("001", "Proj", aliasPid, Map.of());

		try (Connection setupDb = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("data/matching.db"));
				Statement stmt = setupDb.createStatement()) {
			stmt.execute("CREATE TRIGGER abort_third_alias_update BEFORE UPDATE ON GlobalMatch "
					+ "WHEN NEW.id = " + thirdRowId + " AND NEW.globalId > 0 "
					+ "BEGIN SELECT RAISE(ABORT, 'forced alias update failure'); END");
		}

		StepFailedException failure = assertThrows(StepFailedException.class, () -> support.runMatch(3));
		Map<Integer, Integer> ids = support.globalIdsByRowId();

		assertAll(
				() -> assertTrue(failure.getMessage().contains("alias patients"), failure.getMessage()),
				() -> assertTrue(failure.getMessage().contains("forced alias update failure"), failure.getMessage()),
				() -> assertEquals(List.of(0, 0, 0), new ArrayList<>(ids.values()),
						"forced SQLException must roll back all alias rows: " + ids),
				() -> assertEquals(0, support.readSeed(), "seed file stays unchanged"));
	}

	private static Connection failingConnectionProxy(Connection delegate, boolean failRollback) {
		return (Connection) Proxy.newProxyInstance(
				Connection.class.getClassLoader(),
				new Class<?>[] { Connection.class },
				(proxy, method, args) -> {
					if ("commit".equals(method.getName())) {
						throw new AssertionError("forced commit error");
					}
					if (failRollback && "rollback".equals(method.getName())) {
						throw new SQLException("forced rollback failure");
					}
					try {
						return method.invoke(delegate, args);
					} catch (InvocationTargetException e) {
						throw e.getTargetException();
					}
				});
	}

	private static Connection staticDb() throws Exception {
		Field dbField = GlobalMatchSqlite.class.getDeclaredField("db");
		dbField.setAccessible(true);
		return (Connection) dbField.get(null);
	}

	private static void setStaticDb(Connection connection) throws Exception {
		Field dbField = GlobalMatchSqlite.class.getDeclaredField("db");
		dbField.setAccessible(true);
		dbField.set(null, connection);
	}
}
