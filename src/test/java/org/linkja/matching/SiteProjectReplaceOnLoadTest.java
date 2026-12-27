package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/**
 * Checks that a loaded file replaces the stored rows of its site and project,
 * in the same transaction as its inserts. Each step is a child process, to read
 * its exit code and console.
 */
@Execution(ExecutionMode.CONCURRENT)
class SiteProjectReplaceOnLoadTest {

	// invented values, 64 hex digits
	private static final String P1 = "D1".repeat(32);
	private static final String P2 = "D2".repeat(32);
	private static final String P3 = "D3".repeat(32);
	private static final String P4 = "D4".repeat(32);
	private static final String E1 = "E1".repeat(32);
	private static final String E2 = "E2".repeat(32);
	private static final String H_WRONG = "A1".repeat(32);
	private static final String H_FIXED = "A2".repeat(32);

	private static final String REPLACED = "replaced prior rows";

	@TempDir
	Path root;

	private record Run(int exitCode, String console) {
	}

	@BeforeEach
	void createProject() throws Exception {
		TwoProjectTestSupport.createProject(root, "0 | start");
	}

	@Test
	void aCorrectedFileReplacesTheRowsAndFixesTheGlobalIds() throws Exception {
		write("hashes_001.csv", included("001", "ProjA", P1, H_WRONG), included("001", "ProjA", P3, P3),
				excluded("001", "ProjA", E1));
		write("hashes_002.csv", included("002", "ProjA", P2, H_WRONG));
		assertFalse(load().console().contains(REPLACED), "a first load replaces nothing");
		run("--match", "3");
		var before = TwoProjectTestSupport.globalMatchRows(database());
		assertEquals(before.get(P1), before.get(P2), "the wrong hash joins the two sites");

		write("hashes_001_corrected.csv", included("001", "ProjA", P1, H_FIXED), included("001", "ProjA", E1, E1),
				excluded("001", "ProjA", E2));
		Run corrected = load();
		run("--match", "3");
		run("--report", "All");

		List<String> report = report();
		String message = "replaced prior rows for site 001, project ProjA: removed 3 row(s) "
				+ "(2 from InclusionPatients, 1 from ExclusionPatients)";
		assertAll(
				() -> assertEquals(List.of(P1 + " " + H_FIXED, E1 + " " + E1), rows("InclusionPatients", "001", "ProjA")),
				() -> assertEquals(List.of(P1 + " " + H_FIXED, E1 + " " + E1), rows("GlobalMatch", "001", "ProjA")),
				() -> assertEquals(List.of(E2 + " " + E2), rows("ExclusionPatients", "001", "ProjA")),
				() -> assertEquals(List.of(P2 + " " + H_WRONG), rows("InclusionPatients", "002", "ProjA")),
				() -> assertNotEquals(globalIds(report, P1), globalIds(report, P2), report.toString()),
				() -> assertEquals(List.of(), globalIds(report, P3), report.toString()),
				() -> assertEquals(1, globalIds(report, E1).size(), report.toString()),
				() -> assertTrue(corrected.console().contains(message), corrected.console()),
				() -> assertTrue(log().contains(message), log()));
	}

	@Test
	void otherSitesAndProjectsKeepTheirRows() throws Exception {
		write("hashes_1.csv", included("001", "ProjA", P1, P1), excluded("001", "ProjA", E1),
				included("001", "ProjB", P2, P2), excluded("001", "ProjB", E1),
				included("002", "ProjA", P3, P3), excluded("002", "ProjA", E1));
		load();
		List<List<String>> others = otherRows();

		write("hashes_excluded_only.csv", excluded("001", "ProjA", E2));
		load();
		assertAll(
				() -> assertEquals(List.of(), rows("InclusionPatients", "001", "ProjA")),
				() -> assertEquals(List.of(E2 + " " + E2), rows("ExclusionPatients", "001", "ProjA")),
				() -> assertEquals(others, otherRows()));

		write("hashes_included_only.csv", included("001", "ProjA", P4, P4));
		load();
		assertAll(
				() -> assertEquals(List.of(P4 + " " + P4), rows("InclusionPatients", "001", "ProjA")),
				() -> assertEquals(List.of(), rows("ExclusionPatients", "001", "ProjA")),
				() -> assertEquals(others, otherRows()));
	}

	@Test
	void aBadHashFormAfterAValidRowRestoresThePriorRows() throws Exception {
		loadPriorRows();

		write("hashes_corrected.csv", included("001", "ProjA", P2, P2), included("001", "ProjA", P3, "not-a-hash"));

		assertPriorRowsSurvive(run("--load"));
	}

	@Test
	void aRefusedExcludedRowRestoresThePriorRows() throws Exception {
		loadPriorRows();
		sql("CREATE TRIGGER refuse_row BEFORE INSERT ON ExclusionPatients WHEN NEW.pidhash = '" + E2 + "' "
				+ "BEGIN SELECT RAISE(ABORT, 'row refused by the test'); END");

		write("hashes_corrected.csv", included("001", "ProjA", P2, P2), excluded("001", "ProjA", E2));

		assertPriorRowsSurvive(run("--load"));
	}

	@Test
	void aPipeFileWithTwoSitesReplacesEachPairOnce() throws Exception {
		write("hashes_1.csv", included("001", "ProjA", P1, P1), included("002", "ProjA", P2, P2));
		load();
		List<String> lines = new ArrayList<>(List.of("siteid|projectid|PIDHASH|hash1|hash2|hash3|hash4|hash5|hash6|"
				+ "hash7|hash8|hash9|hash10"));
		Stream.of(included("001", "ProjA", P3, P3), included("002", "ProjA", P4, P4),
				included("001", "ProjA", E1, E1), included("002", "ProjA", E2, E2))
				.forEach(row -> lines.add(row.replace(',', '|')));
		Files.write(root.resolve("data/input/hashes_2.txt"), lines);

		Run run = run("--load", "--prefix", "hashes", "--suffix", ".txt");

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertEquals(List.of(P3 + " " + P3, E1 + " " + E1), rows("InclusionPatients", "001", "ProjA")),
				() -> assertEquals(List.of(P4 + " " + P4, E2 + " " + E2), rows("InclusionPatients", "002", "ProjA")),
				() -> assertTrue(run.console().contains(removedOne("001")), run.console()),
				() -> assertTrue(run.console().contains(removedOne("002")), run.console()));
	}

	@Test
	void aFileWithNoValidRowRemovesNothing() throws Exception {
		loadPriorRows();

		write("hashes_header_only.csv");
		write("hashes_invalid_only.csv", included("001", "ProjA", "NULL", P2));
		Run run = load();

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertPriorRows(),
				() -> assertFalse(run.console().contains(REPLACED), run.console()),
				() -> assertFalse(log().contains(REPLACED), log()));
	}

	private void loadPriorRows() throws Exception {
		write("hashes_1.csv", included("001", "ProjA", P1, P1), excluded("001", "ProjA", E1));
		load();
	}

	private void assertPriorRows() throws SQLException {
		assertAll(
				() -> assertEquals(List.of(P1 + " " + P1), rows("InclusionPatients", "001", "ProjA")),
				() -> assertEquals(List.of(E1 + " " + E1), rows("ExclusionPatients", "001", "ProjA")),
				() -> assertEquals(List.of(P1 + " " + P1), rows("GlobalMatch", "001", "ProjA")));
	}

	private void assertPriorRowsSurvive(Run run) throws Exception {
		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertTrue(run.console().contains("load step failed"), run.console()),
				() -> assertPriorRows(),
				() -> assertTrue(Files.isRegularFile(root.resolve("data/input/hashes_corrected.csv"))),
				() -> assertFalse(log().contains(REPLACED), log()));
	}

	private static String removedOne(String site) {
		return "replaced prior rows for site " + site + ", project ProjA: removed 1 row(s) "
				+ "(1 from InclusionPatients, 0 from ExclusionPatients)";
	}

	/** A row for the match. hash4 is the pidhash, so it is unique to the patient. */
	private static String included(String site, String project, String pidhash, String hash1) {
		return TwoProjectTestSupport.row(site, project, pidhash, hash1, pidhash.equals("NULL") ? hash1 : pidhash);
	}

	/** A row with no hash3 and no hash4 is kept out of the match. hash1 is the pidhash. */
	private static String excluded(String site, String project, String pidhash) {
		return TwoProjectTestSupport.row(site, project, pidhash, pidhash, "");
	}

	private void write(String fileName, String... rows) throws Exception {
		TwoProjectTestSupport.writeInput(root, fileName, rows);
	}

	private Run load() throws Exception {
		return run("--load");
	}

	/** Runs one command-line step. A load can fail on purpose, so only the caller checks it. */
	private Run run(String... step) throws Exception {
		Path console = Files.createTempFile(root, "console", ".txt");
		List<String> command = new ArrayList<>(List.of(
				Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"-cp", System.getProperty("java.class.path"),
				GlobalMatchSqlite.class.getName(), "--directory", root.toString()));
		command.addAll(List.of(step));
		Process process = new ProcessBuilder(command)
				.redirectErrorStream(true)
				.redirectOutput(console.toFile())
				.start();
		if (!process.waitFor(2, TimeUnit.MINUTES)) {
			process.destroyForcibly();
			throw new IllegalStateException("the run did not end: " + Files.readString(console));
		}
		return new Run(process.exitValue(), Files.readString(console, StandardCharsets.UTF_8));
	}

	private Path database() {
		return root.resolve("data/matching.db");
	}

	/** "pidhash hash1" of each row of one site and project, in insert order. */
	private List<String> rows(String table, String site, String project) throws SQLException {
		List<String> found = new ArrayList<>();
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database());
				Statement statement = db.createStatement();
				ResultSet rows = statement.executeQuery("SELECT pidhash, hash1 FROM " + table + " WHERE siteId = '"
						+ site + "' AND projectId = '" + project + "' ORDER BY id")) {
			while (rows.next()) {
				found.add(rows.getString(1) + " " + rows.getString(2));
			}
		}
		return found;
	}

	/** Both patient tables of the two pairs that no replacement file names. */
	private List<List<String>> otherRows() throws SQLException {
		return List.of(
				rows("InclusionPatients", "001", "ProjB"), rows("ExclusionPatients", "001", "ProjB"),
				rows("InclusionPatients", "002", "ProjA"), rows("ExclusionPatients", "002", "ProjA"));
	}

	private void sql(String statementText) throws SQLException {
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database());
				Statement statement = db.createStatement()) {
			statement.execute(statementText);
		}
	}

	private String log() throws Exception {
		try (Stream<Path> files = Files.list(root.resolve("data/processed"))) {
			Path logFile = files.filter(f -> f.getFileName().toString().startsWith("match-log-")).findFirst()
					.orElseThrow();
			return Files.readString(logFile);
		}
	}

	private List<String> report() throws Exception {
		try (Stream<Path> files = Files.list(root.resolve("data/output"))) {
			return Files.readAllLines(files.findFirst().orElseThrow());
		}
	}

	private static List<String> globalIds(List<String> report, String pidhash) {
		return report.stream().map(line -> line.split(",")).filter(cells -> cells[2].equals(pidhash))
				.map(cells -> cells[3]).collect(Collectors.toList());
	}
}
