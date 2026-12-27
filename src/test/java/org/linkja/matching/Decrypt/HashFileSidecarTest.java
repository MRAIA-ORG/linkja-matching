package org.linkja.matching.Decrypt;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.linkja.core.EncryptedHashFileMetadata;
import org.linkja.crypto.Library;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The decrypt command checks each hash file against its .meta file, when there is one. Each test runs the full
 * command, because the exit code and the text are a part of the result. All values are invented.
 */
class HashFileSidecarTest {
  private static final String PREFIX = "invented-";
  private static final String SETTINGS_A = "a".repeat(64);
  private static final String SETTINGS_B = "b".repeat(64);
  private static final int MAX_META_BYTES = 64 * 1024;

  @TempDir
  Path project;
  private Path input;
  private File publicKey;

  @BeforeEach
  void makeProject() throws Exception {
    input = Files.createDirectories(project.resolve("data").resolve("input"));
    publicKey = writePem("public.key", "PUBLIC KEY", DecryptFilesTest.KEY_PAIR.getPublic().getEncoded());
    writePem("private.key", "PRIVATE KEY", DecryptFilesTest.KEY_PAIR.getPrivate().getEncoded());
  }

  @Test
  void filesWithNoMetaFileGiveNoNewText() throws Exception {
    Path first = writeHashFile("a");
    Path second = writeHashFile("b");

    RunResult result = runDecrypt();

    assertEquals(0, result.exitCode, result.output);
    assertEquals(List.of("Processing " + first, "Processing " + second),
      result.output.lines().dropWhile(line -> !line.startsWith("Linkja Matching")).skip(1).toList());
    assertEquals(List.of("a.csv", "b.csv"), csvNames());
  }

  @Test
  void goodMetaFileGivesTheCsvAndNoWarning() throws Exception {
    writeMeta(writeHashFile("Zürich"), SETTINGS_A, "1.1.1");

    RunResult result = runDecrypt();

    assertEquals(0, result.exitCode, result.output);
    assertFalse(result.output.contains("Warning"), result.output);
    assertEquals(1, csvNames().size());
  }

  @ParameterizedTest
  @ValueSource(strings = {"last row", "site ID"})
  void damagedFileIsRefusedAndTheOtherFileGoesOn(String place) throws Exception {
    Path damaged = writeHashFile("a");
    writeMeta(damaged, SETTINGS_A, "1.1.1");
    writeMeta(writeHashFile("b"), SETTINGS_A, "1.1.1");
    byte[] bytes = Files.readAllBytes(damaged);
    int position = place.equals("site ID")
      ? new String(bytes, StandardCharsets.ISO_8859_1).indexOf("site1") + 4
      : bytes.length - 1;
    bytes[position] = '3';  // a good digit in the two places, so only the checksum can find it
    Files.write(damaged, bytes);
    Path olderCsv = Files.writeString(input.resolve(PREFIX + "a.csv"), "rows of an older run\n");

    RunResult result = runDecrypt();

    assertEquals(1, result.exitCode, result.output);
    assertRefused(result, "a", "the file does not match the checksum in its .meta file");
    assertTrue(result.output.contains("An older CSV file is there"), result.output);
    assertEquals("rows of an older run\n", Files.readString(olderCsv));
    assertEquals(List.of("a.csv", "b.csv"), csvNames());
  }

  @Test
  void badMetaFilesAreRefusedWithNoValueInTheText() throws Exception {
    // File name, the key of the line to replace in a good .meta file, the new line, and the reason in the text.
    List<List<String>> badLines = List.of(
      List.of("other-version", "sidecar_version", "sidecar_version=2", "has no sidecar_version"),
      List.of("no-checksum", "hash_file_sha256", "", "has no hash_file_sha256"),
      List.of("short-checksum", "hash_file_sha256", "hash_file_sha256=LEAK12", "has no hash_file_sha256"),
      List.of("bad-settings", "settings_lists_sha256", "settings_lists_sha256=LEAK34", "has no settings_lists_sha256"),
      List.of("control-character", "tool_version", "tool_version=LEAK56\\u001b[2J", "has no tool_version"),
      List.of("bad-escape", "tool_version", "tool_version=LEAK78\\u00zz", "cannot be read (IllegalArgumentException)"),
      // The two lines have good values, so only the check for a second line can find this.
      List.of("same-key-twice", "tool_version", "tool_version=1.1.1\ntool_version=1.1.1", "has a key more than once"),
      List.of("too-large", "tool_name", "tool_name=" + "x".repeat(MAX_META_BYTES), "is too large"));
    for (List<String> bad : badLines) {
      Path meta = writeMeta(writeHashFile(bad.get(0)), SETTINGS_A, "1.1.1");
      String oldLine = Files.readAllLines(meta).stream().filter(line -> line.startsWith(bad.get(1) + "=")).findFirst().orElseThrow();
      Files.writeString(meta, Files.readString(meta).replace(oldLine, bad.get(2)));
    }
    // Too large for one Java array, so a read of the full file fails. On Linux and macOS, the added part takes no
    // disk space. Windows can reserve all 3 GiB, so there the file keeps its first size, which is also too large.
    if (!OS.WINDOWS.isCurrentOs()) {
      try (RandomAccessFile tooLarge = new RandomAccessFile(input.resolve(PREFIX + "too-large.enc.meta").toFile(), "rw")) {
        tooLarge.setLength(3L << 30);
      }
    }
    Files.writeString(writeMeta(writeHashFile("empty"), SETTINGS_A, "1.1.1"), "");
    Path otherEncoding = writeMeta(writeHashFile("not-utf8"), SETTINGS_A, "1.1.1");
    Files.write(otherEncoding, ("site=Zürich\n" + Files.readString(otherEncoding)).getBytes(StandardCharsets.ISO_8859_1));

    RunResult result = runDecrypt();

    assertEquals(1, result.exitCode, result.output);
    assertTrue(result.output.contains("Decryption failed for 10 of 10 files"), result.output);
    for (List<String> bad : badLines) {
      assertRefused(result, bad.get(0), "the .meta file " + bad.get(3));
    }
    assertRefused(result, "empty", "the .meta file has no sidecar_version");
    assertRefused(result, "not-utf8", "the .meta file cannot be read (MalformedInputException)");
    assertFalse(result.output.contains("LEAK"), result.output);
    assertFalse(result.output.contains(".enc.meta"), result.output);
    assertFalse(result.output.contains("\tat "), result.output);
    assertEquals(List.of(), csvNames());
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  void metaThatIsNotARegularFileIsRefused() throws Exception {
    Files.createSymbolicLink(Path.of(writeHashFile("broken-link") + ".meta"), project.resolve("LEAK-missing"));
    Files.createDirectory(Path.of(writeHashFile("folder") + ".meta"));
    // A read of a pipe with no writer never ends.
    String pipe = writeHashFile("pipe") + ".meta";
    assertEquals(0, new ProcessBuilder("mkfifo", pipe).start().waitFor());
    Path linked = writeMeta(writeHashFile("good-link"), SETTINGS_A, "1.1.1");
    Files.createSymbolicLink(linked, Files.move(linked, project.resolve("moved.meta")));

    RunResult result = runDecrypt();

    assertEquals(1, result.exitCode, result.output);
    for (String name : List.of("broken-link", "folder", "pipe")) {
      assertRefused(result, name, "the .meta file is not a regular file");
    }
    assertFalse(result.output.contains("LEAK"), result.output);
    assertEquals(List.of("good-link.csv"), csvNames());
  }

  @Test
  void metaWithNoReadPermissionIsRefused() throws Exception {
    assumeTrue(project.getFileSystem().supportedFileAttributeViews().contains("posix"), "no posix view");
    Path meta = writeMeta(writeHashFile("locked"), SETTINGS_A, "1.1.1");
    Files.setPosixFilePermissions(meta, PosixFilePermissions.fromString("---------"));
    try {
      assumeFalse(Files.isReadable(meta), "this user can read every file");  // e.g. root

      RunResult result = runDecrypt();

      assertEquals(1, result.exitCode, result.output);
      assertRefused(result, "locked", "the .meta file cannot be read (AccessDeniedException)");
      assertEquals(List.of(), csvNames());
    }
    finally {
      Files.setPosixFilePermissions(meta, PosixFilePermissions.fromString("rw-------"));
    }
  }

  @Test
  void differentSettingsStopBeforeAnyCsvAndNameEarlierFailures() throws Exception {
    writeMeta(writeHashFile("a"), SETTINGS_A, "1.1.1");
    writeMeta(writeHashFile("b"), SETTINGS_B, "1.1.1");
    writeMeta(writeHashFile("c"), SETTINGS_A, "1.1.1");
    writeHashFile("d");
    Files.writeString(writeMeta(writeHashFile("e"), SETTINGS_A, "1.1.1"), "");

    RunResult result = runDecrypt();

    assertEquals(1, result.exitCode, result.output);
    assertTrue(result.output.contains("different hashing settings or reference lists. This run wrote no CSV file."), result.output);
    assertEquals(List.of("Group 1: invented-a.enc, invented-c.enc", "Group 2: invented-b.enc"),
      result.output.lines().filter(line -> line.startsWith("Group ")).toList());
    assertTrue(result.output.contains("Decryption failed for 1 of 5 files"), result.output);
    assertRefused(result, "e", "the .meta file has no sidecar_version");
    assertFalse(result.output.contains(SETTINGS_A) || result.output.contains(SETTINGS_B), result.output);
    assertEquals(List.of(), csvNames());
  }

  @Test
  void aFileThatFailsDoesNotStopTheOthersForItsSettings() throws Exception {
    writeMeta(Files.writeString(input.resolve(PREFIX + "a.enc"), "not a hash file"), SETTINGS_B, "1.1.1");
    writeMeta(writeHashFile("b"), SETTINGS_A, "1.1.1");

    RunResult result = runDecrypt();

    assertEquals(1, result.exitCode, result.output);
    assertTrue(result.output.contains("Decryption failed for 1 of 2 files"), result.output);
    assertEquals(List.of("b.csv"), csvNames());
  }

  @Test
  void differentVersionsGiveAWarningAndAllCsvFiles() throws Exception {
    writeMeta(writeHashFile("a"), SETTINGS_A, "1.1.1");
    writeMeta(writeHashFile("b"), SETTINGS_A, "1.2.0");

    RunResult result = runDecrypt();

    assertEquals(0, result.exitCode, result.output);
    assertTrue(result.output.contains("Warning: different versions of linkja-hashing"), result.output);
    assertEquals(List.of("Version 1.1.1: invented-a.enc", "Version 1.2.0: invented-b.enc"),
      result.output.lines().filter(line -> line.startsWith("Version ")).toList());
    assertEquals(List.of("a.csv", "b.csv"), csvNames());
  }

  @Test
  void aMixedSetNamesTheFilesWithNoMetaFile() throws Exception {
    writeMeta(writeHashFile("a"), SETTINGS_A, "1.1.1");
    writeHashFile("b");

    RunResult result = runDecrypt();

    assertEquals(0, result.exitCode, result.output);
    assertTrue(result.output.lines().anyMatch(line ->
      line.startsWith("Warning: these files have no .meta file") && line.endsWith(": invented-b.enc")), result.output);
    assertEquals(List.of("a.csv", "b.csv"), csvNames());
  }

  private static void assertRefused(RunResult result, String name, String reason) {
    assertTrue(result.output.contains(PREFIX + name + ".enc: " + reason), name + ": " + reason + "\n" + result.output);
  }

  private Path writeHashFile(String name) throws Exception {
    Path file = input.resolve(PREFIX + name + ".enc");
    EncryptedHashFileMetadata metadata = new EncryptedHashFileMetadata(
      "site1", "project1", 2, 2, Library.generateKey(32), Library.getLibrarySignature());
    try (BufferedOutputStream stream = new BufferedOutputStream(Files.newOutputStream(file))) {
      metadata.write(stream, publicKey);
      stream.write("0123456789abcdef".repeat(16).getBytes(StandardCharsets.US_ASCII));
    }
    return file;
  }

  /** Writes the text that linkja-hashing writes: 13 sorted keys, UTF-8, LF line ends. */
  private static Path writeMeta(Path hashFile, String settings, String toolVersion) throws Exception {
    String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(hashFile)));
    String list = "c".repeat(64);
    return Files.writeString(Path.of(hashFile + ".meta"), String.join("\n",
      "field_ids_sha256=" + list, "generic_names_sha256=" + list, "hash_file_format_version=1",
      "hash_file_name=" + hashFile.getFileName(), "hash_file_sha256=" + checksum, "prefixes_sha256=" + list,
      "record_exclusion_mode=GenerateExclusions", "run_normalization_step=true", "settings_lists_sha256=" + settings,
      "sidecar_version=1", "suffixes_sha256=" + list, "tool_name=linkja-hashing", "tool_version=" + toolVersion, ""));
  }

  private File writePem(String name, String type, byte[] der) throws IOException {
    String body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der);
    return Files.writeString(project.resolve(name),
      "-----BEGIN " + type + "-----\n" + body + "\n-----END " + type + "-----\n").toFile();
  }

  private List<String> csvNames() throws IOException {
    try (Stream<Path> files = Files.list(input)) {
      return files.map(path -> path.getFileName().toString()).filter(name -> name.endsWith(".csv"))
        .map(name -> name.substring(PREFIX.length())).sorted().toList();
    }
  }

  /** Runs the program in its own JVM, so the test sees the exit code. A run that hangs fails the test. */
  private RunResult runDecrypt() throws Exception {
    Path output = project.resolve("output.txt");
    Process process = new ProcessBuilder(
      Path.of(System.getProperty("java.home"), "bin", "java").toString(),
      "--enable-native-access=ALL-UNNAMED",
      "-Djava.library.path=" + System.getProperty("java.library.path"),
      "-cp", System.getProperty("java.class.path"),
      DecryptFilesRunner.class.getName(),
      "--directory", project.toString(), "--prefix", PREFIX, "--suffix", ".enc", "--decryptionKey", "private.key")
      .redirectErrorStream(true).redirectOutput(output.toFile()).start();
    boolean ended = process.waitFor(60, TimeUnit.SECONDS);
    process.destroyForcibly();
    assertTrue(ended, "the decrypt command did not end");
    return new RunResult(process.exitValue(), Files.readString(output));
  }

  private record RunResult(int exitCode, String output) {}
}
