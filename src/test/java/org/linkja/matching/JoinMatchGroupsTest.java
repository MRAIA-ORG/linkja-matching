package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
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
 * Runs the load, match and report steps on invented hash values, and reads the
 * Global IDs from the report.
 *
 * Match rule 0 reads hash1, then hash2, and so on. Rows with the same value in
 * a column are one person. The data has five people:
 *
 * A: four rows. hash1 makes two groups of two rows. hash2 joins them.
 * B: six rows. hash1 makes three groups of two rows. hash3 joins them.
 * C: two rows that match only in hash2, after the join of A in that column.
 * D: two rows that match only in hash5, a column after the two joins.
 * E: one row with no match.
 *
 * The load step keeps a row out of the match when hash3 and hash4 are both
 * empty. So each row has its own hash4 value, which matches no other row.
 *
 * The load step waits one second for each index, so this test takes more than
 * 15 seconds.
 */
class JoinMatchGroupsTest {

	private static final String HEADER = "siteid,projectid,PIDHASH,hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10";

	// person -> the PIDHASH of each of that person's rows
	private final Map<String, List<String>> rowsOfPerson = new HashMap<>();
	private final List<String> lines = new ArrayList<>(List.of(HEADER));
	private int nextRow = 1;

	@Test
	void oneGlobalIdForEachPersonAfterGroupsJoin(@TempDir Path root) throws Exception {
		// person, hash1, hash2, hash3, hash5 (0 = empty)
		row("A", 11, 20, 0, 0);
		row("A", 12, 20, 0, 0);
		row("A", 12, 20, 0, 0);
		row("A", 11, 20, 0, 0);
		row("B", 13, 0, 30, 0);
		row("B", 13, 0, 30, 0);
		row("B", 14, 0, 30, 0);
		row("B", 14, 0, 30, 0);
		row("B", 15, 0, 30, 0);
		row("B", 15, 0, 30, 0);
		row("C", 0, 21, 0, 0);
		row("C", 0, 21, 0, 0);
		row("D", 0, 0, 0, 40);
		row("D", 0, 0, 0, 40);
		row("E", 16, 0, 0, 0);

		Map<String, String> globalIdOfRow = runTool(root);

		Map<String, Set<String>> ids = new HashMap<>();
		rowsOfPerson.forEach((person, rows) -> {
			Set<String> found = new HashSet<>();
			rows.forEach(pid -> found.add(globalIdOfRow.get(pid)));
			ids.put(person, found);
		});
		Set<String> allIds = new HashSet<>();
		ids.values().forEach(allIds::addAll);

		assertAll(
				() -> assertEquals(1, ids.get("A").size(), "A: two groups joined by a later column, IDs " + ids.get("A")),
				() -> assertEquals(1, ids.get("B").size(), "B: three groups joined by a later column, IDs " + ids.get("B")),
				() -> assertEquals(1, ids.get("C").size(), "C: match after the join in the same column, IDs " + ids.get("C")),
				() -> assertEquals(1, ids.get("D").size(), "D: match in a column after the joins, IDs " + ids.get("D")),
				() -> assertEquals(1, ids.get("E").size(), "E: one row, IDs " + ids.get("E")),
				() -> assertEquals(rowsOfPerson.size(), allIds.size(), "each person has a different Global ID: " + ids));
	}

	/**
	 * Checks that the group compare uses value equality. Normal load and match runs
	 * store one Integer object for a group, so this test sets the private maps with
	 * equal group numbers above 127 in two different Integer objects.
	 */
	@Test
	void equalGroupNumbersInDifferentIntegerObjectsStayOneGroup(@TempDir Path root) throws Exception {
		createProject(root);
		GlobalMatchSqlite tool = new GlobalMatchSqlite(root.toString(), 0);

		Integer firstGroupId = Integer.valueOf(200);
		Integer secondGroupId = Integer.valueOf(200);
		assertNotSame(firstGroupId, secondGroupId, "group numbers above 127 must be different Integer objects");

		Map<Integer, Set<Integer>> groups = new HashMap<>();
		groups.put(firstGroupId, new HashSet<>(List.of(200, 201)));
		Map<Integer, Integer> links = new HashMap<>();
		links.put(200, firstGroupId);
		links.put(201, secondGroupId);

		Field mapField = GlobalMatchSqlite.class.getDeclaredField("patGlobalIdMap");
		mapField.setAccessible(true);
		mapField.set(tool, groups);

		Field linkField = GlobalMatchSqlite.class.getDeclaredField("patGlobalIdMapLink");
		linkField.setAccessible(true);
		linkField.set(tool, links);

		Method addToGroup = GlobalMatchSqlite.class.getDeclaredMethod("addToGlobalIdGroup", ArrayList.class);
		addToGroup.setAccessible(true);
		addToGroup.invoke(tool, new ArrayList<>(List.of(200, 201, 202)));

		assertAll(
				() -> assertEquals(Map.of(200, Set.of(200, 201, 202)), groups, "the group stays intact with the new row"),
				() -> assertEquals(Map.of(200, 200, 201, 200, 202, 200), links, "every row points to group 200"));
	}

	private void row(String person, int hash1, int hash2, int hash3, int hash5) {
		int rowNumber = nextRow++;
		String pid = hex(1000 + rowNumber);
		int[] hashes = { hash1, hash2, hash3, 4000 + rowNumber, hash5 };
		rowsOfPerson.computeIfAbsent(person, p -> new ArrayList<>()).add(pid);
		StringBuilder line = new StringBuilder("001,Test Project," + pid);
		for (int column = 0; column < 10; column++) {
			line.append(',');
			if (column < hashes.length && hashes[column] != 0) {
				line.append(hex(hashes[column]));
			}
		}
		lines.add(line.toString());
	}

	// 64 hex digits, the shape of a SHA-256 value. Values sort in number order.
	private static String hex(int value) {
		return String.format("%064X", value);
	}

	/** Runs load, match rule 0 and report in a new project folder. Returns PIDHASH -> Global ID. */
	private Map<String, String> runTool(Path root) throws Exception {
		Path data = createProject(root);
		Path output = data.resolve("output");
		Files.write(data.resolve("input").resolve("hashes_001.csv"), lines);
		createTables(data.resolve("matching.db"));

		GlobalMatchSqlite tool = new GlobalMatchSqlite(root.toString(), 0);
		tool.processInputFiles(1, "hashes", ".csv");
		tool.runMatchRules(2, new ArrayList<>(List.of(0)));
		tool.createReport1("All");

		Path report;
		try (Stream<Path> files = Files.list(output)) {
			report = files.filter(f -> f.getFileName().toString().startsWith("report1-All-")).findFirst().orElseThrow();
		}
		Map<String, String> globalIdOfRow = new HashMap<>();
		for (String line : Files.readAllLines(report).subList(1, lines.size())) {
			String[] cell = line.split(",");
			globalIdOfRow.put(cell[2], cell[3]);
		}
		return globalIdOfRow;
	}

	private static Path createProject(Path root) throws Exception {
		Path data = Files.createDirectories(root.resolve("data"));
		Files.createDirectories(data.resolve("input"));
		Files.createDirectories(data.resolve("output"));
		Files.createDirectories(data.resolve("processed"));
		Path config = Files.createDirectories(root.resolve("config"));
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
		return data;
	}

	private static void createTables(Path dbFile) throws Exception {
		String ddl;
		try (InputStream in = JoinMatchGroupsTest.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
			ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
				Statement statement = db.createStatement()) {
			for (String sql : ddl.split(";")) {
				if (sql.trim().toUpperCase().startsWith("CREATE TABLE")) {
					statement.execute(sql);
				}
			}
		}
	}
}
