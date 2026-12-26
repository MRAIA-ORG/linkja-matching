package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
 * Checks that the match and report steps stop cleanly when the Global ID
 * counter would go past Integer.MAX_VALUE (2147483647), instead of wrapping to
 * negative IDs. Each run is a child process, to read its exit code.
 */
@Execution(ExecutionMode.CONCURRENT)
class MaxGlobalIdTest {

	private static final String NO_MORE_IDS = "no more Global IDs are available";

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
		seedFile = config.resolve("global-match-globalId.txt");
		Files.write(seedFile, List.of("0 | start"));
		createSchema(database);
	}

	@Test
	void unmatchedPatientsAtMaxGlobalIdStopTheRun() throws Exception {
		List<String> seed = List.of("2147483647 | start");
		Files.write(seedFile, seed);
		insert(0, "P1", "a");
		insert(0, "P2", "b");

		Run run = run("--match", "3");

		assertAll(
				() -> assertStopped(run, "match step failed in the ID step for unmatched patients", NO_MORE_IDS),
				() -> assertEquals(0, queryInt("SELECT COUNT(*) FROM GlobalMatch WHERE globalId < 0")),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void matchedPatientsAtMaxGlobalIdStopTheRun() throws Exception {
		List<String> seed = List.of("2147483647 | start");
		Files.write(seedFile, seed);
		insert(0, "P1", "a");
		insert(0, "P2", "a");

		Run run = run("--match", "3");

		assertAll(
				() -> assertStopped(run, "match step failed in the ID step for matched patients", NO_MORE_IDS),
				() -> assertEquals(0, queryInt("SELECT COUNT(*) FROM GlobalMatch WHERE globalId < 0")),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void patientAliasesAtMaxGlobalIdStopTheRun() throws Exception {
		List<String> seed = List.of("2147483647 | start");
		Files.write(seedFile, seed);
		insert(0, "P1", "a");
		insert(0, "P1", "b");

		Run run = run("--match", "3");

		assertAll(
				() -> assertStopped(run, "match step failed in the ID step for alias patients", NO_MORE_IDS),
				() -> assertEquals(0, queryInt("SELECT COUNT(*) FROM GlobalMatch WHERE globalId < 0")),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void patientAliasRoundingPastMaxGlobalIdStopsTheRun() throws Exception {
		List<String> seed = List.of("2147483600 | start");
		Files.write(seedFile, seed);
		insert(0, "P1", "a");
		insert(0, "P1", "b");

		Run run = run("--match", "3");

		assertAll(
				() -> assertStopped(run, "match step failed in the ID step for alias patients", NO_MORE_IDS),
				() -> assertEquals(0, queryInt("SELECT COUNT(*) FROM GlobalMatch WHERE globalId < 0")),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void patientAliasRoundingNearMaxGlobalIdUsesLongMath() throws Exception {
		Files.write(seedFile, List.of("2147483548 | start"));
		insert(0, "P1", "a");
		insert(0, "P1", "b");
		insert(0, "P2", "c");

		Run run = run("--match", "3");

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertEquals(2147483549, queryInt("SELECT MIN(globalId) FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertEquals(2147483601, queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P2'")),
				() -> assertTrue(Files.readString(seedFile).startsWith("2147483601 | ")));
	}

	@Test
	void patientAliasRoundingAtLargestValidCutoffSucceeds() throws Exception {
		Files.write(seedFile, List.of("2147483598 | start"));
		insert(0, "P1", "a");
		insert(0, "P1", "b");

		Run run = run("--match", "3");

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertEquals(2147483599, queryInt("SELECT MIN(globalId) FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertTrue(Files.readString(seedFile).startsWith("2147483600 | ")));
	}

	@Test
	void patientAliasRoundingAtFirstOverflowAliasIdStopsTheRun() throws Exception {
		List<String> seed = List.of("2147483599 | start");
		Files.write(seedFile, seed);
		insert(0, "P1", "a");
		insert(0, "P1", "b");

		Run run = run("--match", "3");

		assertAll(
				() -> assertStopped(run, "match step failed in the ID step for alias patients", NO_MORE_IDS),
				() -> assertEquals(0, queryInt("SELECT COUNT(*) FROM GlobalMatch WHERE globalId < 0")),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void excludedPatientAtMaxGlobalIdStopsTheReport() throws Exception {
		List<String> seed = List.of("2147483647 | start");
		Files.write(seedFile, seed);
		insert(2147483647, "P1", "a");
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '001', 'Test', 'X1')");

		Run run = run("--report", "All");

		assertAll(
				() -> assertStopped(run, "report step failed", NO_MORE_IDS),
				() -> assertNoReport(),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void secondExcludedPatientPastMaxGlobalIdStopsTheReport() throws Exception {
		List<String> seed = List.of("2147483646 | start");
		Files.write(seedFile, seed);
		insert(2147483646, "P1", "a");
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '001', 'Test', 'X1')");
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '001', 'Test', 'X2')");

		Run run = run("--report", "All");

		assertAll(
				() -> assertStopped(run, "report step failed", NO_MORE_IDS),
				() -> assertNoReport(),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void twoNewIdsUpToMaxGlobalIdSucceed() throws Exception {
		Files.write(seedFile, List.of("2147483645 | start"));
		insert(0, "P1", "a");
		insert(0, "P2", "b");

		Run run = run("--match", "3");

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertEquals(2147483646, queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertEquals(2147483647, queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P2'")),
				() -> assertTrue(Files.readString(seedFile).startsWith("2147483647 | ")));
	}

	private void insert(int globalId, String pidhash, String hash1) throws SQLException {
		// hash2 to hash10 differ for each row, so that only hash1 can match
		StringBuilder values = new StringBuilder();
		for (int i = 2; i <= 10; i++) {
			values.append(",'").append(pidhash).append('-').append(hash1).append('-').append(i).append('\'');
		}
		sql("INSERT INTO GlobalMatch (globalId,siteId,projectId,pidhash,hash1,hash2,hash3,hash4,hash5,hash6,hash7,"
				+ "hash8,hash9,hash10) VALUES (" + globalId + ",'001','Test','" + pidhash + "','" + hash1 + "'" + values
				+ ")");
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

	private void assertNoReport() throws Exception {
		try (Stream<Path> files = Files.list(output)) {
			assertEquals(List.of(), files.toList());
		}
	}

	private Run run(String... step) throws Exception {
		List<String> args = new ArrayList<>(List.of("--directory", root.toString()));
		args.addAll(List.of(step));
		Path console = Files.createTempFile(root, "console", ".txt");
		List<String> command = new ArrayList<>(List.of(
				Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"-cp", System.getProperty("java.class.path"), GlobalMatchSqlite.class.getName()));
		command.addAll(args);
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

	private int queryInt(String query) throws SQLException {
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database);
				Statement s = db.createStatement();
				ResultSet rs = s.executeQuery(query)) {
			rs.next();
			return rs.getInt(1);
		}
	}

	private void createSchema(Path dbPath) throws Exception {
		String ddl;
		try (InputStream in = MaxGlobalIdTest.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
			ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		for (String statement : ddl.split(";")) {
			if (statement.trim().startsWith("CREATE")) {
				sql(statement);
			}
		}
	}
}
