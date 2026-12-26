package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.linkja.matching.SeedFileTestSupport.SEED_FILE_NAME;
import static org.linkja.matching.SeedFileTestSupport.assertSafeSeedGuidance;
import static org.linkja.matching.SeedFileTestSupport.findLineContainingAll;

import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.linkja.matching.SeedFileTestSupport.Run;

/**
 * Checks the report error message when the seed file is missing, empty, or
 * damaged, and checks that unreadable or broken-symlink seed files and the
 * load and match steps with a missing seed file keep their existing seed error
 * text.
 */
@Execution(ExecutionMode.CONCURRENT)
class ReportMissingSeedMessageTest {

	private static final String MISSING_REPORT_GUIDANCE = "Run the match step with a seed above 0";

	@TempDir
	Path root;
	private SeedFileTestSupport project;
	private Path seedFile;

	@BeforeEach
	void createProject() throws Exception {
		project = SeedFileTestSupport.create(root);
		seedFile = project.seedFile();
	}

	@Test
	void reportWithoutSeedFileTellsUserToRunMatchWithSeedAboveZero() throws Exception {
		project.insert(0, "P1", "a");

		Run run = project.run("--report", "All");
		String log = project.readLog();

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertMissingSeedGuidance(run.console()),
				() -> assertMissingSeedGuidance(log),
				() -> project.assertNoReport(),
				() -> assertTrue(Files.notExists(seedFile), "seed file was created"));
	}

	@Test
	void reportWithoutSeedFileInWindowShowsGuidanceAndLogPath() throws Exception {
		project.insert(0, "P1", "a");

		Run run = project.runWindow("report-fail");
		String log = project.readLog();

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertMissingSeedGuidance(run.console()),
				() -> assertTrue(run.console().contains("Log file: "), run.console()),
				() -> assertMissingSeedGuidance(log),
				() -> project.assertNoReport(),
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
		project.insert(0, "P1", "a");

		Run run = project.run("--report", "All");
		String log = project.readLog();

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertSafeSeedGuidance(run.console(), expectedDetail),
				() -> assertSafeSeedGuidance(log, expectedDetail),
				() -> project.assertNoReport());
	}

	@Test
	void reportWithUnreadableExistingSeedFileKeepsExistingMessage() throws Exception {
		Files.write(seedFile, List.of("8 | start"));
		project.insert(7, "P1", "a");
		seedFile.toFile().setReadable(false);
		try {
			assumeFalse(Files.isReadable(seedFile), "this user can read every file");

			Run run = project.run("--report", "All");
			String log = project.readLog();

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
		project.insert(0, "P1", "a");

		Run run = project.run("--report", "All");
		String log = project.readLog();

		assertExistingSeedFailure(run, log);
	}

	@ParameterizedTest
	@ValueSource(strings = { "--load", "--match 3" })
	void loadAndMatchWithMissingSeedFileKeepExistingMessage(String step) throws Exception {
		Path inputFile = project.writeLoadInput();
		project.insert(0, "P1", "a");

		Run run = project.run(step.split(" "));
		String log = project.readLog();

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertLineContainsAll(run.console(), "seed file step failed", SEED_FILE_NAME),
				() -> assertLineContainsAll(log, "seed file step failed", SEED_FILE_NAME),
				() -> assertFalse(run.console().contains(MISSING_REPORT_GUIDANCE), run.console()),
				() -> assertFalse(log.contains(MISSING_REPORT_GUIDANCE), log),
				() -> assertTrue(Files.exists(inputFile), "input file was moved"),
				() -> assertEquals(0, project.queryInt("SELECT COUNT(*) FROM InclusionPatients")),
				() -> assertEquals(0, project.queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")));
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
				() -> project.assertNoReport());
	}

	private static void assertMissingSeedGuidance(String text) {
		String line = findLineContainingAll(text, SEED_FILE_NAME, "seed file", MISSING_REPORT_GUIDANCE,
				"no lower than the highest Global ID", "earlier reports", "Global Id ending seed", "match logs");
		assertFalse(line.toLowerCase(Locale.ROOT).contains("database"), line);
		assertFalse(line.toLowerCase(Locale.ROOT).contains("globalmatch"), line);
	}

	private static void assertLineContainsAll(String text, String... parts) {
		findLineContainingAll(text, parts);
	}
}
