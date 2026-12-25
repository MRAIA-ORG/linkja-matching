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
 * Makes the match step and the report step fail on invented hash values, and
 * checks that the run stops with an error. Each run is a child process, to read
 * its exit code.
 *
 * The rows go straight into GlobalMatch, so that no test waits for a load.
 */
@Execution(ExecutionMode.CONCURRENT)
class MatchStepFailureTest {

	private static final String SEED = "0 | start";

	@TempDir
	Path root;
	private Path output;
	private Path processed;
	private Path seedFile;
	private Path database;

	/** Result of one run: the exit code and the console text. */
	private record Run(int exitCode, String console) {
	}

	@BeforeEach
	void createProject() throws Exception {
		Path data = Files.createDirectories(root.resolve("data"));
		Files.createDirectories(data.resolve("input"));
		processed = Files.createDirectories(data.resolve("processed"));
		output = Files.createDirectories(data.resolve("output"));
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
		seedFile = Files.write(config.resolve("global-match-globalId.txt"), List.of(SEED));
		createSchema();
	}

	@Test
	void aRuleThatFailsStopsTheRun() throws Exception {
		insert(0, "P1", "a");
		insert(0, "P2", "b");
		sql("DROP INDEX match3"); // rule 3 reads through this index

		Run run = run("--match", "3");

		assertStopped(run, "match step failed in rule 3", "match3");
	}

	@Test
	void aMatchedPatientThatCannotGetAnIdStopsTheRun() throws Exception {
		insert(0, "P1", "a");
		insert(0, "P2", "a");
		sql(refuseId(1));

		Run run = run("--match", "3");

		assertStopped(run, "match step failed in the ID step for matched patients", "refused by the test");
	}

	@Test
	void anUnmatchedPatientThatCannotGetAnIdStopsTheRun() throws Exception {
		insert(0, "P1", "a");
		insert(0, "P2", "b");
		sql(refuseId(1));

		Run run = run("--match", "3");

		assertStopped(run, "match step failed in the ID step for unmatched patients", "refused by the test");
	}

	@Test
	void aRowWithNoGlobalIdStopsTheReport() throws Exception {
		insert(7, "P1", "a");
		insert(0, "P2", "b");
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '001', 'Test', 'P3')");

		Run run = run("--report", "All");

		assertAll(
				() -> assertStopped(run, "report step failed", "no Global ID"),
				() -> assertNoReport(),
				() -> assertEquals(List.of(SEED), Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void aReportQueryThatFailsLeavesNoReport() throws Exception {
		insert(7, "P1", "a");
		insert(8, "P2", "b");
		sql("DROP VIEW report1");
		// the query fails on the second row, after the first line of the report
		sql("CREATE VIEW report1 AS SELECT siteId, projectId, pidhash, "
				+ "CASE pidhash WHEN 'P2' THEN abs(-9223372036854775808) ELSE globalId END AS globalId FROM GlobalMatch");

		Run run = run("--report", "All");

		assertAll(
				() -> assertStopped(run, "report step failed", "integer overflow"),
				() -> assertNoReport());
	}

	@Test
	void aSeedFileThatCannotBeWrittenStopsTheReport() throws Exception {
		insert(7, "P1", "a");
		seedFile.toFile().setWritable(false);
		assumeFalse(Files.isWritable(seedFile), "this user can write every file");

		Run run = run("--report", "All");

		assertAll(
				() -> assertStopped(run, "seed file step failed", "global-match-globalId.txt"),
				() -> assertNoReport());
	}

	@Test
	void aValidMatchAndReportDoNotStopTheRun() throws Exception {
		insert(0, "P1", "a");
		insert(0, "P2", "a");
		insert(0, "P3", "b");

		Run match = run("--match", "3");
		Run report = run("--report", "All");

		assertAll(
				() -> assertEquals(0, match.exitCode(), match.console()),
				() -> assertEquals(0, report.exitCode(), report.console()),
				() -> assertEquals(4, Files.readAllLines(reports().get(0)).size()));
	}

	private void insert(int globalId, String pidhash, String hash1) throws SQLException {
		// hash2 to hash10 differ for each row, so that only hash1 can match
		StringBuilder values = new StringBuilder();
		for (int i = 2; i <= 10; i++) {
			values.append(",'").append(pidhash).append('-').append(i).append('\'');
		}
		sql("INSERT INTO GlobalMatch (globalId,siteId,projectId,pidhash,hash1,hash2,hash3,hash4,hash5,hash6,hash7,"
				+ "hash8,hash9,hash10) VALUES (" + globalId + ",'001','Test','" + pidhash + "','" + hash1 + "'" + values
				+ ")");
	}

	private static String refuseId(int row) {
		return "CREATE TRIGGER refuse_id BEFORE UPDATE ON GlobalMatch WHEN NEW.id = " + row
				+ " AND NEW.globalId > 0 BEGIN SELECT RAISE(ABORT, 'row refused by the test'); END";
	}

	/** The run fails, and one line on the console and one in the log have all the parts. */
	private void assertStopped(Run run, String step, String cause) throws Exception {
		assertNotEquals(0, run.exitCode(), run.console());
		String log;
		try (Stream<Path> files = Files.list(processed)) {
			Path logFile = files.filter(f -> f.getFileName().toString().startsWith("match-log-")).findFirst().orElseThrow();
			log = Files.readString(logFile);
		}
		for (String text : List.of(run.console(), log)) {
			assertTrue(text.lines().anyMatch(line -> line.contains(step) && line.contains(cause)),
					"no line with \"" + step + "\" and \"" + cause + "\": " + text);
		}
	}

	private List<Path> reports() throws Exception {
		try (Stream<Path> files = Files.list(output)) {
			return files.toList();
		}
	}

	private void assertNoReport() throws Exception {
		assertEquals(List.of(), reports());
	}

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

	private void sql(String statementText) throws SQLException {
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database);
				Statement statement = db.createStatement()) {
			statement.execute(statementText);
		}
	}

	private void createSchema() throws Exception {
		String ddl;
		try (InputStream in = MatchStepFailureTest.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
			ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		for (String statement : ddl.split(";")) {
			if (statement.trim().startsWith("CREATE")) {
				sql(statement);
			}
		}
	}
}
