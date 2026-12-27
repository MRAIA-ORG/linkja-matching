package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A site ID is a part of the report name. The report must stop for a site ID that can change the folder of the
 * report. It must then write no file, use no Global ID, and not show the site ID. Each site here has one excluded
 * patient, because the report step gives a Global ID to each of them.
 */
class ReportFileNameTest {
  private static final String SEED_LINE = "8 | start";
  private static final String LEAVES_FOLDER = "x/../../escape";

  @TempDir
  Path root;
  private MatchRuleTestSupport support;
  private Path output;
  private Path seedFile;

  @BeforeEach
  void makeProject() throws Exception {
    support = MatchRuleTestSupport.create(root, SEED_LINE);
    output = root.resolve("data/output");
    seedFile = root.resolve("config/global-match-globalId.txt");
  }

  @ParameterizedTest
  @ValueSource(strings = {"../escape", "a/b", "a\\b", "tab\tsite", "bad\0site"})
  void anUnsafeSiteIdStopsTheReport(String site) throws Exception {
    addExcludedPatient(site);

    StepFailedException failure = assertThrows(StepFailedException.class,
        () -> new GlobalMatchSqlite(root.toString(), 0).createReport1(site));

    String log = Files.readString(GlobalMatchSqlite.lastWrittenLog());
    assertAll(
        () -> assertFalse(failure.getMessage().contains(site), failure.getMessage()),
        () -> assertTrue(log.contains(failure.getMessage()), log),
        () -> assertFalse(log.contains(site), log),
        () -> assertEquals(List.of(), support.outputFileNames()),
        () -> assertEquals(List.of(SEED_LINE), Files.readAllLines(seedFile)));
  }

  /** The folder "report1-x" is there, so the path of the report is good and is in the parent of the output folder. */
  @Test
  void aSiteIdThatLeavesTheOutputFolderWritesNoReport() throws Exception {
    addExcludedPatient(LEAVES_FOLDER);
    Files.createDirectory(output.resolve("report1-x"));
    List<Path> before = allFiles();

    assertThrows(StepFailedException.class,
        () -> new GlobalMatchSqlite(root.toString(), 0).createReport1(LEAVES_FOLDER));

    assertAll(
        () -> assertEquals(before, allFiles()),
        () -> assertEquals(List.of(SEED_LINE), Files.readAllLines(seedFile)));
  }

  @Test
  void anUnsafeSiteIdStopsTheReportInTheCurrentFolder() throws Exception {
    addExcludedPatient("../escape");

    Run run = runReportInOutputFolder("../escape");

    assertAll(
        () -> assertEquals(1, run.exitCode(), run.console()),
        () -> assertFalse(run.console().contains("../escape"), run.console()),
        () -> assertEquals(List.of(), support.outputFileNames()),
        () -> assertEquals(List.of(SEED_LINE), Files.readAllLines(seedFile)));
  }

  @Test
  void aGoodSiteIdWorksInTheCurrentFolder() throws Exception {
    addExcludedPatient("1");

    Run run = runReportInOutputFolder("1");

    List<String> names = support.outputFileNames();
    assertAll(
        () -> assertEquals(0, run.exitCode(), run.console()),
        () -> assertEquals(1, names.size(), names.toString()),
        () -> assertTrue(names.get(0).matches("report1-1-\\d{8}-\\d{6}\\.txt"), names.toString()),
        () -> assertEquals(9, support.readSeed()));
  }

  @ParameterizedTest
  @ValueSource(strings = {".", "./", "", "out", "out/../out", "..", "/"})
  void aFileInTheFolderIsAccepted(String folder) {
    String file = Path.of(folder).resolve("report1-1.txt").toString();

    assertTrue(ReportFileName.isDirectlyIn(folder, file), file);
  }

  @ParameterizedTest
  @ValueSource(strings = {"../escape.txt", "x/../../escape.txt", "below/report1-1.txt", "bad\0name.txt"})
  void aFileThatIsNotDirectlyInTheFolderIsRefused(String fileName) {
    assertAll(
        () -> assertFalse(ReportFileName.isDirectlyIn(".", "./" + fileName)),
        () -> assertFalse(ReportFileName.isDirectlyIn("out", "out/" + fileName)));
  }

  @Test
  void aFolderThatIsNotAPathIsRefused() {
    assertFalse(ReportFileName.isDirectlyIn("bad\0folder", "report1-1.txt"));
  }

  @Test
  void aMissingSiteIdIsNotUnsafe() {
    assertFalse(ReportFileName.isUnsafe(null));
  }

  private void addExcludedPatient(String site) throws Exception {
    support.insertExclusion(site, "Proj", MatchRuleTestSupport.hex(1));
  }

  private List<Path> allFiles() throws Exception {
    try (var files = Files.walk(root.resolve("data"))) {
      // the log is a new file of each run
      return files.filter(file -> !file.getFileName().toString().startsWith("match-log-")).sorted().toList();
    }
  }

  private record Run(int exitCode, String console) {
  }

  /** Runs the report step in its own process. The output folder is "." there. */
  private Run runReportInOutputFolder(String site) throws Exception {
    Path properties = root.resolve("config/global-match.properties");
    String text = Files.readString(properties);
    Files.writeString(properties, text.replace("%ProjectRoot%/data/output", "."));
    Path console = root.resolve("console.txt");
    Process process = new ProcessBuilder(
        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
        "-cp", System.getProperty("java.class.path"), GlobalMatchSqlite.class.getName(),
        "--directory", root.toString(), "--report", site)
        .directory(output.toFile()).redirectErrorStream(true).redirectOutput(console.toFile()).start();
    if (!process.waitFor(2, TimeUnit.MINUTES)) {
      process.destroyForcibly();
      throw new IllegalStateException("the run did not end: " + Files.readString(console));
    }
    return new Run(process.exitValue(), Files.readString(console, StandardCharsets.UTF_8));
  }
}
