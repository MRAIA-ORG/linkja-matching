package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Checks that each file from a load and a report is open to its owner only.
 * A file system with no posix view has no such permissions, so the tests skip there.
 */
class OwnerOnlyPermissionsTest {
  private static final String OWNER_ONLY = "rw-------";
  private static final String OPEN_TO_ALL = "rw-r--r--";

  // invented values, 64 hex digits
  private static final String PID = "11".repeat(32);
  private static final String HASH1 = "A1".repeat(32);
  private static final String HASH4 = "B1".repeat(32);

  @TempDir
  Path root;
  private Path database;

  @BeforeEach
  void needPosixPermissions() {
    assumeTrue(root.getFileSystem().supportedFileAttributeViews().contains("posix"), "no posix view");
    database = root.resolve("data/matching.db");
  }

  @Test
  void aNewDatabaseIsOwnerOnly() throws Exception {
    TwoProjectTestSupport.createProject(root, "0 | start");
    Files.delete(database);

    new GlobalMatchSqlite(root.toString(), 0).connectDb();

    assertEquals(OWNER_ONLY, mode(database));
  }

  /** SQLite gives the journal the mode of the database. */
  @Test
  void anOlderDatabaseAndItsJournalBecomeOwnerOnly() throws Exception {
    TwoProjectTestSupport.createProject(root, "0 | start");
    openToAll(database);

    new GlobalMatchSqlite(root.toString(), 0).connectDb();

    try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database);
        Statement statement = db.createStatement()) {
      db.setAutoCommit(false);
      statement.execute("INSERT INTO GlobalMatch (globalId, pidhash) VALUES (0, '" + PID + "')");
      Path journal = database.resolveSibling("matching.db-journal");
      assertTrue(Files.exists(journal), "the open transaction has no journal");
      assertAll(
          () -> assertEquals(OWNER_ONLY, mode(database)),
          () -> assertEquals(OWNER_ONLY, mode(journal)));
      db.rollback();
    }
  }

  @Test
  void theFilesOfALoadAreOwnerOnly() throws Exception {
    TwoProjectTestSupport.createProject(root, "0 | start");
    TwoProjectTestSupport.writeInput(root, "hashes_1.csv",
        TwoProjectTestSupport.row("001", "Proj", PID, HASH1, HASH4),
        TwoProjectTestSupport.row("001", "Proj", "NULL", HASH1, HASH4));
    Path input = root.resolve("data/input/hashes_1.csv");
    String inputText = Files.readString(input);
    openToAll(input);
    Path processed = root.resolve("data/processed/hashes_1.csv");
    Files.writeString(processed, "older copy\n");
    openToAll(processed);

    new GlobalMatchSqlite(root.toString(), 0).processInputFiles(1, "", "");

    assertAll(
        () -> assertEquals(OWNER_ONLY, mode(root.resolve("data/input/hashes_1.bad"))),
        () -> assertEquals(OWNER_ONLY, mode(GlobalMatchSqlite.lastWrittenLog())),
        () -> assertEquals(OWNER_ONLY, mode(processed)),
        () -> assertEquals(inputText, Files.readString(processed)));
  }

  @Test
  void olderBadAndLogFilesBecomeOwnerOnlyAndKeepTheirLines() throws Exception {
    TwoProjectTestSupport.createProject(root, "0 | start");
    GlobalMatchSqlite program = new GlobalMatchSqlite(root.toString(), 0);
    Path log = GlobalMatchSqlite.lastWrittenLog();
    Files.writeString(log, "older log line\n", StandardOpenOption.TRUNCATE_EXISTING);
    openToAll(log);
    Path bad = Files.writeString(root.resolve("data/input/hashes_1.bad"), "older bad line\n");
    openToAll(bad);

    assertTrue(program.writeInvalidData(bad.toString(), "new bad line"));
    program.writeLog(0, "new log line", false);

    List<String> logLines = Files.readAllLines(log);
    assertAll(
        () -> assertEquals(OWNER_ONLY, mode(bad)),
        () -> assertEquals(OWNER_ONLY, mode(log)),
        () -> assertEquals(List.of("older bad line", "new bad line"), Files.readAllLines(bad)),
        () -> assertEquals(2, logLines.size(), logLines.toString()),
        () -> assertEquals("older log line", logLines.get(0)),
        () -> assertTrue(logLines.get(1).endsWith("new log line"), logLines.get(1)));
  }

  @Test
  void aReportIsOwnerOnly() throws Exception {
    MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
    support.insertRow(Map.of());
    support.runMatch(3);

    assertEquals(OWNER_ONLY, mode(support.runReport("All")));
  }

  private static void openToAll(Path file) throws IOException {
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(OPEN_TO_ALL));
  }

  private static String mode(Path file) throws IOException {
    return PosixFilePermissions.toString(Files.getPosixFilePermissions(file));
  }
}
