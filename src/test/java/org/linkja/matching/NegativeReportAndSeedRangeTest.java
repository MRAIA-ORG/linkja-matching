package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
 * Checks that the report step refuses pre-existing negative Global IDs in
 * GlobalMatch and that --seed values past Integer.MAX_VALUE (2147483647) stop
 * with a clear --seed range message instead of generic Valid params text.
 */
@Execution(ExecutionMode.CONCURRENT)
class NegativeReportAndSeedRangeTest {

	private static final String REPLACE_REPORTS_WARNING =
			"The new Global IDs can repeat IDs from earlier reports, so replace all earlier reports with new reports.";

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
				"MatchingRules=3"));
		seedFile = config.resolve("global-match-globalId.txt");
		Files.write(seedFile, List.of("0 | start"));
		createSchema();
	}

	@Test
	void reportRefusesAllNegativeGlobalIds() throws Exception {
		List<String> seed = List.of("-5 | start");
		Files.write(seedFile, seed);
		insert(-10, "P1", "a");
		insert(-5, "P2", "b");

		Run run = run("--report", "All", "--seed", "5");

		assertAll(
				() -> assertStoppedWithGuidance(run, "-10"),
				() -> assertNoReport(),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void reportRefusesMixedPositiveAndNegativeGlobalIds() throws Exception {
		List<String> seed = List.of("-2147483648 | start");
		Files.write(seedFile, seed);
		insert(Integer.MAX_VALUE, "P1", "a");
		insert(Integer.MIN_VALUE, "P2", "b");

		Run run = run("--report", "All", "--seed", Integer.toString(Integer.MAX_VALUE));

		assertAll(
				() -> assertStoppedWithGuidance(run, Integer.toString(Integer.MIN_VALUE)),
				() -> assertNoReport(),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void reportRefusesNegativeOneGlobalId() throws Exception {
		List<String> seed = List.of("10 | start");
		Files.write(seedFile, seed);
		insert(5, "P1", "a");
		insert(-1, "P2", "b");

		Run run = run("--report", "All");

		assertAll(
				() -> assertStoppedWithGuidance(run, "-1"),
				() -> assertNoReport(),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void windowReportRefusesNegativeGlobalIdsAndShowsGuidance() throws Exception {
		List<String> seed = List.of("10 | start");
		Files.write(seedFile, seed);
		insert(5, "P1", "a");
		insert(-3, "P2", "b");

		Run run = runClass(WindowReportProbe.class.getName(), root.toString());
		String log = readLog();

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertLineContainsAll(run.console(), "report step failed", "-3", "new seed above 0", "--seed",
						"seed box", REPLACE_REPORTS_WARNING),
				() -> assertTrue(run.console().contains("Log file: "), run.console()),
				() -> assertLineContainsAll(log, "report step failed", "-3", "new seed above 0", "--seed", "seed box",
						REPLACE_REPORTS_WARNING),
				() -> assertNoReport(),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void seedOptionAboveMaxIntStopsWithOutOfRangeMessage() throws Exception {
		List<String> seed = List.of("8 | start");
		Files.write(seedFile, seed);
		insert(7, "P1", "a");

		Run run = run("--report", "All", "--seed", "2147483648");

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertLineContainsAll(run.console(), "--seed", "2147483648", "out of range", "2147483647"),
				() -> assertFalse(run.console().contains("Valid params"), run.console()),
				() -> assertNoReport(),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void nonNumericSeedOptionStopsWithSeedMessage() throws Exception {
		List<String> seed = List.of("8 | start");
		Files.write(seedFile, seed);
		insert(7, "P1", "a");

		Run run = run("--report", "All", "--seed", "abc");

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertLineContainsAll(run.console(), "--seed", "abc", "2147483647"),
				() -> assertFalse(run.console().contains("Valid params"), run.console()),
				() -> assertNoReport(),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void seedOptionAtMaxIntSucceedsOnPositiveDatabase() throws Exception {
		Files.write(seedFile, List.of("8 | start"));
		insert(Integer.MAX_VALUE, "P1", "a");

		Run run = run("--report", "All", "--seed", Integer.toString(Integer.MAX_VALUE));

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertTrue(Files.readString(seedFile).startsWith("2147483647 | ")),
				() -> {
					try (Stream<Path> files = Files.list(output)) {
						assertEquals(1, files.count());
					}
				});
	}

	/** Calls the window report step path and prints the formatted failure text. */
	static final class WindowReportProbe {
		public static void main(String[] args) {
			try {
				GlobalMatchTasks.runReportStep(args[0], "All", ignored -> {
				});
				throw new AssertionError("expected report step to fail");
			} catch (StepFailedException failure) {
				System.out.println(StepTaskRunner.failureText("report", failure, GlobalMatchSqlite.lastWrittenLog()));
			}
		}
	}

	private void assertStoppedWithGuidance(Run run, String negativeId) throws Exception {
		assertNotEquals(0, run.exitCode(), run.console());
		String log = readLog();
		for (String text : List.of(run.console(), log)) {
			assertLineContainsAll(text, "report step failed", negativeId, "new seed above 0", "--seed", "seed box",
					REPLACE_REPORTS_WARNING);
		}
	}

	private static void assertLineContainsAll(String text, String... parts) {
		boolean matched = text.lines().anyMatch(line -> {
			for (String part : parts) {
				if (!line.contains(part)) {
					return false;
				}
			}
			return true;
		});
		assertTrue(matched, "no single line with " + List.of(parts) + ": " + text);
	}

	private String readLog() throws Exception {
		try (Stream<Path> files = Files.list(processed)) {
			Path logFile = files.filter(f -> f.getFileName().toString().startsWith("match-log-"))
					.findFirst().orElseThrow();
			return Files.readString(logFile);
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
		return runClass(GlobalMatchSqlite.class.getName(), args.toArray(String[]::new));
	}

	private Run runClass(String mainClass, String... args) throws Exception {
		Path console = Files.createTempFile(root, "console", ".txt");
		List<String> command = new ArrayList<>(List.of(
				Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"-cp", System.getProperty("java.class.path"), mainClass));
		command.addAll(List.of(args));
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

	private void insert(int globalId, String pidhash, String hash1) throws SQLException {
		StringBuilder values = new StringBuilder();
		for (int i = 2; i <= 10; i++) {
			values.append(",'").append(pidhash).append('-').append(hash1).append('-').append(i).append('\'');
		}
		sql("INSERT INTO GlobalMatch (globalId,siteId,projectId,pidhash,hash1,hash2,hash3,hash4,hash5,hash6,hash7,"
				+ "hash8,hash9,hash10) VALUES (" + globalId + ",'001','Test','" + pidhash + "','" + hash1 + "'" + values
				+ ")");
	}

	private void sql(String statementText) throws SQLException {
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database);
				Statement statement = db.createStatement()) {
			statement.execute(statementText);
		}
	}

	private void createSchema() throws Exception {
		String ddl;
		try (InputStream in = NegativeReportAndSeedRangeTest.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
			ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		for (String statement : ddl.split(";")) {
			if (statement.trim().startsWith("CREATE")) {
				sql(statement);
			}
		}
	}
}
