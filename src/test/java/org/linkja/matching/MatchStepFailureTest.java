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
import java.sql.PreparedStatement;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Runs the steps on invented hash values, and checks that a failed step stops
 * the run with an error. Each run is a child process, to read its exit code.
 *
 * Most rows go straight into GlobalMatch, so that few tests wait for a load.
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
		database = createProjectAt(root);
		processed = root.resolve("data/processed");
		output = root.resolve("data/output");
		seedFile = root.resolve("config/global-match-globalId.txt");
	}

	private Path createProjectAt(Path projectRoot) throws Exception {
		Path data = Files.createDirectories(projectRoot.resolve("data"));
		Files.createDirectories(data.resolve("input"));
		Files.createDirectories(data.resolve("processed"));
		Files.createDirectories(data.resolve("output"));
		Path db = data.resolve("matching.db");
		Path config = Files.createDirectories(projectRoot.resolve("config"));
		Files.write(config.resolve("global-match.properties"), List.of(
				"InputFilesDirectory=%ProjectRoot%/data/input",
				"OutputFilesDirectory=%ProjectRoot%/data/output",
				"ProcessedFilesDirectory=%ProjectRoot%/data/processed",
				"DbDirectory=%ProjectRoot%/data/",
				"DbName=matching.db",
				"InputFileNamePrefix=hashes",
				"InputFileNameSuffix=.csv",
				"MatchingRules=0"));
		Files.write(config.resolve("global-match-globalId.txt"), List.of(SEED));
		createSchema(db);
		return db;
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
		Files.write(seedFile, List.of("8 | start"));
		insert(7, "P1", "a");
		insert(0, "P2", "b");
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '001', 'Test', 'P3')");

		Run run = run("--report", "All");

		assertAll(
				() -> assertStopped(run, "report step failed", "no Global ID"),
				() -> assertNoReport(),
				() -> assertEquals(List.of("8 | start"), Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void aReportQueryThatFailsLeavesNoReport() throws Exception {
		Files.write(seedFile, List.of("8 | start"));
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
		Files.write(seedFile, List.of("8 | start"));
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

	@Test
	void aReportAfterAnUnwrittenSeedFileStopsTheRun() throws Exception {
		insert(0, "P1", "a");
		insert(0, "P2", "a");
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '001', 'Test', 'X1')");
		seedFile.toFile().setWritable(false);
		assumeFalse(Files.isWritable(seedFile), "this user can write every file");

		Run match = run("--match", "3");
		seedFile.toFile().setWritable(true);
		Run report = run("--report", "All");

		assertAll(
				() -> assertNotEquals(0, match.exitCode(), match.console()),
				() -> assertStopped(report, "report step failed", "Run the match step again"),
				() -> assertNoReport(),
				() -> assertEquals(List.of(SEED), Files.readAllLines(seedFile), "the seed file changed"),
				() -> assertEquals(0, queryInt("SELECT globalId FROM ExclusionPatients WHERE pidhash = 'X1'")));
	}

	@Test
	void aReportWithASeedLowerThanTheDatabaseStopsTheRun() throws Exception {
		insert(0, "P1", "a");
		insert(0, "P2", "a");
		insert(0, "P3", "b");
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '001', 'Test', 'X1')");
		Run match = run("--match", "3");
		assertEquals(0, match.exitCode(), match.console());
		List<String> savedSeed = Files.readAllLines(seedFile);

		Run report = run("--report", "All", "--seed", "1");

		assertAll(
				() -> assertStopped(report, "report step failed", "Run the match step again"),
				() -> assertStopped(report, "report step failed", "too low"),
				() -> assertNoReport(),
				() -> assertEquals(savedSeed, Files.readAllLines(seedFile), "the seed file changed"),
				() -> assertEquals(0, queryInt("SELECT globalId FROM ExclusionPatients WHERE pidhash = 'X1'")));
	}

	@Test
	void repairingTheSeedFileProducesTheSameResultAsACleanRun(@TempDir Path cleanRoot) throws Exception {
		insert(0, "P1", "a");
		insert(0, "P2", "a");
		insert(0, "P3", "b");
		seedFile.toFile().setWritable(false);
		assumeFalse(Files.isWritable(seedFile), "this user can write every file");

		Run failedMatch = run("--match", "3");
		assertNotEquals(0, failedMatch.exitCode(), failedMatch.console());
		seedFile.toFile().setWritable(true);

		Run repairedMatch = run("--match", "3");
		Run repairedReport = run("--report", "All");

		Path cleanDb = createProjectAt(cleanRoot);
		insertAt(cleanDb, 0, "P1", "a");
		insertAt(cleanDb, 0, "P2", "a");
		insertAt(cleanDb, 0, "P3", "b");
		Run cleanMatch = runAt(cleanRoot, "--match", "3");
		Run cleanReport = runAt(cleanRoot, "--report", "All");

		List<String> repairedLines = Files.readAllLines(reports().get(0));
		List<String> cleanLines;
		try (Stream<Path> files = Files.list(cleanRoot.resolve("data/output"))) {
			cleanLines = Files.readAllLines(files.findFirst().orElseThrow());
		}
		assertAll(
				() -> assertEquals(0, repairedMatch.exitCode(), repairedMatch.console()),
				() -> assertEquals(0, repairedReport.exitCode(), repairedReport.console()),
				() -> assertEquals(0, cleanMatch.exitCode(), cleanMatch.console()),
				() -> assertEquals(0, cleanReport.exitCode(), cleanReport.console()),
				() -> assertEquals(cleanLines, repairedLines));
	}

	@Test
	void aFailedResetSaysTheEarlierIdsStay() throws Exception {
		insert(5, "P1", "a");
		sql("CREATE TRIGGER refuse_reset BEFORE UPDATE ON GlobalMatch WHEN NEW.globalId = 0 "
				+ "BEGIN SELECT RAISE(ABORT, 'reset refused by the test'); END");

		Run run = run("--match", "3");

		assertAll(
				() -> assertStopped(run, "match step failed in the Global ID reset", "IDs of the earlier match"),
				() -> assertEquals(5, queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")));
	}

	/** The IDs of an earlier match can be negative, from a negative value in the seed file. */
	@ParameterizedTest
	@CsvSource({
			"-4, -3",
			"4, 3" })
	void theMatchStepReplacesTheIdsOfAnEarlierMatch(int first, int second) throws Exception {
		Files.write(seedFile, List.of("100 | start"));
		insert(first, "P1", "a");
		insert(second, "P2", "b");

		Run run = run("--match", "3");

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertEquals(101, queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertEquals(102, queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P2'")));
	}

	@ParameterizedTest
	@CsvSource({
			"4, hash1, hash2",
			"5, hash1, hash5",
			"6, hash1, hash9",
			"7, hash1, hash10",
			"9, hash3, hash4",
			"10, hash3, hash6" })
	void eachMatchRuleReadsTheStoredValue(String rule, String from, String to) throws Exception {
		for (String pidhash : List.of("P1", "P2", "P3", "P4")) {
			insert(0, pidhash, pidhash + "-1");
		}
		store("P1", from, "o'1");
		// the one pair that the rule must link
		store("P3", from, "o'2");
		store("P4", to, "o'2");

		Run run = run("--match", rule);

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertEquals(3, queryInt("SELECT COUNT(DISTINCT globalId) FROM GlobalMatch WHERE globalId > 0")),
				() -> assertEquals(1, queryInt("SELECT COUNT(DISTINCT globalId) FROM GlobalMatch "
						+ "WHERE pidhash IN ('P3', 'P4')")));
	}

	@Test
	void reportGivesOnlyTheRowsOfTheNamedSite() throws Exception {
		String site = "o'1";
		Files.write(seedFile, List.of("8 | start"));
		insert(7, "P1", "a");
		insert(8, "P2", "b");
		store("P1", "siteId", site);
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '001', 'Test', 'X1')");
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '002', 'Test', 'X2')");
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database);
				PreparedStatement update = db.prepareStatement("UPDATE ExclusionPatients SET siteId = ? WHERE pidhash = 'X1'")) {
			update.setString(1, site);
			update.executeUpdate();
		}

		Run run = run("--report", site);

		assertEquals(0, run.exitCode(), run.console());
		assertEquals(List.of("siteId,projectId,pathash,globalId", site + ",Test,P1,7", site + ",Test,X1,9"),
				Files.readAllLines(reports().get(0)));
	}

	@ParameterizedTest
	@ValueSource(strings = { "1", "o'1", "\u00A0" })
	void anUnknownSiteStopsTheReportBeforeChangingData(String unknownSite) throws Exception {
		Files.write(seedFile, List.of("8 | start"));
		insert(7, "P1", "a");
		insert(8, "P2", "b");
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '001', 'Test', 'X1')");

		Run run = run("--report", unknownSite);

		assertAll(
				() -> assertStopped(run, "report step failed", unknownSite),
				() -> assertNoReport(),
				() -> assertEquals(List.of("8 | start"), Files.readAllLines(seedFile), "the seed file changed"),
				() -> assertEquals(2, queryInt("SELECT COUNT(*) FROM GlobalMatch")),
				() -> assertEquals(7, queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertEquals(8, queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P2'")),
				() -> assertEquals(1, queryInt("SELECT COUNT(*) FROM ExclusionPatients")),
				() -> assertEquals(0, queryInt("SELECT globalId FROM ExclusionPatients WHERE pidhash = 'X1'")));
	}

	@Test
	void aSiteWithOnlyExcludedPatientsProducesAReport() throws Exception {
		Files.write(seedFile, List.of("8 | start"));
		insert(7, "P1", "a");
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '002', 'Test', 'X2')");

		Run run = run("--report", "002");

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertEquals(
						List.of("siteId,projectId,pathash,globalId", "002,Test,X2,9"),
						Files.readAllLines(reports().get(0))),
				() -> assertTrue(Files.readString(seedFile).startsWith("9 | ")));
	}

	@ParameterizedTest
	@ValueSource(strings = { "All", "all", "ALL" })
	void reportAcceptsAllInAnyLetterCase(String siteArg) throws Exception {
		Files.write(seedFile, List.of("8 | start"));
		insert(7, "P1", "a");
		insert(8, "P2", "b");
		store("P2", "siteId", "002");
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '001', 'Test', 'X1')");

		Run run = run("--report", siteArg);

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertEquals(
						List.of("siteId,projectId,pathash,globalId", "001,Test,P1,7", "002,Test,P2,8", "001,Test,X1,9"),
						Files.readAllLines(reports().get(0))));
	}

	@Test
	void reportForKnownSiteWritesOnlyItsRows() throws Exception {
		Files.write(seedFile, List.of("8 | start"));
		insert(7, "P1", "a");
		insert(8, "P2", "b");
		store("P2", "siteId", "002");
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '001', 'Test', 'X1')");
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '002', 'Test', 'X2')");

		Run run = run("--report", "001");

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertEquals(
						List.of("siteId,projectId,pathash,globalId", "001,Test,P1,7", "001,Test,X1,9"),
						Files.readAllLines(reports().get(0))));
	}

	@ParameterizedTest
	@ValueSource(strings = { "missing", "empty", "incorrect", "negative" })
	void aBadSeedFileStopsEachStepBeforeChangingData(String state) throws Exception {
		switch (state) {
		case "missing" -> Files.delete(seedFile);
		case "empty" -> Files.write(seedFile, List.of());
		case "incorrect" -> Files.writeString(seedFile, "not-a-seed\n");
		case "negative" -> Files.writeString(seedFile, "-5 | x\n");
		default -> throw new IllegalArgumentException(state);
		}
		Path inputFile = root.resolve("data/input/hashes_001.csv");
		Files.write(inputFile, List.of(
				"siteid,projectid,PIDHASH,hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10",
				loadRow()));
		insert(0, "P2", "a");

		Run load = run("--load");
		Run match = run("--match", "3");
		Run report = run("--report", "All");

		assertAll(
				() -> assertStopped(load, "global-match-globalId.txt", "seed file"),
				() -> assertTrue(Files.exists(inputFile), "input file was moved"),
				() -> assertEquals(0, queryInt("SELECT COUNT(*) FROM InclusionPatients")),
				() -> assertStopped(match, "global-match-globalId.txt", "seed file"),
				() -> assertEquals(0, queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P2'")),
				() -> assertStopped(report, "global-match-globalId.txt", "seed file"),
				() -> assertNoReport());
	}

	@Test
	void aValidSeedWorksEvenWhenTheSeedFileIsMissing() throws Exception {
		insert(5, "P1", "a");
		insert(5, "P2", "a");
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '001', 'Test', 'X1')");
		Files.delete(seedFile);

		Run report = run("--report", "All", "--seed", "5");

		assertAll(
				() -> assertEquals(0, report.exitCode(), report.console()),
				() -> assertEquals(4, Files.readAllLines(reports().get(0)).size()),
				() -> assertTrue(Files.readString(seedFile).startsWith("6 | ")));
	}

	@ParameterizedTest
	@ValueSource(strings = { "--load", "--match 3", "--report All" })
	void aNegativeSeedOptionStopsEachStepBeforeChangingData(String step) throws Exception {
		// with no refusal, each of the three steps runs and changes this project
		Files.write(seedFile, List.of("8 | start"));
		insert(7, "P1", "a");
		insert(7, "P2", "a");
		sql("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '001', 'Test', 'X1')");
		Path inputFile = root.resolve("data/input/hashes_001.csv");
		Files.write(inputFile, List.of(
				"siteid,projectid,PIDHASH,hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10",
				loadRow()));
		List<String> args = new ArrayList<>(List.of(step.split(" ")));
		args.addAll(List.of("--seed", "-7"));

		Run run = run(args.toArray(String[]::new));

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertTrue(run.console().lines().anyMatch(line -> line.contains("--seed") && line.contains("-7")),
						"no line with \"--seed\" and \"-7\": " + run.console()),
				() -> assertTrue(Files.exists(inputFile), "input file was moved"),
				() -> assertEquals(2, queryInt("SELECT COUNT(*) FROM GlobalMatch")),
				() -> assertEquals(2, queryInt("SELECT COUNT(*) FROM GlobalMatch WHERE globalId = 7")),
				() -> assertEquals(0, queryInt("SELECT globalId FROM ExclusionPatients WHERE pidhash = 'X1'")),
				() -> assertEquals(List.of("8 | start"), Files.readAllLines(seedFile), "the seed file changed"),
				() -> assertNoReport());
	}

	@ParameterizedTest
	@CsvSource({
			"0, 101",
			"5, 6" })
	void aSeedOptionOf0UsesTheSeedFileAndALargerOneReplacesIt(String seed, int id) throws Exception {
		Files.write(seedFile, List.of("100 | start"));
		insert(0, "P1", "a");

		Run run = run("--match", "3", "--seed", seed);

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertEquals(id, queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")));
	}

	@Test
	void loadButtonInWindowWorksWithNoSeedFile() throws Exception {
		Files.delete(seedFile);
		Files.write(root.resolve("data/input/hashes_001.csv"), List.of(
				"siteid,projectid,PIDHASH,hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10",
				loadRow()));
		Run load = runClass(LoadWindowProbe.class.getName(), root, root.toString());
		assertEquals(0, load.exitCode(), load.console());
		assertAll(
				() -> assertEquals(1, queryInt("SELECT COUNT(*) FROM GlobalMatch")),
				() -> assertTrue(Files.notExists(seedFile)));
	}

	static final class LoadWindowProbe {
		public static void main(String[] args) {
			new GlobalMatchSqlite(args[0], 0).processInputFiles(1, "hashes", ".csv");
		}
	}

	/** One input row of invented values, 64 hex digits each. */
	private static String loadRow() {
		StringBuilder row = new StringBuilder("001,Test");
		for (int i = 1; i <= 11; i++) {
			row.append(',').append(String.format("%064X", i));
		}
		return row.toString();
	}

	private void insert(int globalId, String pidhash, String hash1) throws SQLException {
		insertAt(database, globalId, pidhash, hash1);
	}

	private void insertAt(Path db, int globalId, String pidhash, String hash1) throws SQLException {
		// hash2 to hash10 differ for each row, so that only hash1 can match
		StringBuilder values = new StringBuilder();
		for (int i = 2; i <= 10; i++) {
			values.append(",'").append(pidhash).append('-').append(i).append('\'');
		}
		sqlAt(db, "INSERT INTO GlobalMatch (globalId,siteId,projectId,pidhash,hash1,hash2,hash3,hash4,hash5,hash6,hash7,"
				+ "hash8,hash9,hash10) VALUES (" + globalId + ",'001','Test','" + pidhash + "','" + hash1 + "'" + values
				+ ")");
	}

	/** Puts a value in one column of one GlobalMatch row, as a bound value. */
	private void store(String pidhash, String column, String value) throws Exception {
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database);
				PreparedStatement update = db.prepareStatement("UPDATE GlobalMatch SET " + column + " = ? WHERE pidhash = ?")) {
			update.setString(1, value);
			update.setString(2, pidhash);
			assertEquals(1, update.executeUpdate());
		}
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
		return runAt(root, step);
	}

	private Run runAt(Path projectRoot, String... step) throws Exception {
		List<String> args = new ArrayList<>(List.of("--directory", projectRoot.toString()));
		args.addAll(List.of(step));
		return runClass(GlobalMatchSqlite.class.getName(), projectRoot, args.toArray(String[]::new));
	}

	private Run runClass(String mainClass, Path projectRoot, String... args) throws Exception {
		Path console = Files.createTempFile(projectRoot, "console", ".txt");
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

	private void sql(String statementText) throws SQLException {
		sqlAt(database, statementText);
	}

	private void sqlAt(Path dbPath, String statementText) throws SQLException {
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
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
		try (InputStream in = MatchStepFailureTest.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
			ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		for (String statement : ddl.split(";")) {
			if (statement.trim().startsWith("CREATE")) {
				sqlAt(dbPath, statement);
			}
		}
	}
}
