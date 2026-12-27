package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Checks the copy, links, read-only files, folders, and a file system with no posix view. */
class OwnerOnlyFileTest {
  private static final String OWNER_ONLY = "rw-------";
  private static final String OPEN_TO_ALL = "rw-r--r--";

  @TempDir
  Path root;

  @Test
  void aCopyIsOwnerOnlyAndKeepsTheTextAndTheModifiedTime() throws Exception {
    assumePosix();
    Path source = writeOpen("source.csv", "new rows\n");
    FileTime modified = FileTime.from(Instant.parse("2020-05-16T14:28:04Z"));
    Files.setLastModifiedTime(source, modified);
    Path newTarget = root.resolve("new folder/target.csv");
    Path olderTarget = writeOpen("target.csv", "older rows\n");
    writeOpen("target.csv.part", "rows of a run that stopped\n");

    OwnerOnlyFile.copy(source, newTarget);
    OwnerOnlyFile.copy(source, olderTarget);

    for (Path target : List.of(newTarget, olderTarget)) {
      assertAll(
          () -> assertEquals(OWNER_ONLY, mode(target)),
          () -> assertEquals("new rows\n", Files.readString(target)),
          () -> assertEquals(modified, Files.getLastModifiedTime(target)));
    }
    assertEquals(List.of("new folder", "source.csv", "target.csv"), names(root));
    assertEquals(List.of("target.csv"), names(newTarget.getParent()));
  }

  /** The read of a folder fails, which is after the copy made its unfinished file. */
  @Test
  void aCopyThatFailsLeavesNoPartFileAndKeepsTheOlderTarget() throws Exception {
    Path source = Files.createDirectory(root.resolve("source"));
    Path target = Files.writeString(root.resolve("target.csv"), "older rows\n");

    assertThrows(IOException.class, () -> OwnerOnlyFile.copy(source, target));

    assertAll(
        () -> assertEquals("older rows\n", Files.readString(target)),
        () -> assertEquals(List.of("source", "target.csv"), names(root)));
  }

  @Test
  void aCopyToTheSameFileThrowsAndKeepsTheFile() throws Exception {
    Path file = Files.writeString(root.resolve("rows.csv"), "rows\n");

    assertThrows(IOException.class, () -> OwnerOnlyFile.copy(file, root.resolve("./rows.csv")));

    assertAll(
        () -> assertEquals("rows\n", Files.readString(file)),
        () -> assertEquals(List.of("rows.csv"), names(root)));
  }

  @Test
  void aDatabaseLinkToAMissingFileStopsTheLoad() throws Exception {
    assumePosix();
    TwoProjectTestSupport.createProject(root, "0 | start");
    Path database = root.resolve("data/matching.db");
    Files.delete(database);
    Path missing = root.resolve("missing.db");
    Files.createSymbolicLink(database, missing);
    GlobalMatchSqlite program = new GlobalMatchSqlite(root.toString(), 0);

    StepFailedException failure = assertThrows(StepFailedException.class,
        () -> program.processInputFiles(1, "", ""));

    String log = Files.readString(GlobalMatchSqlite.lastWrittenLog());
    assertAll(
        () -> assertTrue(failure.getMessage().startsWith("database step failed for file "), failure.getMessage()),
        () -> assertTrue(failure.getMessage().contains("symbolic link to a missing file"), failure.getMessage()),
        () -> assertInstanceOf(IOException.class, failure.getCause()),
        () -> assertTrue(log.contains(failure.getMessage()), log),
        () -> assertFalse(Files.exists(missing), "the load made the missing file"));
  }

  @Test
  void aLinkRestrictsTheFileThatItPointsTo() throws Exception {
    assumePosix();
    Path file = writeOpen("rows.csv", "rows\n");
    Path link = Files.createSymbolicLink(root.resolve("link.csv"), file);

    OwnerOnlyFile.createOrRestrict(link);

    assertAll(
        () -> assertEquals(OWNER_ONLY, mode(file)),
        () -> assertTrue(Files.isSymbolicLink(link)));
  }

  @Test
  void aReadOnlyFileStaysReadOnlyAndKeepsItsText() throws Exception {
    assumePosix();
    Path file = Files.writeString(root.resolve("log.txt"), "a line\n");
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r--r--r--"));

    OwnerOnlyFile.createOrRestrict(file);

    assertAll(
        () -> assertEquals("r--------", mode(file)),
        () -> assertEquals("a line\n", Files.readString(file)));
  }

  @Test
  void aLineCannotGoToAFolderAndTheFolderKeepsItsMode() throws Exception {
    assumePosix();
    Path folder = Files.createDirectory(root.resolve("hashes_1.bad"));
    Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwxr-xr-x"));

    assertThrows(IOException.class, () -> OwnerOnlyFile.appendLine(folder, "a line"));

    assertEquals("rwxr-xr-x", mode(folder));
  }

  /** The zip file system of the JDK has no posix view, on each platform. */
  @Test
  void aFileSystemWithNoPosixViewGetsAPlainFile() throws Exception {
    try (FileSystem zip = FileSystems.newFileSystem(root.resolve("files.zip"), Map.of("create", "true"))) {
      assertFalse(zip.supportedFileAttributeViews().contains("posix"));
      Path file = zip.getPath("/rows.csv");

      OwnerOnlyFile.createOrRestrict(file);
      assertTrue(Files.isRegularFile(file));
      Files.writeString(file, "rows\n");
      OwnerOnlyFile.createOrRestrict(file);

      assertEquals("rows\n", Files.readString(file));
    }
  }

  private Path writeOpen(String name, String text) throws IOException {
    Path file = Files.writeString(root.resolve(name), text);
    return Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(OPEN_TO_ALL));
  }

  private static String mode(Path file) throws IOException {
    return PosixFilePermissions.toString(Files.getPosixFilePermissions(file));
  }

  private static List<String> names(Path folder) throws IOException {
    try (Stream<Path> files = Files.list(folder)) {
      return files.map(path -> path.getFileName().toString()).sorted().toList();
    }
  }

  private void assumePosix() {
    assumeTrue(root.getFileSystem().supportedFileAttributeViews().contains("posix"), "no posix view");
  }
}
