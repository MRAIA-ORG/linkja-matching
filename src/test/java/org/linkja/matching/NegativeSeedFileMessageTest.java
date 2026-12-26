package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.linkja.matching.SeedFileTestSupport.assertSafeSeedGuidance;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.linkja.matching.SeedFileTestSupport.Run;

/**
 * Checks safe-seed guidance when a project seed file holds a negative value.
 * Covers runs with no new seed on the command line or in the window tasks.
 */
@Execution(ExecutionMode.CONCURRENT)
class NegativeSeedFileMessageTest {

	@TempDir
	Path root;
	private SeedFileTestSupport project;
	private Path seedFile;

	@BeforeEach
	void createProject() throws Exception {
		project = SeedFileTestSupport.create(root);
		seedFile = project.seedFile();
	}

	@ParameterizedTest
	@ValueSource(strings = { "--load", "--match 3", "--match 3 --seed 0", "--report All" })
	void cliStepsWithNegativeSeedFileShowSafeSeedGuidance(String step) throws Exception {
		List<String> seed = List.of("-5 | x");
		Files.write(seedFile, seed);
		Path inputFile = project.writeLoadInput();
		project.insert(0, "P1", "a");

		Run run = project.run(step.split(" "));
		String log = project.readLog();

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertSafeSeedGuidance(run.console(), "-5"),
				() -> assertSafeSeedGuidance(log, "-5"),
				() -> assertTrue(Files.exists(inputFile), "input file was moved"),
				() -> assertEquals(0, project.queryInt("SELECT COUNT(*) FROM InclusionPatients")),
				() -> assertEquals(0, project.queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> project.assertNoReport(),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void windowMatchWithZeroSeedShowsSafeSeedGuidance() throws Exception {
		List<String> seed = List.of("-5 | x");
		Files.write(seedFile, seed);
		project.insert(0, "P1", "a");

		Run run = project.runWindow("match-fail", "0");
		String log = project.readLog();

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertSafeSeedGuidance(run.console(), "-5"),
				() -> assertTrue(run.console().contains("Log file: "), run.console()),
				() -> assertSafeSeedGuidance(log, "-5"),
				() -> assertEquals(0, project.queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void windowReportWithNegativeSeedFileShowsSafeSeedGuidance() throws Exception {
		List<String> seed = List.of("-5 | x");
		Files.write(seedFile, seed);
		project.insert(7, "P1", "a");

		Run run = project.runWindow("report-fail");
		String log = project.readLog();

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertSafeSeedGuidance(run.console(), "-5"),
				() -> assertTrue(run.console().contains("Log file: "), run.console()),
				() -> assertSafeSeedGuidance(log, "-5"),
				() -> project.assertNoReport(),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void minimumIntNegativeSeedFileNamesExactValue() throws Exception {
		List<String> seed = List.of(Integer.MIN_VALUE + " | x");
		Files.write(seedFile, seed);
		project.insert(0, "P1", "a");

		Run run = project.run("--match", "3");
		String log = project.readLog();

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertSafeSeedGuidance(run.console(), Integer.toString(Integer.MIN_VALUE)),
				() -> assertSafeSeedGuidance(log, Integer.toString(Integer.MIN_VALUE)),
				() -> assertEquals(seed, Files.readAllLines(seedFile), "the seed file changed"));
	}

	@Test
	void positiveSeedRecoversFromNegativeSeedFileOnCliAndWindow() throws Exception {
		Files.write(seedFile, List.of("-5 | x"));
		project.insert(0, "P1", "a");

		Run cliMatch = project.run("--match", "3", "--seed", "1000");

		assertAll(
				() -> assertEquals(0, cliMatch.exitCode(), cliMatch.console()),
				() -> assertEquals(1001, project.queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertTrue(Files.readString(seedFile).startsWith("1001 | ")));

		Files.write(seedFile, List.of("-5 | x"));
		Run windowMatch = project.runWindow("match-ok", "2000");

		assertAll(
				() -> assertEquals(0, windowMatch.exitCode(), windowMatch.console()),
				() -> assertEquals(2001, project.queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertTrue(Files.readString(seedFile).startsWith("2001 | ")));
	}
}
