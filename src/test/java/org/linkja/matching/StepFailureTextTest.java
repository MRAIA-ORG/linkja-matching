package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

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

	/** A real load that fails, so the message and the log path come from the program. */
	@Test
	void aShortRowIsNotShownAndTheLogPathIsTheWrittenFile() throws Exception {
		Path processed = createProject();
		Files.write(root.resolve("data/input/hashes_001.csv"), List.of("header", MARKER + ",Test Project"));

		StepFailedException failure = assertThrows(StepFailedException.class,
				() -> new GlobalMatchSqlite(root.toString(), 0).processInputFiles(1, "hashes", ".csv"));
		Path log = GlobalMatchSqlite.logFilePath();
		String text = StepTaskRunner.failureText("load", failure, log);

		assertAll(
				() -> assertEquals(processed, log.getParent()),
				() -> assertTrue(Files.readString(log).contains(failure.getMessage()), Files.readString(log)),
				() -> assertEquals(failure.getMessage() + "\nLog file: " + log, text),
				() -> assertFalse(text.contains(MARKER), text));
	}

	/** Makes an empty project in the temporary folder, and returns its processed folder. */
	private Path createProject() throws Exception {
		Path data = Files.createDirectories(root.resolve("data"));
		Files.createDirectories(data.resolve("input"));
		Files.createDirectories(data.resolve("output"));
		Path processed = Files.createDirectories(data.resolve("processed"));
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
