package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Checks the messages published by the load, match, and report steps in
 * {@link GlobalMatchTasks} without starting JavaFX.
 */
class StepMessageTest {

	@TempDir
	Path root;

	@Test
	void loadMatchAndReportPublishFullMessagesWithoutReadingTheWindow() throws Exception {
		createProject(root);
		Files.write(root.resolve("data/input/hashes_001.csv"), List.of(
				"siteid,projectid,PIDHASH,hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10",
				hashRow("001", 1),
				hashRow("001", 2)));

		List<String> loadMessages = new ArrayList<>();
		GlobalMatchTasks.runLoadStep(root.toString(), "hashes", ".csv", loadMessages::add);

		List<String> matchMessages = new ArrayList<>();
		GlobalMatchTasks.runMatchStep(root.toString(), 0, List.of(3), matchMessages::add);

		List<String> reportAllMessages = new ArrayList<>();
		GlobalMatchTasks.runReportStep(root.toString(), "All", reportAllMessages::add);

		List<String> reportSiteMessages = new ArrayList<>();
		GlobalMatchTasks.runReportStep(root.toString(), "001", reportSiteMessages::add);

		assertAll(
				() -> assertEquals(List.of(
						"Begin processing input hash files",
						"Begin processing input hash files\nFinished processing input hash files\nCheck log for additional details."),
						loadMessages),
				() -> assertEquals(List.of(
						"Running match rules\nReloading GlobalMatch Table\nChecking for derived (alias) patients",
						"Running match rules\nReloading GlobalMatch Table\nChecking for derived (alias) patients\nCompleted global patient match rules\nCheck log for additional details."),
						matchMessages),
				() -> assertEquals(List.of(
						"Generating Report 1 from GlobalMatch table for site All",
						"Generating Report 1 from GlobalMatch table for site All\nCompleted Report 1\nCheck log for additional details."),
						reportAllMessages),
				() -> assertEquals(List.of(
						"Generating Report 1 from GlobalMatch table for site 001",
						"Generating Report 1 from GlobalMatch table for site 001\nCompleted Report 1\nCheck log for additional details."),
						reportSiteMessages));
	}

	@Test
	void rapidRepeatedReportsNeverLeaveTheFirstLineBlank() throws Exception {
		createProject(root);
		Files.write(root.resolve("config/global-match-globalId.txt"), List.of("2 | start"));
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("data/matching.db"));
				Statement statement = db.createStatement()) {
			statement.execute("INSERT INTO GlobalMatch (globalId, siteId, projectId, pidhash) VALUES (1, '001', 'Test', 'P1')");
		}

		String expectedStart = "Generating Report 1 from GlobalMatch table for site All";
		String expectedEnd = expectedStart + "\nCompleted Report 1\nCheck log for additional details.";

		for (int run = 0; run < 10; run++) {
			List<String> published = new ArrayList<>();
			GlobalMatchTasks.runReportStep(root.toString(), "All", published::add);
			String finalMessage = published.get(published.size() - 1);
			String firstLine = finalMessage.split("\n", -1)[0];
			assertAll(
					() -> assertEquals(2, published.size()),
					() -> assertFalse(firstLine.isBlank(), "first line was blank: " + finalMessage),
					() -> assertEquals(expectedStart, firstLine),
					() -> assertEquals(expectedEnd, finalMessage));
		}
	}

	@Test
	void aFailedReportPublishesOnlyTheStartMessage() throws Exception {
		createProject(root);
		Files.write(root.resolve("config/global-match-globalId.txt"), List.of("2 | start"));
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("data/matching.db"));
				Statement statement = db.createStatement()) {
			statement.execute("INSERT INTO GlobalMatch (globalId, siteId, projectId, pidhash) VALUES (1, '001', 'Test', 'P1')");
		}

		List<String> published = new ArrayList<>();
		assertThrows(StepFailedException.class,
				() -> GlobalMatchTasks.runReportStep(root.toString(), "999", published::add));

		assertEquals(List.of("Generating Report 1 from GlobalMatch table for site 999"), published);
	}

	/** One invented input row with 64 hex digits per hash column. */
	private static String hashRow(String siteId, int rowNumber) {
		StringBuilder row = new StringBuilder(siteId).append(",Test");
		for (int i = 1; i <= 11; i++) {
			row.append(',').append(String.format("%064X", rowNumber * 100 + i));
		}
		return row.toString();
	}

	private static void createProject(Path projectRoot) throws Exception {
		Path data = Files.createDirectories(projectRoot.resolve("data"));
		Files.createDirectories(data.resolve("input"));
		Files.createDirectories(data.resolve("output"));
		Files.createDirectories(data.resolve("processed"));
		Path config = Files.createDirectories(projectRoot.resolve("config"));
		Files.write(config.resolve("global-match.properties"), List.of(
				"InputFilesDirectory=%ProjectRoot%/data/input",
				"OutputFilesDirectory=%ProjectRoot%/data/output",
				"ProcessedFilesDirectory=%ProjectRoot%/data/processed",
				"DbDirectory=%ProjectRoot%/data/",
				"DbName=matching.db",
				"InputFileNamePrefix=hashes",
				"InputFileNameSuffix=.csv",
				"MatchingRules=3"));
		Files.write(config.resolve("global-match-globalId.txt"), List.of("0 | start"));
		String ddl;
		try (InputStream in = StepMessageTest.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
			ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + data.resolve("matching.db"));
				Statement statement = db.createStatement()) {
			for (String sql : ddl.split(";")) {
				if (sql.trim().startsWith("CREATE")) {
					statement.execute(sql);
				}
			}
		}
	}
}
