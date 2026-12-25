package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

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
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/**
 * Makes the load step fail on invented hash values, and checks that the run
 * stops with an error. Each run is a child process, to read its exit code.
 *
 * The load step waits one second for each index, so the tests run in parallel.
 */
@Execution(ExecutionMode.CONCURRENT)
class LoadStepFailureTest {

	private static final String HEADER = "siteid,projectid,PIDHASH,hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10";
	private static final String FILE = "hashes_001.csv";

	@TempDir
	Path root;
	private Path input;
	private Path processed;
	private Path database;

	/** Result of one load run: the exit code and the console text. */
	private record Run(int exitCode, String console) {
	}

	@BeforeEach
	void createProject() throws Exception {
		Path data = Files.createDirectories(root.resolve("data"));
		input = Files.createDirectories(data.resolve("input"));
		processed = Files.createDirectories(data.resolve("processed"));
		Files.createDirectories(data.resolve("output"));
		database = data.resolve("matching.db");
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
		createTables();
	}

	@Test
	void aRefusedRowStopsTheRun() throws Exception {
		writeInput(row("P1"), row("P2"), row("P3"));
		sql(refuse("InclusionPatients", "P2"));

		Run run = load();

		assertStopped(run);
		assertFileNotStored();
	}

	@Test
	void aFileThatCannotBeReadStopsTheRun() throws Exception {
		writeInput(row("P1"));
		input.resolve(FILE).toFile().setReadable(false);
		assumeFalse(Files.isReadable(input.resolve(FILE)), "this user can read every file");

		assertStopped(load());
	}

	@Test
	void anIndexThatCannotBeMadeStopsTheRun() throws Exception {
		writeInput(row("P1"));
		sql("CREATE TABLE match0 (x)"); // the index match0 cannot take this name

		Run run = load();

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertNamed(run, "load step failed", "matching.db", "match0"));
	}

	@Test
	void aRowThatIsDroppedWithNoErrorStopsTheRun() throws Exception {
		writeInput(row("P1"), row("P2"), row("NULL"), excludedRow("P4"));
		sql("CREATE TRIGGER drop_row BEFORE INSERT ON InclusionPatients WHEN NEW.pidhash = 'P2' "
				+ "BEGIN SELECT RAISE(IGNORE); END");

		Run run = load();

		assertStopped(run);
		assertNamed(run, "4 data rows", "1 stored for matching", "1 written to the .bad file", "1 held for exclusion");
		assertFileNotStored();
	}

	@Test
	void aRejectedRowThatCannotBeWrittenStopsTheRun() throws Exception {
		writeInput(row("P1"), row("NULL"));
		Files.createDirectory(input.resolve("hashes_001.bad"));

		Run run = load();

		assertStopped(run);
		assertNamed(run, "2 data rows", "1 stored for matching", "0 written to the .bad file", "0 held for exclusion");
		assertFileNotStored();
	}

	@Test
	void aRefusedExcludedRowRollsBackTheWholeFile() throws Exception {
		writeInput(row("P1"), excludedRow("P2"), excludedRow("P3"));
		sql(refuse("ExclusionPatients", "P3"));

		Run run = load();

		assertStopped(run);
		assertFileNotStored();
	}

	@Test
	void globalMatchIsRebuiltFromTheCommittedRowsBeforeTheRunStops() throws Exception {
		sql("INSERT INTO InclusionPatients (globalId, pidhash) VALUES (0, 'EARLIER')");
		writeInput(row("P1"), row("P2"));
		sql(refuse("InclusionPatients", "P2"));

		Run run = load();

		assertStopped(run);
		assertEquals(List.of("EARLIER"), pidhashes("GlobalMatch"));
	}

	@Test
	void aRebuildThatFailsKeepsTheOldGlobalMatch() throws Exception {
		sql("INSERT INTO GlobalMatch (globalId, pidhash) VALUES (0, 'OLD')");
		writeInput(row("P1"));
		sql(refuse("GlobalMatch", "P1"));

		Run run = load();

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertEquals(List.of("OLD"), pidhashes("GlobalMatch")));
	}

	@Test
	void aBusyDatabaseStopsTheRun() throws Exception {
		writeInput(row("P1"));
		Run run;
		try (Connection other = connect(); Statement lock = other.createStatement()) {
			lock.execute("BEGIN IMMEDIATE");
			run = load();
		}

		assertStopped(run);
		assertFileNotStored();
	}

	@Test
	void aFileThatCannotBeCopiedStopsTheRun() throws Exception {
		writeInput(row("P1"));
		Files.createDirectories(processed.resolve(FILE).resolve("in-the-way"));

		Run run = load();

		assertStopped(run);
		assertNamed(run, "already stored");
		assertEquals(List.of("P1"), pidhashes("GlobalMatch"));
	}

	@Test
	void aFileThatCannotBeDeletedStopsTheRun() throws Exception {
		writeInput(row("P1"));
		input.toFile().setWritable(false);
		try {
			assumeFalse(Files.isWritable(input), "this user can write every folder");

			Run run = load();

			assertStopped(run);
			assertNamed(run, "already stored");
		} finally {
			input.toFile().setWritable(true); // or the temporary folder cannot be removed
		}
	}

	@Test
	void rejectedAndExcludedRowsDoNotStopTheRun() throws Exception {
		writeInput(row("P1"), row("NULL"), excludedRow("P3"));

		Run run = load();

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertEquals(List.of("P1"), pidhashes("InclusionPatients")),
				() -> assertEquals(List.of("P3"), pidhashes("ExclusionPatients")),
				() -> assertEquals(List.of("P1"), pidhashes("GlobalMatch")),
				() -> assertEquals(1, Files.readAllLines(input.resolve("hashes_001.bad")).size()),
				() -> assertTrue(Files.isRegularFile(processed.resolve(FILE))));
	}

	private void writeInput(String... rows) throws Exception {
		List<String> lines = new ArrayList<>(List.of(HEADER));
		lines.addAll(List.of(rows));
		Files.write(input.resolve(FILE), lines);
	}

	private static String row(String pidhash) {
		return "001,Test Project," + pidhash + ",h1,h2,h3,h4,h5,h6,h7,h8,h9,h10";
	}

	/** A row with no hash3 and no hash4 is kept out of the match. */
	private static String excludedRow(String pidhash) {
		return "001,Test Project," + pidhash + ",h1,h2,,,h5,h6,h7,h8,h9,h10";
	}

	private static String refuse(String table, String pidhash) {
		return "CREATE TRIGGER refuse_row BEFORE INSERT ON " + table + " WHEN NEW.pidhash = '" + pidhash
				+ "' BEGIN SELECT RAISE(ABORT, 'row refused by the test'); END";
	}

	/** The run fails, and says on the console and in the log which step and file failed. */
	private void assertStopped(Run run) throws Exception {
		assertNotEquals(0, run.exitCode(), run.console());
		assertNamed(run, "load step failed", FILE);
	}

	private void assertNamed(Run run, String... parts) throws Exception {
		String log;
		try (Stream<Path> files = Files.list(processed)) {
			Path logFile = files.filter(f -> f.getFileName().toString().startsWith("match-log-")).findFirst().orElseThrow();
			log = Files.readString(logFile);
		}
		// the one line that reports the failure, not any line that happens to have a part of it
		String console = failureLine(run.console());
		String logged = failureLine(log);
		for (String part : parts) {
			assertTrue(console.contains(part), "console has no \"" + part + "\": " + run.console());
			assertTrue(logged.contains(part), "log has no \"" + part + "\": " + log);
		}
	}

	private static String failureLine(String text) {
		return text.lines().filter(line -> line.contains("load step failed")).findFirst().orElse("");
	}

	/** No row of the input file is stored, and the file stays in the input folder. */
	private void assertFileNotStored() throws Exception {
		assertEquals(List.of(), pidhashes("InclusionPatients"));
		assertEquals(List.of(), pidhashes("ExclusionPatients"));
		assertTrue(Files.isRegularFile(input.resolve(FILE)), "the file left the input folder");
	}

	private Run load() throws Exception {
		Path console = root.resolve("console.txt");
		Process process = new ProcessBuilder(
				Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"-cp", System.getProperty("java.class.path"),
				GlobalMatchSqlite.class.getName(), "--directory", root.toString(), "--load")
				.redirectErrorStream(true)
				.redirectOutput(console.toFile())
				.start();
		if (!process.waitFor(2, TimeUnit.MINUTES)) {
			process.destroyForcibly();
			throw new IllegalStateException("the load did not end: " + Files.readString(console));
		}
		return new Run(process.exitValue(), Files.readString(console, StandardCharsets.UTF_8));
	}

	private Connection connect() throws SQLException {
		return DriverManager.getConnection("jdbc:sqlite:" + database);
	}

	private void sql(String statementText) throws SQLException {
		try (Connection db = connect(); Statement statement = db.createStatement()) {
			statement.execute(statementText);
		}
	}

	private List<String> pidhashes(String table) throws SQLException {
		List<String> found = new ArrayList<>();
		try (Connection db = connect(); Statement statement = db.createStatement();
				ResultSet rows = statement.executeQuery("SELECT pidhash FROM " + table + " ORDER BY id")) {
			while (rows.next()) {
				found.add(rows.getString(1));
			}
		}
		return found;
	}

	private void createTables() throws Exception {
		String ddl;
		try (InputStream in = LoadStepFailureTest.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
			ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		for (String statement : ddl.split(";")) {
			if (statement.trim().toUpperCase().startsWith("CREATE TABLE")) {
				sql(statement);
			}
		}
	}
}
