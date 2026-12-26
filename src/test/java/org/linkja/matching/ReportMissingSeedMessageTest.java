package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Checks the report error message when the seed file is missing, empty, or
 * damaged, and checks that unreadable or broken-symlink seed files and the
 * load and match steps with a missing seed file keep their existing seed error
 * text.
 */
@Execution(ExecutionMode.CONCURRENT)
class ReportMissingSeedMessageTest {

	private static final String SEED_FILE_NAME = "global-match-globalId.txt";
	private static final String MISSING_REPORT_GUIDANCE = "Run the match step with a seed above 0";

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
		seedFile = config.resolve(SEED_FILE_NAME);
		createSchema(database);
	}

	@Test
	void reportWithoutSeedFileTellsUserToRunMatchWithSeedAboveZero() throws Exception {
		insert(0, "P1", "a");

		Run run = run("--report", "All");
		String log = readLog();

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertMissingSeedGuidance(run.console()),
				() -> assertMissingSeedGuidance(log),
				() -> assertNoReport(),
				() -> assertTrue(Files.notExists(seedFile), "seed file was created"));
	}

	@Test
	void reportWithoutSeedFileInWindowShowsGuidanceAndLogPath() throws Exception {
		insert(0, "P1", "a");

		Run run = runClass(WindowReportProbe.class.getName(), root.toString());
		String log = readLog();

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertMissingSeedGuidance(run.console()),
				() -> assertTrue(run.console().contains("Log file: "), run.console()),
				() -> assertMissingSeedGuidance(log),
				() -> assertNoReport(),
				() -> assertTrue(Files.notExists(seedFile), "seed file was created"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "empty", "damaged" })
	void reportWithEmptyOrDamagedSeedFileShowsSafeSeedGuidance(String state) throws Exception {
		String expectedDetail;
		switch (state) {
		case "empty" -> {
			Files.write(seedFile, List.of());
			expectedDetail = "seed file is empty";
		}
		case "damaged" -> {
			Files.writeString(seedFile, "not-a-seed\n");
			expectedDetail = "not-a-seed";
		}
		default -> throw new IllegalArgumentException(state);
		}
		insert(0, "P1", "a");

		Run run = run("--report", "All");
		String log = readLog();

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertSafeSeedGuidance(run.console(), expectedDetail),
				() -> assertSafeSeedGuidance(log, expectedDetail),
				() -> assertNoReport());
	}

	@Test
	void reportWithUnreadableExistingSeedFileKeepsExistingMessage() throws Exception {
		Files.write(seedFile, List.of("8 | start"));
		insert(7, "P1", "a");
		seedFile.toFile().setReadable(false);
		try {
			assumeFalse(Files.isReadable(seedFile), "this user can read every file");

			Run run = run("--report", "All");
			String log = readLog();

			assertExistingSeedFailure(run, log);
		} finally {
			seedFile.toFile().setReadable(true);
		}
	}

	@Test
	void reportWithBrokenSeedSymlinkKeepsExistingMessage() throws Exception {
		Path missingTarget = root.resolve("missing-seed-target.txt");
		try {
			Files.createSymbolicLink(seedFile, missingTarget);
		} catch (UnsupportedOperationException | FileSystemException e) {
			Assumptions.abort("cannot create symbolic links here: " + e);
		}
		insert(0, "P1", "a");

		Run run = run("--report", "All");
		String log = readLog();

		assertExistingSeedFailure(run, log);
	}

	@ParameterizedTest
	@ValueSource(strings = { "--load", "--match 3" })
	void loadAndMatchWithMissingSeedFileKeepExistingMessage(String step) throws Exception {
		Path inputFile = root.resolve("data/input/hashes_001.csv");
		Files.write(inputFile, List.of(
				"siteid,projectid,PIDHASH,hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10",
				loadRow()));
		insert(0, "P1", "a");

		Run run = run(step.split(" "));
		String log = readLog();

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertLineContainsAll(run.console(), "seed file step failed", SEED_FILE_NAME),
				() -> assertLineContainsAll(log, "seed file step failed", SEED_FILE_NAME),
				() -> assertFalse(run.console().contains(MISSING_REPORT_GUIDANCE), run.console()),
				() -> assertFalse(log.contains(MISSING_REPORT_GUIDANCE), log),
				() -> assertTrue(Files.exists(inputFile), "input file was moved"),
				() -> assertEquals(0, queryInt("SELECT COUNT(*) FROM InclusionPatients")),
				() -> assertEquals(0, queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")));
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

	private void assertExistingSeedFailure(Run run, String log) {
		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertLineContainsAll(run.console(), "seed file step failed", SEED_FILE_NAME),
				() -> assertLineContainsAll(log, "seed file step failed", SEED_FILE_NAME),
				() -> assertFalse(run.console().contains(MISSING_REPORT_GUIDANCE), run.console()),
				() -> assertFalse(log.contains(MISSING_REPORT_GUIDANCE), log),
				() -> assertFalse(run.console().contains("does not exist"), run.console()),
				() -> assertFalse(log.contains("does not exist"), log),
				() -> assertNoReport());
	}

	private static void assertMissingSeedGuidance(String text) {
		String line = findLineContainingAll(text, SEED_FILE_NAME, "seed file", MISSING_REPORT_GUIDANCE,
				"no lower than the highest Global ID", "earlier reports", "Global Id ending seed", "match logs");
		assertFalse(line.toLowerCase(Locale.ROOT).contains("database"), line);
		assertFalse(line.toLowerCase(Locale.ROOT).contains("globalmatch"), line);
	}

	private static void assertSafeSeedGuidance(String text, String detail) {
		String line = findLineContainingAll(text, "seed file step failed", SEED_FILE_NAME, detail,
				MISSING_REPORT_GUIDANCE, "--seed", "seed box", "no lower than the highest Global ID",
				"earlier report", "Global Id ending seed", "match logs", "replace all earlier reports",
				"new Global IDs", "repeat earlier ones", Integer.toString(Integer.MAX_VALUE));
		assertFalse(line.contains("does not exist"), line);
		assertFalse(line.toLowerCase(Locale.ROOT).contains("database"), line);
		assertFalse(line.toLowerCase(Locale.ROOT).contains("globalmatch"), line);
	}

	private static void assertLineContainsAll(String text, String... parts) {
		findLineContainingAll(text, parts);
	}

	private static String findLineContainingAll(String text, String... parts) {
		return text.lines().filter(line -> {
			for (String part : parts) {
				if (!line.contains(part)) {
					return false;
				}
			}
			return true;
		}).findFirst().orElseThrow(() -> new AssertionError("no single line with " + List.of(parts) + ": " + text));
	}

	private String readLog() throws Exception {
		try (Stream<Path> files = Files.list(processed)) {
			Path logFile = files.filter(f -> f.getFileName().toString().startsWith("match-log-")).findFirst().orElseThrow();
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

	/** One invented input row, 64 hex digits per hash column. */
	private static String loadRow() {
		StringBuilder row = new StringBuilder("001,Test");
		for (int i = 1; i <= 11; i++) {
			row.append(',').append(String.format("%064X", i));
		}
		return row.toString();
	}

	private void insert(int globalId, String pidhash, String hash1) throws SQLException {
		StringBuilder values = new StringBuilder();
		for (int i = 2; i <= 10; i++) {
			values.append(",'").append(pidhash).append('-').append(i).append('\'');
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
		try (InputStream in = ReportMissingSeedMessageTest.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
			ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		for (String statement : ddl.split(";")) {
			if (statement.trim().startsWith("CREATE")) {
				sql(statement);
			}
		}
	}
}
