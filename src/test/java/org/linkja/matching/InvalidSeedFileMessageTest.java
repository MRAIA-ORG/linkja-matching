package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.linkja.matching.SeedFileTestSupport.assertSafeSeedGuidance;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.linkja.matching.SeedFileTestSupport.Run;

/**
 * Checks safe-seed guidance and the correct error reason when a project seed
 * file is empty, malformed, or outside the 32-bit signed integer range.
 */
@Execution(ExecutionMode.CONCURRENT)
class InvalidSeedFileMessageTest {

	@TempDir
	Path root;
	private SeedFileTestSupport project;
	private Path seedFile;

	static Stream<Arguments> invalidSeedFiles() {
		return Stream.of(
				Arguments.of("empty", "", "seed file is empty"),
				Arguments.of("missing pipe", "1000\n", "missing '|' in seed line \"1000\""),
				Arguments.of("empty before pipe", "| x\n", "seed value is empty in seed line \"| x\""),
				Arguments.of("non-integer", "not-a-number | x\n", "seed is not a whole number (\"not-a-number\")"),
				Arguments.of("below int min", "-2147483649 | x\n", "seed is out of range (-2147483649)"),
				Arguments.of("above int max", "9999999999 | x\n", "seed is out of range (9999999999)"));
	}

	@BeforeEach
	void createProject() throws Exception {
		project = SeedFileTestSupport.create(root);
		seedFile = project.seedFile();
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidSeedFiles")
	void cliStepsWithInvalidSeedFileShowSafeSeedGuidance(String label, String content, String detail)
			throws Exception {
		Files.writeString(seedFile, content, StandardCharsets.UTF_8);
		Path inputFile = project.writeLoadInput();
		project.insert(0, "P1", "a");

		Run load = project.run("--load");
		String loadLog = project.takeOnlyLog();
		Run match = project.run("--match", "3");
		String matchLog = project.takeOnlyLog();
		Run report = project.run("--report", "All");
		String reportLog = project.takeOnlyLog();

		assertAll(
				() -> assertNotEquals(0, load.exitCode(), load.console()),
				() -> assertSafeSeedGuidance(load.console(), detail),
				() -> assertSafeSeedGuidance(loadLog, detail),
				() -> assertTrue(Files.exists(inputFile), "input file was moved"),
				() -> assertEquals(0, project.queryInt("SELECT COUNT(*) FROM InclusionPatients")),
				() -> assertNotEquals(0, match.exitCode(), match.console()),
				() -> assertSafeSeedGuidance(match.console(), detail),
				() -> assertSafeSeedGuidance(matchLog, detail),
				() -> assertEquals(0, project.queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertNotEquals(0, report.exitCode(), report.console()),
				() -> assertSafeSeedGuidance(report.console(), detail),
				() -> assertSafeSeedGuidance(reportLog, detail),
				() -> project.assertNoReport(),
				() -> assertEquals(content, Files.readString(seedFile, StandardCharsets.UTF_8),
						"the seed file changed"));
	}

	@Test
	void cliMatchWithZeroSeedAndInvalidSeedFileShowsSafeSeedGuidance() throws Exception {
		String content = "not-a-number | x\n";
		String detail = "seed is not a whole number (\"not-a-number\")";
		Files.writeString(seedFile, content, StandardCharsets.UTF_8);
		project.insert(0, "P1", "a");

		Run run = project.run("--match", "3", "--seed", "0");
		String log = project.takeOnlyLog();

		assertAll(
				() -> assertNotEquals(0, run.exitCode(), run.console()),
				() -> assertSafeSeedGuidance(run.console(), detail),
				() -> assertSafeSeedGuidance(log, detail),
				() -> assertEquals(0, project.queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertEquals(content, Files.readString(seedFile, StandardCharsets.UTF_8),
						"the seed file changed"));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidSeedFiles")
	void windowMatchAndReportWithInvalidSeedFileShowSafeSeedGuidance(String label, String content, String detail)
			throws Exception {
		Files.writeString(seedFile, content, StandardCharsets.UTF_8);
		project.insert(0, "P1", "a");

		Run match = project.runWindow("match-fail", "0");
		String matchLog = project.takeOnlyLog();
		Run report = project.runWindow("report-fail");
		String reportLog = project.takeOnlyLog();

		assertAll(
				() -> assertEquals(0, match.exitCode(), match.console()),
				() -> assertSafeSeedGuidance(match.console(), detail),
				() -> assertTrue(match.console().contains("Log file: "), match.console()),
				() -> assertSafeSeedGuidance(matchLog, detail),
				() -> assertEquals(0, project.queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertEquals(0, report.exitCode(), report.console()),
				() -> assertSafeSeedGuidance(report.console(), detail),
				() -> assertTrue(report.console().contains("Log file: "), report.console()),
				() -> assertSafeSeedGuidance(reportLog, detail),
				() -> project.assertNoReport(),
				() -> assertEquals(content, Files.readString(seedFile, StandardCharsets.UTF_8),
						"the seed file changed"));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidSeedFiles")
	void positiveSeedRecoversFromInvalidSeedFileOnCliAndWindow(String label, String content, String detail)
			throws Exception {
		Files.writeString(seedFile, content, StandardCharsets.UTF_8);
		project.insert(0, "P1", "a");

		Run cliMatch = project.run("--match", "3", "--seed", "1000");

		assertAll(
				() -> assertEquals(0, cliMatch.exitCode(), cliMatch.console()),
				() -> assertEquals(1001, project.queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertTrue(Files.readString(seedFile).startsWith("1001 | ")));

		Files.writeString(seedFile, content, StandardCharsets.UTF_8);
		Run windowMatch = project.runWindow("match-ok", "2000");

		assertAll(
				() -> assertEquals(0, windowMatch.exitCode(), windowMatch.console()),
				() -> assertEquals(2001, project.queryInt("SELECT globalId FROM GlobalMatch WHERE pidhash = 'P1'")),
				() -> assertTrue(Files.readString(seedFile).startsWith("2001 | ")));
	}

	@Test
	void whitespaceOnlySeedFileReportsEmptyWithSafeSeedGuidance() throws Exception {
		Files.writeString(seedFile, "   \t  \n", StandardCharsets.UTF_8);

		SeedCheck.State state = SeedCheck.read(seedFile.toString(), "|");

		assertAll(
				() -> assertSafeSeedGuidance(SeedCheck.stepError(state), "seed file is empty"),
				() -> assertSafeSeedGuidance(SeedCheck.reportError(state), "seed file is empty"));
	}
}
