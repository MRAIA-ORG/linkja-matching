package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.linkja.matching.SeedFileTestSupport.Run;

/**
 * Checks that the command line refuses arguments that it cannot use, before a step starts, and that a load
 * never makes the saved Global ID number lower. Each case starts a child process.
 */
@Execution(ExecutionMode.CONCURRENT)
class MatchCliArgsTest {

  private static final int REFUSED = 0xFF; // the low byte of System.exit(-1): Windows gives -1, others give 255
  private static final String SEED_LINE = "100 | start";

  @TempDir
  Path root;
  private SeedFileTestSupport project;
  private Path input;

  @BeforeEach
  void createProject() throws Exception {
    project = SeedFileTestSupport.create(root);
    Files.write(project.seedFile(), List.of(SEED_LINE));
    input = project.writeLoadInput();
    project.insert(7, "P1", "a");
  }

  static Stream<Arguments> refused() {
    return Stream.of(
        Arguments.of("--seed", List.of("--load", "--seed")),
        Arguments.of("--prefix", List.of("--load", "--prefix")),
        Arguments.of("--suffix", List.of("--load", "--suffix")),
        Arguments.of("--directory", List.of("--load", "--directory")),
        Arguments.of("--match", List.of("--match")),
        Arguments.of("--match", List.of("--load", "--match")),
        Arguments.of("--report", List.of("--report")),
        Arguments.of("--match", List.of("--match", "--seed", "5")),
        Arguments.of("--report", List.of("--report", "--SEED", "200")),
        Arguments.of("--report", List.of("--report", "--load")),
        Arguments.of("--prefix", List.of("--load", "--prefix", "--suffix", ".csv")),
        Arguments.of("--directory", List.of("--load", "--directory", "")),
        Arguments.of("--report", List.of("--report", "")),
        Arguments.of("--laod", List.of("--laod")),
        Arguments.of("--sufix", List.of("--load", "--sufix", ".txt")),
        Arguments.of("--suffix=.txt", List.of("--load", "--suffix=.txt")),
        Arguments.of("--directory=/other", List.of("--load", "--directory=/other")),
        Arguments.of("--sede", List.of("--match", "3", "--sede", "500")),
        Arguments.of("stray", List.of("--load", "stray")),
        Arguments.of("4", List.of("--match", "3", "4")),
        Arguments.of("\"3\"", List.of("3")),
        Arguments.of("step", List.of()),
        Arguments.of("step", List.of("--load", "--match", "3")),
        Arguments.of("step", List.of("--match", "3", "--report", "All")),
        Arguments.of("abc", List.of("--match", "abc")),
        Arguments.of("3,", List.of("--match", "3,")),
        Arguments.of("13", List.of("--match", "3,13")),
        Arguments.of("-1", List.of("--match", "-1")),
        Arguments.of("--match", List.of("--match", "")));
  }

  @ParameterizedTest
  @MethodSource("refused")
  void anArgumentThatCannotBeUsedStopsTheRunBeforeAStepStarts(String named, List<String> args) throws Exception {
    Run run = project.run(args.toArray(String[]::new));

    assertAll(
        () -> assertEquals(REFUSED, run.exitCode() & 0xFF, run.console()),
        () -> assertTrue(run.console().lines().map(l -> l.split("Valid params")[0])
            .anyMatch(l -> l.startsWith("Invalid ") && l.contains(named)),
            "no line that starts with \"Invalid \" and names " + named + ": " + run.console()),
        () -> assertNoStackTrace(run),
        () -> assertNothingChanged());
  }

  @Test
  void aLoadWithASeedBelowTheSeedFileStopsBeforeItReadsAFile() throws Exception {
    Run run = project.run("--load", "--seed", "5");

    assertAll(
        () -> assertEquals(1, run.exitCode(), run.console()),
        () -> SeedFileTestSupport.findLineContainingAll(run.console(), "load step failed", "--seed", "5", "100",
            SeedFileTestSupport.SEED_FILE_NAME),
        () -> assertNoStackTrace(run),
        () -> assertNothingChanged());
  }

  @ParameterizedTest
  @ValueSource(strings = { "0, 100", "100, 100", "500, 500" })
  void aLoadKeepsOrRaisesTheSavedNumber(String seedAndResult) throws Exception {
    String[] parts = seedAndResult.split(", ");

    Run run = project.run("--load", "--seed", parts[0]);

    assertLoaded(run, parts[1]);
  }

  @Test
  void aLoadWithASeedMakesAMissingSeedFile() throws Exception {
    Files.delete(project.seedFile());

    assertLoaded(project.run("--load", "--seed", "5"), "5");
  }

  @Test
  void optionsAreReadInAnyLetterCase() throws Exception {
    assertLoaded(project.run("--LOAD", "--Prefix", "hashes", "--SUFFIX", ".csv"), "100");
  }

  @Test
  void aProjectFolderAndAStepNumberStillWork() throws Exception {
    assertLoaded(project.runClass(Runner.class.getName(), root.toString(), "1"), "100");
  }

  @ParameterizedTest
  @ValueSource(strings = { "2 --match 0", "--match 0 2" })
  void theRulesOfTheMatchOptionStayWhenTheStepNumberIsAlsoGiven(String step) throws Exception {
    Run run = project.run(step.split(" ")); // the config file has rule 3

    assertAll(
        () -> assertEquals(0, run.exitCode(), run.console()),
        () -> assertTrue(run.console().contains("Run patient match rule sequence [0]"), run.console()));
  }

  @Test
  void aRunWithNoArgumentsShowsTheOptionsAndEndsWell() throws Exception {
    Run run = project.runClass(Runner.class.getName());

    assertAll(
        () -> assertEquals(0, run.exitCode(), run.console()),
        () -> assertTrue(run.console().contains("Valid params"), run.console()),
        () -> assertNothingChanged());
  }

  private void assertLoaded(Run run, String savedNumber) {
    assertAll(
        () -> assertEquals(0, run.exitCode(), run.console()),
        () -> assertFalse(Files.exists(input), "the input file was not loaded: " + run.console()),
        () -> assertEquals(1, project.queryInt("SELECT COUNT(*) FROM InclusionPatients")),
        () -> assertTrue(Files.readString(project.seedFile()).startsWith(savedNumber + " | "),
            Files.readString(project.seedFile())));
  }

  private void assertNothingChanged() {
    assertAll(
        () -> assertTrue(Files.exists(input), "the input file was moved"),
        () -> assertEquals(0, project.queryInt("SELECT COUNT(*) FROM InclusionPatients")),
        () -> assertEquals(1, project.queryInt("SELECT COUNT(*) FROM GlobalMatch WHERE globalId = 7"),
            "GlobalMatch changed"),
        () -> assertEquals(List.of(SEED_LINE), Files.readAllLines(project.seedFile()), "the seed file changed"),
        () -> project.assertNoReport());
  }

  private static void assertNoStackTrace(Run run) {
    assertFalse(run.console().contains("Exception"), run.console());
  }
}
