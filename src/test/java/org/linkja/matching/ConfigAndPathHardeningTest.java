package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Checks config loading, project path expansion, .bad file handling and the
 * input folder check.
 *
 * Each run is a child process. Thus a process exit cannot stop the test run,
 * and a load that does not end can be stopped. The working folder of each child
 * is temporary. Each test has its own project folder and database, so the tests
 * run in parallel.
 */
@Execution(ExecutionMode.CONCURRENT)
class ConfigAndPathHardeningTest {

	private static final String BANNER = "Starting Global Patient Match <<";
	private static final String SKIP = "skipping .bad file in input directory: ";
	private static final String HASH = "A1".repeat(32); // the shape of a SHA-256 value
	private static final String GOOD_ROW = TwoProjectTestSupport.row("001", "Test", HASH, HASH, HASH);
	private static final String BAD_ROW = TwoProjectTestSupport.row("001", "Test", "NULL", HASH, HASH);
	private static final long RUN_SECONDS = 60;
	private static final long LOAD_SECONDS = 60; // a load that loops never ends, also on a busy machine

	@TempDir
	Path root;
	private Path project;
	private Path input;
	private Path workDir;

	private record Run(int exitCode, String console) {
	}

	@BeforeEach
	void createProject() throws Exception {
		useProject("project");
		workDir = Files.createDirectories(root.resolve("work"));
	}

	private void useProject(String name) throws Exception {
		project = TwoProjectTestSupport.createProject(root.resolve(name), "3", "100 | start");
		input = project.resolve("data/input");
	}

	@ParameterizedTest
	@ValueSource(strings = { "2", "--match 3" })
	void theMatchStepReadsTheConfigOneTime(String step) throws Exception {
		Run run = cli(RUN_SECONDS, step.split(" "));

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertEquals(1, count(run, BANNER), run.console()),
				() -> assertEquals(1, count(run, "Run patient match rule sequence [3]"), run.console()),
				() -> assertEquals(1, count(run, "Processing Match Rule 3"), run.console()));
	}

	@Test
	void aProjectPathWithADollarSignRunsAllSteps() throws Exception {
		useProject("site$1");
		TwoProjectTestSupport.writeInput(project, "hashes_001.csv", GOOD_ROW);

		for (String step : List.of("--load", "--match 3", "--report All")) {
			Run run = cli(RUN_SECONDS, step.split(" "));
			assertEquals(0, run.exitCode(), run.console());
		}
		try (Stream<Path> reports = Files.list(project.resolve("data/output"))) {
			assertEquals(1, reports.count());
		}
	}

	@Test
	void theBadExtensionStaysBesideTheFile() throws Exception {
		Run run = child(RUN_SECONDS, Probe.class, "rename", project.toString(),
				"proj/data/input/hashes_001",
				"proj.v1/data/input/hashes_002",
				"proj.v1\\data\\input\\hashes_003",
				"proj.v1/data/input/hashes_004.csv");

		assertEquals(List.of(
				"proj/data/input/hashes_001.bad",
				"proj.v1/data/input/hashes_002.bad",
				"proj.v1\\data\\input\\hashes_003.bad",
				"proj.v1/data/input/hashes_004.bad"),
				run.console().lines().filter(line -> line.startsWith("renamed: "))
						.map(line -> line.substring("renamed: ".length())).toList(),
				run.console());
	}

	@Test
	void aSecondLoadWithNoExtensionSkipsTheBadFile() throws Exception {
		Path config = project.resolve("config/global-match.properties");
		Files.writeString(config, Files.readString(config)
				.replace("InputFileNameSuffix=.csv", "InputFileNameSuffix="));
		TwoProjectTestSupport.writeInput(project, "hashes_001", BAD_ROW, BAD_ROW);

		loadTwoTimes("hashes_001.bad", "--load");
	}

	@Test
	void aSecondLoadWithNoSuffixSkipsTheBadFile() throws Exception {
		TwoProjectTestSupport.writeInput(project, "hashes_001.csv", BAD_ROW, BAD_ROW);

		loadTwoTimes("hashes_001.bad", "--load", "--prefix", "hashes");
	}

	@Test
	void anUpperCaseBadFileIsSkipped() throws Exception {
		Path bad = Files.write(input.resolve("hashes_001.BAD"), List.of(BAD_ROW, BAD_ROW));

		Run run = cli(LOAD_SECONDS, "--load", "--prefix", "hashes");

		assertSkipped(run, bad);
	}

	@Test
	void aSubfolderInTheInputFolderIsSkipped() throws Exception {
		Files.createDirectories(input.resolve("hashes_folder.csv"));
		TwoProjectTestSupport.writeInput(project, "hashes_001.csv", GOOD_ROW);

		Run run = cli(RUN_SECONDS, "--load");

		assertEquals(0, run.exitCode(), run.console());
		assertFalse(Files.exists(input.resolve("hashes_001.csv")), run.console());
	}

	@Test
	void anInputFolderThatIsAFileStopsTheLoad() throws Exception {
		Files.delete(input);
		Files.createFile(input);

		assertFolderNotRead(cli(RUN_SECONDS, "--load"));
	}

	@Test
	void anInputFolderThatCannotBeReadStopsTheLoad() throws Exception {
		input.toFile().setReadable(false);
		try {
			assumeFalse(Files.isReadable(input), "this user can read every folder");
			assertFolderNotRead(cli(RUN_SECONDS, "--load"));
		} finally {
			input.toFile().setReadable(true);
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void theConstructorThrowsForABadConfig(boolean brokenLogFolder) throws Exception {
		spoilConfig(brokenLogFolder);

		Run run = child(RUN_SECONDS, Probe.class, "construct", project.toString());

		assertAll(
				() -> assertEquals(0, run.exitCode(), run.console()),
				() -> assertTrue(run.console().contains("caught: config step failed for file "), run.console()),
				() -> assertTrue(run.console().contains("No log file was written."), run.console()),
				() -> assertFalse(run.console().contains("\tat "), run.console()));
	}

	/** A guard: the command line already ends this way. */
	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void theCommandLineExitsWithNoStackTraceForABadConfig(boolean brokenLogFolder) throws Exception {
		spoilConfig(brokenLogFolder);

		Run run = cli(RUN_SECONDS, "--load");

		assertEquals(1, run.exitCode(), run.console());
		assertFalse(run.console().contains("\tat "), run.console());
	}

	/** Removes the config file, or gives it a log folder that does not exist and no match rules. */
	private void spoilConfig(boolean brokenLogFolder) throws Exception {
		Path config = project.resolve("config/global-match.properties");
		if (!brokenLogFolder) {
			Files.delete(config);
			return;
		}
		Files.write(config, Files.readAllLines(config).stream()
				.filter(line -> !line.startsWith("MatchingRules="))
				.map(line -> line.startsWith("ProcessedFilesDirectory=") ? line + "/absent/folder" : line)
				.toList());
	}

	private void loadTwoTimes(String badName, String... step) throws Exception {
		Path bad = input.resolve(badName);

		Run first = cli(LOAD_SECONDS, step);
		assertEquals(0, first.exitCode(), first.console());
		assertEquals(2, Files.readAllLines(bad).size(), first.console());

		assertSkipped(cli(LOAD_SECONDS, step), bad);
	}

	private static void assertSkipped(Run run, Path bad) throws Exception {
		assertEquals(0, run.exitCode(), run.console());
		assertTrue(run.console().lines()
				.anyMatch(line -> line.contains(SKIP) && line.endsWith(bad.getFileName().toString())), run.console());
		assertEquals(2, Files.readAllLines(bad).size(), run.console());
	}

	private void assertFolderNotRead(Run run) {
		assertAll(
				() -> assertEquals(1, run.exitCode(), run.console()),
				() -> assertTrue(run.console().contains("load step failed for directory " + input), run.console()),
				() -> assertFalse(run.console().contains("NullPointerException"), run.console()));
	}

	private static long count(Run run, String text) {
		return run.console().lines().filter(line -> line.contains(text)).count();
	}

	private Run cli(long seconds, String... step) throws Exception {
		List<String> args = new ArrayList<>(List.of("--directory", project.toString()));
		args.addAll(List.of(step));
		return child(seconds, GlobalMatchSqlite.class, args.toArray(String[]::new));
	}

	private Run child(long seconds, Class<?> mainClass, String... args) throws Exception {
		Path console = Files.createTempFile(root, "console", ".txt");
		List<String> command = new ArrayList<>(List.of(
				Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"-cp", System.getProperty("java.class.path"), mainClass.getName()));
		command.addAll(List.of(args));
		Process process = new ProcessBuilder(command)
				.directory(workDir.toFile())
				.redirectErrorStream(true)
				.redirectOutput(console.toFile())
				.start();
		if (!process.waitFor(seconds, TimeUnit.SECONDS)) {
			process.destroyForcibly().waitFor();
			throw new AssertionError("the run did not end in " + seconds + " seconds: " + Files.readString(console));
		}
		return new Run(process.exitValue(), Files.readString(console, StandardCharsets.UTF_8));
	}

	/** Calls the constructor and the file name method in a child process. */
	static final class Probe {
		public static void main(String[] args) {
			try {
				GlobalMatchSqlite matcher = new GlobalMatchSqlite(args[1], 0);
				for (int i = 2; i < args.length; i++) {
					System.out.println("renamed: " + matcher.changeFileExtension(args[i], "bad"));
				}
			} catch (StepFailedException failure) {
				System.out.println("caught: "
						+ StepTaskRunner.failureText("load", failure, GlobalMatchSqlite.lastWrittenLog()));
			}
		}
	}
}
