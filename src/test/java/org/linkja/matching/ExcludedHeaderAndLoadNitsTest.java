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
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/**
 * Checks report headers for excluded-only sites, rollback when a GlobalMatch
 * insert is ignored, and pipe-delimited excluded rows whose project name has a
 * comma.
 */
@Execution(ExecutionMode.CONCURRENT)
class ExcludedHeaderAndLoadNitsTest {

	private static final String CSV_HEADER =
			"siteid,projectid,PIDHASH,hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10";
	private static final String PIPE_HEADER = CSV_HEADER.replace(',', '|');
	private static final String REPORT_HEADER = "siteId,projectId,pathash,globalId";

	private static final String P1 = "B1".repeat(32);
	private static final String P2 = "B2".repeat(32);
	private static final String P3 = "B3".repeat(32);

	@TempDir
	Path root;
	private Path input;
	private Path processed;
	private Path output;
	private Path seedFile;
	private Path configFile;
	private Path database;

	private record Run(int exitCode, String console) {
	}

	@BeforeEach
	void createProject() throws Exception {
		Path data = Files.createDirectories(root.resolve("data"));
		input = Files.createDirectories(data.resolve("input"));
		processed = Files.createDirectories(data.resolve("processed"));
		output = Files.createDirectories(data.resolve("output"));
		database = data.resolve("matching.db");
		Path config = Files.createDirectories(root.resolve("config"));
		configFile = config.resolve("global-match.properties");
		writeConfig(".csv");
		seedFile = config.resolve("global-match-globalId.txt");
		Files.write(seedFile, List.of("8 | start"));
		createSchema();
	}

	@Test
	void excludedOnlySiteReportIncludesCsvHeader() throws Exception {
		insertGlobalMatch(7, "001", "Test", "P1");
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '002', 'Test', 'X2')");

		Run run = run("--report", "002");

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertEquals(List.of(REPORT_HEADER, "002,Test,X2,9"), Files.readAllLines(singleReport())),
				() -> assertTrue(Files.readString(seedFile).startsWith("9 | ")));
	}

	@Test
	void excludedOnlyAllReportIncludesCsvHeader() throws Exception {
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '002', 'Test', 'X2')");

		Run run = run("--report", "All");

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertEquals(List.of(REPORT_HEADER, "002,Test,X2,9"), Files.readAllLines(singleReport())),
				() -> assertTrue(Files.readString(seedFile).startsWith("9 | ")));
	}

	@Test
	void ignoredInsertIntoGlobalMatchStopsLoadAndKeepsOldRows() throws Exception {
		insertGlobalMatch(5, "001", "Test", "OLD");
		Files.write(input.resolve("hashes_001.csv"), List.of(
				CSV_HEADER,
				includedRow(",", "Test", P1),
				includedRow(",", "Test", P2),
				includedRow(",", "Test", P3)));
		sql("CREATE TRIGGER drop_global_match BEFORE INSERT ON GlobalMatch WHEN NEW.pidhash = '" + P2 + "' "
				+ "BEGIN SELECT RAISE(IGNORE); END");

		Run run = run("--load");

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertFailureLineContains(run, "load step failed", "3 rows read", "2 stored"),
				() -> assertEquals(List.of("OLD"), queryStrings("SELECT pidhash FROM GlobalMatch ORDER BY id")));
	}

	@Test
	void pipeDelimitedExcludedRowWithCommaInProjectNameLoadsCleanly() throws Exception {
		writeConfig(".txt");
		Files.write(input.resolve("hashes_001.txt"), List.of(
				PIPE_HEADER,
				includedRow("|", "Pro, ject", P1),
				excludedRow("|", "Pro, ject", P2)));

		Run run = run("--load");

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertEquals(List.of("Pro, ject"),
						queryStrings("SELECT projectId FROM ExclusionPatients WHERE pidhash = '" + P2 + "'")),
				() -> assertEquals(List.of("Pro, ject"),
						queryStrings("SELECT projectId FROM GlobalMatch WHERE pidhash = '" + P1 + "'")));
	}

	private void writeConfig(String suffix) throws Exception {
		Files.write(configFile, List.of(
				"InputFilesDirectory=%ProjectRoot%/data/input",
				"OutputFilesDirectory=%ProjectRoot%/data/output",
				"ProcessedFilesDirectory=%ProjectRoot%/data/processed",
				"DbDirectory=%ProjectRoot%/data/",
				"DbName=matching.db",
				"InputFileNamePrefix=hashes",
				"InputFileNameSuffix=" + suffix,
				"MatchingRules=0"));
	}

	private static String includedRow(String delim, String project, String pidhash) {
		return "001" + delim + project + delim + pidhash + delim + hashes(delim, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
	}

	private static String excludedRow(String delim, String project, String pidhash) {
		return "001" + delim + project + delim + pidhash + delim + hashes(delim, 1, 2) + delim + delim + delim
				+ hashes(delim, 5, 6, 7, 8, 9, 10);
	}

	private static String hashes(String delim, int... numbers) {
		return IntStream.of(numbers).mapToObj(n -> String.format("%064X", n)).collect(Collectors.joining(delim));
	}

	private void insertGlobalMatch(int globalId, String siteId, String projectId, String pidhash) throws SQLException {
		sql("INSERT INTO GlobalMatch (globalId, siteId, projectId, pidhash, hash1) VALUES ("
				+ globalId + ", '" + siteId + "', '" + projectId + "', '" + pidhash + "', 'a')");
	}

	private Path singleReport() throws Exception {
		try (Stream<Path> files = Files.list(output)) {
			List<Path> found = files.toList();
			assertEquals(1, found.size(), "expected one report file: " + found);
			return found.get(0);
		}
	}

	private void assertFailureLineContains(Run run, String... parts) throws Exception {
		String log;
		try (Stream<Path> files = Files.list(processed)) {
			Path logFile = files.filter(f -> f.getFileName().toString().startsWith("match-log-"))
					.findFirst().orElseThrow();
			log = Files.readString(logFile);
		}
		String consoleLine = run.console().lines().filter(line -> line.contains("load step failed")).findFirst().orElse("");
		String logLine = log.lines().filter(line -> line.contains("load step failed")).findFirst().orElse("");
		for (String part : parts) {
			assertTrue(consoleLine.contains(part), "console has no \"" + part + "\": " + run.console());
			assertTrue(logLine.contains(part), "log has no \"" + part + "\": " + log);
		}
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

	private List<String> queryStrings(String query) throws SQLException {
		List<String> found = new ArrayList<>();
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database);
				Statement statement = db.createStatement();
				ResultSet rows = statement.executeQuery(query)) {
			while (rows.next()) {
				found.add(rows.getString(1));
			}
		}
		return found;
	}

	private void createSchema() throws Exception {
		String ddl;
		try (InputStream in = ExcludedHeaderAndLoadNitsTest.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
			ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		for (String statement : ddl.split(";")) {
			if (statement.trim().startsWith("CREATE")) {
				sql(statement);
			}
		}
	}
}
