package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Checks the text that the window shows when a step fails, without starting
 * JavaFX.
 */
class StepFailureTextTest {

	// invented value, it stands for text that must not reach the window
	private static final String MARKER = "INVENTEDMARKER7Q";

	@TempDir
	Path root;

	@Test
	void aStepFailureShowsItsMessageAndTheLogFile() throws Exception {
		Path log = Files.createFile(root.resolve("match-log.txt"));
		Throwable failure = new StepFailedException("load step failed for file in.csv: the reason",
				new IOException("the reason"));

		assertEquals("load step failed for file in.csv: the reason\nLog file: " + log,
				StepTaskRunner.failureText("load", failure, log));
	}

	@Test
	void aDatabaseErrorShowsOnlyTheStepNameAndTheLogFile() throws Exception {
		Path log = Files.createFile(root.resolve("match-log.txt"));
		Throwable failure = new StepFailedException("match step failed in rule 3: " + MARKER,
				new SQLException(MARKER));

		assertEquals("The match step failed with a database error.\nLog file: " + log,
				StepTaskRunner.failureText("match", failure, log));
	}

	@Test
	void anotherErrorShowsOnlyItsTypeAndTheLogFile() throws Exception {
		Path log = Files.createFile(root.resolve("match-log.txt"));

		assertEquals("The report step stopped with an unexpected error: NullPointerException\nLog file: " + log,
				StepTaskRunner.failureText("report", new NullPointerException(MARKER), log));
	}

	@Test
	void aMissingLogFileIsSaid() {
		assertEquals("The load step stopped with an unexpected error: IllegalStateException\nNo log file was written.",
				StepTaskRunner.failureText("load", new IllegalStateException(), root.resolve("none.txt")));
	}

	@Test
	void aDatabaseErrorUnderAnotherCauseIsNotShown() throws Exception {
		Path log = Files.createFile(root.resolve("match-log.txt"));
		Throwable failure = new StepFailedException("load step failed: " + MARKER,
				new IllegalStateException(MARKER, new SQLException(MARKER)));

		assertEquals("The load step failed with a database error.\nLog file: " + log,
				StepTaskRunner.failureText("load", failure, log));
	}

	/** The load step adds a failed table rebuild to the first failure in this way. */
	@Test
	void aSuppressedDatabaseErrorIsNotShown() throws Exception {
		Path log = Files.createFile(root.resolve("match-log.txt"));
		Throwable failure = new StepFailedException("load step failed for file in.csv",
				new IOException("the reason"));
		failure.addSuppressed(new StepFailedException(MARKER, new SQLException(MARKER)));

		assertEquals("The load step failed with a database error.\nLog file: " + log,
				StepTaskRunner.failureText("load", failure, log));
	}

	@Test
	void causesThatFormALoopEnd() throws Exception {
		Path log = Files.createFile(root.resolve("match-log.txt"));
		Throwable first = new IllegalStateException("first");
		Throwable second = new IllegalStateException("second", first);
		first.initCause(second);
		Throwable failure = new StepFailedException("load step failed: a loop", first);

		assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
			assertEquals("load step failed: a loop\nLog file: " + log,
					StepTaskRunner.failureText("load", failure, log));
			second.addSuppressed(new SQLException(MARKER));
			assertEquals("The load step failed with a database error.\nLog file: " + log,
					StepTaskRunner.failureText("load", failure, log));
		});
	}

	@Test
	void aFailureWithNoTextStillSaysThatTheStepFailed() throws Exception {
		Path log = Files.createFile(root.resolve("match-log.txt"));
		String expected = "The load step failed.\nLog file: " + log;

		assertAll(
				() -> assertEquals(expected, StepTaskRunner.failureText("load", null, log)),
				() -> assertEquals(expected,
						StepTaskRunner.failureText("load", new StepFailedException(null, null), log)),
				() -> assertEquals(expected,
						StepTaskRunner.failureText("load", new StepFailedException(" \t ", null), log)));
	}

	@Test
	void beforeAConfigFileIsReadThereIsNoLogFile() {
		GlobalMatchSqlite.forgetLog();

		assertAll(
				() -> assertNull(GlobalMatchSqlite.logFilePath()),
				() -> assertNull(GlobalMatchSqlite.lastWrittenLog()),
				() -> assertEquals("The load step failed.\nNo log file was written.",
						StepTaskRunner.failureText("load", null, GlobalMatchSqlite.lastWrittenLog())));
	}

	/**
	 * After midnight the computed name is that of a new day, with no file. The test
	 * cannot move the clock, so it changes the other part of the computed name.
	 */
	@Test
	void theWrittenLogFileIsKeptWhenTheComputedNameChanges() throws Exception {
		Path processed = createProject(root);
		new GlobalMatchSqlite(root.toString(), 0);
		Path written = GlobalMatchSqlite.lastWrittenLog();
		Field prefix = GlobalMatchSqlite.class.getDeclaredField("logFile");
		prefix.setAccessible(true);
		prefix.set(null, processed.resolve("next-day-").toString());

		assertAll(
				() -> assertNotEquals(written, GlobalMatchSqlite.logFilePath()),
				() -> assertEquals(written, GlobalMatchSqlite.lastWrittenLog()),
				() -> assertTrue(Files.exists(written), written.toString()));
	}

	@Test
	void aLogFileThatCannotBeWrittenIsNotNamed() throws Exception {
		createProject(root.resolve("first"));
		Path processed = createProject(root.resolve("second"));
		Path readOnly = Files.createFile(processed.resolve("match-log-" + LocalDate.now() + ".txt"));
		readOnly.toFile().setWritable(false);
		assumeFalse(Files.isWritable(readOnly), "this user can write every file");

		new GlobalMatchSqlite(root.resolve("first").toString(), 0);
		new GlobalMatchSqlite(root.resolve("second").toString(), 0);

		assertNull(GlobalMatchSqlite.lastWrittenLog());
	}

	/** A real load that fails, so the message and the log path come from the program. */
	@Test
	void aShortRowIsNotShownAndTheLogPathIsTheWrittenFile() throws Exception {
		Path processed = createProject(root);
		Files.write(root.resolve("data/input/hashes_001.csv"), List.of("header", MARKER + ",Test Project"));

		StepFailedException failure = assertThrows(StepFailedException.class,
				() -> new GlobalMatchSqlite(root.toString(), 0).processInputFiles(1, "hashes", ".csv"));
		Path log = GlobalMatchSqlite.lastWrittenLog();
		String text = StepTaskRunner.failureText("load", failure, log);

		assertAll(
				() -> assertEquals(processed, log.getParent()),
				() -> assertTrue(Files.readString(log).contains(failure.getMessage()), Files.readString(log)),
				() -> assertEquals(failure.getMessage() + "\nLog file: " + log, text),
				() -> assertFalse(text.contains(MARKER), text));
	}

	/** A real report for an unknown site, matching the window Report button path. */
	@Test
	void anUnknownSiteReportInTheWindowShowsTheSiteAndLogPath() throws Exception {
		Path processed = createProject(root);
		Path seedFile = root.resolve("config/global-match-globalId.txt");
		Files.write(seedFile, List.of("8 | start"));
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("data/matching.db"));
				Statement statement = db.createStatement()) {
			statement.execute("CREATE VIEW report1 AS SELECT siteId, projectId, pidhash, globalId FROM GlobalMatch");
			statement.execute("INSERT INTO GlobalMatch (globalId, siteId, projectId, pidhash) VALUES (7, '001', 'Test', 'P1')");
			statement.execute("INSERT INTO ExclusionPatients (globalId, siteId, projectId, pidhash) VALUES (0, '001', 'Test', 'X1')");
		}

		String targetSite = GlobalMatchTasks.parseSiteId(" 1 ");
		StepFailedException failure = assertThrows(StepFailedException.class,
				() -> new GlobalMatchSqlite(root.toString(), 0).createReport1(targetSite));
		Path log = GlobalMatchSqlite.lastWrittenLog();
		String text = StepTaskRunner.failureText("report", failure, log);
		List<Path> reports;
		try (Stream<Path> files = Files.list(root.resolve("data/output"))) {
			reports = files.toList();
		}

		assertAll(
				() -> assertEquals("1", targetSite),
				() -> assertEquals(processed, log.getParent()),
				() -> assertTrue(failure.getMessage().contains("1"), failure.getMessage()),
				() -> assertTrue(Files.readString(log).contains(failure.getMessage()), Files.readString(log)),
				() -> assertEquals(failure.getMessage() + "\nLog file: " + log, text),
				() -> assertTrue(text.contains("1"), text),
				() -> assertEquals(List.of(), reports),
				() -> assertEquals(List.of("8 | start"), Files.readAllLines(seedFile)));
	}

	/** Makes an empty project in the folder, and returns its processed folder. */
	private Path createProject(Path projectRoot) throws Exception {
		Path data = Files.createDirectories(projectRoot.resolve("data"));
		Files.createDirectories(data.resolve("input"));
		Files.createDirectories(data.resolve("output"));
		Path processed = Files.createDirectories(data.resolve("processed"));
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
		Files.write(config.resolve("global-match-globalId.txt"), List.of("0 | start"));
		String ddl;
		try (InputStream in = StepFailureTextTest.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
			ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + data.resolve("matching.db"));
				Statement statement = db.createStatement()) {
			for (String sql : ddl.split(";")) {
				if (sql.trim().toUpperCase().startsWith("CREATE TABLE")) {
					statement.execute(sql);
				}
			}
		}
		return processed;
	}
}
