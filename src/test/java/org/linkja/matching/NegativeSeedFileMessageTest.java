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
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Checks safe-seed guidance when a project's seed file holds a negative value
 * and no new seed is given on the command line or in the window tasks.
 */
@Execution(ExecutionMode.CONCURRENT)
class NegativeSeedFileMessageTest {

	private static final String SEED_FILE_NAME = "global-match-globalId.txt";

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
		createSchema();
	}

	@ParameterizedTest
	@ValueSource(strings = { "--load", "--match 3", "--match 3 --seed 0", "--report All" })
	void cliStepsWithNegativeSeedFileShowSafeSeedGuidance(String step) throws Exception {
		List<String> seed = List.of("-5 | x");
		Files.write(seedFile, seed);
		Path inputFile = root.resolve("data/input/hashes_001.csv");
		Files.write(inputFile, List.of(
				"siteid,projectid,PIDHASH,hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10",
				loadRow()));
		insert(0, "P1", "a");

		Run run = run(step.split(" "));
		String log = readLog();

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertNegativeSeedGuidance(run.console(), "-5"),
				() -> assertNegativeSeedGuidance(log, "-5"),
				() -> assertTrue(Files.exists(inputFile), "input file was moved"),
				() -> assertEquals(0, queryInt("SELECT COUNT(*) FROM InclusionPatients")),
				() -> assertEquals(0, queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertNoReport(),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void windowMatchWithZeroSeedShowsSafeSeedGuidance() throws Exception {
		List<String> seed = List.of("-5 | x");
		Files.write(seedFile, seed);
		insert(0, "P1", "a");

		Run run = runClass(WindowProbe.class.getName(), "match-fail", root.toString(), "0");
		String log = readLog();

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertNegativeSeedGuidance(run.console(), "-5"),
				() -> assertTrue(run.console().contains("Log file: "), run.console()),
				() -> assertNegativeSeedGuidance(log, "-5"),
				() -> assertEquals(0, queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void windowReportWithNegativeSeedFileShowsSafeSeedGuidance() throws Exception {
		List<String> seed = List.of("-5 | x");
		Files.write(seedFile, seed);
		insert(7, "P1", "a");

		Run run = runClass(WindowProbe.class.getName(), "report-fail", root.toString());
		String log = readLog();

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertNegativeSeedGuidance(run.console(), "-5"),
				() -> assertTrue(run.console().contains("Log file: "), run.console()),
				() -> assertNegativeSeedGuidance(log, "-5"),
				() -> assertNoReport(),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void minimumIntNegativeSeedFileNamesExactValue() throws Exception {
		List<String> seed = List.of(Integer.MIN_VALUE + " | x");
		Files.write(seedFile, seed);
		insert(0, "P1", "a");

		Run run = run("--match", "3");
		String log = readLog();

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertNegativeSeedGuidance(run.console(), Integer.toString(Integer.MIN_VALUE)),
				() -> assertNegativeSeedGuidance(log, Integer.toString(Integer.MIN_VALUE)),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void positiveSeedRecoversFromNegativeSeedFileOnCliAndWindow() throws Exception {
		Files.write(seedFile, List.of("-5 | x"));
		insert(0, "P1", "a");

		Run cliMatch = run("--match", "3", "--seed", "1000");

		assertAll(
				() -> assertEquals(0, cliMatch.exitCode(), cliMatch.console()),
				() -> assertEquals(1001, queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertTrue(Files.readString(seedFile).startsWith("1001 | ")));

		Files.write(seedFile, List.of("-5 | x"));
		Run windowMatch = runClass(WindowProbe.class.getName(), "match-ok", root.toString(), "2000");

		assertAll(
				() -> assertEquals(0, windowMatch.exitCode(), windowMatch.console()),
				() -> assertEquals(2001, queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertTrue(Files.readString(seedFile).startsWith("2001 | ")));
	}

	/** Calls window step paths in a child process so static state stays isolated. */
	static final class WindowProbe {
		public static void main(String[] args) {
			String mode = args[0];
			String projectRoot = args[1];
			switch (mode) {
			case "match-fail" -> {
				int seed = Integer.parseInt(args[2]);
				try {
					GlobalMatchTasks.runMatchStep(projectRoot, seed, List.of(3), ignored -> {
					});
					throw new AssertionError("expected match step to fail");
				} catch (StepFailedException failure) {
					System.out.println(StepTaskRunner.failureText("match", failure, GlobalMatchSqlite.lastWrittenLog()));
				}
			}
			case "match-ok" -> {
				int seed = Integer.parseInt(args[2]);
				GlobalMatchTasks.runMatchStep(projectRoot, seed, List.of(3), ignored -> {
				});
			}
			case "report-fail" -> {
				try {
					GlobalMatchTasks.runReportStep(projectRoot, "All", ignored -> {
					});
					throw new AssertionError("expected report step to fail");
				} catch (StepFailedException failure) {
					System.out.println(StepTaskRunner.failureText("report", failure, GlobalMatchSqlite.lastWrittenLog()));
				}
			}
			default -> throw new IllegalArgumentException(mode);
			}
		}
	}

	private static void assertNegativeSeedGuidance(String text, String negativeValue) {
		String line = findLineContainingAll(text,
				"seed file",
				SEED_FILE_NAME,
				negativeValue,
				"Run the match step with a seed above 0",
				"--seed",
				"seed box",
				"no lower than the highest Global ID",
				"earlier report",
				"Global Id ending seed",
				"match logs",
				"replace all earlier reports",
				"new Global IDs",
				"repeat earlier ones",
				Integer.toString(Integer.MAX_VALUE));
		assertFalse(line.contains("does not exist"), line);
		assertFalse(line.toLowerCase(Locale.ROOT).contains("database"), line);
		assertFalse(line.toLowerCase(Locale.ROOT).contains("globalmatch"), line);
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

	private void createSchema() throws Exception {
		String ddl;
		try (InputStream in = NegativeSeedFileMessageTest.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
			ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		for (String statement : ddl.split(";")) {
			if (statement.trim().startsWith("CREATE")) {
				sql(statement);
			}
		}
	}
}
