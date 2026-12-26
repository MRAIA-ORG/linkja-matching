package org.linkja.matching.Decrypt;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.linkja.core.EncryptedHashFileMetadata;
import org.linkja.core.LinkjaException;
import org.linkja.crypto.Library;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 * Tests the header hash column upper limit, its placement in header reading,
 * and read-only folder cleanup when a partial CSV file already exists.
 */
class DecryptHeaderLimitAndCleanupTest {
  private static final String PREFIX = "invented-";
  private static final String SUFFIX = ".enc";
  private static final String PRIVATE_KEY_NAME = "private.key";
  private static final String VALID_BLOCK = "0123456789abcdef".repeat(4);

  @TempDir
  Path project;
  private Path input;
  private File publicKey;
  private File privateKey;

  @BeforeEach
  void makeProject() throws Exception {
    input = Files.createDirectories(project.resolve("data").resolve("input"));
    publicKey = writePem(project, "public.key", "PUBLIC KEY", DecryptFilesTest.KEY_PAIR.getPublic().getEncoded());
    privateKey = writePem(project, PRIVATE_KEY_NAME, "PRIVATE KEY", DecryptFilesTest.KEY_PAIR.getPrivate().getEncoded());
  }

  @Test
  void zeroRowFileWithHugeColumnCountIsRefusedBeforeWritingHeader() throws Exception {
    File file = writeHashFile(input, PREFIX + "huge-empty" + SUFFIX, 5_000_000, 0, new byte[0]);

    LinkjaException error = assertThrows(LinkjaException.class, () -> DecryptFiles.decrypt(file, privateKey, SUFFIX));

    assertAll(
      () -> assertTrue(error.getMessage().contains(file.getName()), error.getMessage()),
      () -> assertTrue(error.getMessage().contains("5000000"), error.getMessage()),
      () -> assertTrue(error.getMessage().contains(Integer.toString(DecryptFiles.MAX_HASH_COLUMNS)), error.getMessage()),
      () -> assertEquals(List.of(PREFIX + "huge-empty.enc"), fileNames(input)));
  }

  @Test
  void dataBearingFileWithHugeColumnCountIsRefusedBeforeWritingHeader() throws Exception {
    File file = writeHashFile(input, PREFIX + "huge-data" + SUFFIX, 5_000_000, 1, blocks(2));

    LinkjaException error = assertThrows(LinkjaException.class, () -> DecryptFiles.decrypt(file, privateKey, SUFFIX));

    assertAll(
      () -> assertTrue(error.getMessage().contains(file.getName()), error.getMessage()),
      () -> assertTrue(error.getMessage().contains("5000000"), error.getMessage()),
      () -> assertTrue(error.getMessage().contains(Integer.toString(DecryptFiles.MAX_HASH_COLUMNS)), error.getMessage()),
      () -> assertEquals(List.of(PREFIX + "huge-data.enc"), fileNames(input)));
  }

  @Test
  void columnCountAtLimitPassesAndOneAboveLimitIsRefused() throws Exception {
    File atLimit = writeHashFile(input, PREFIX + "at-limit" + SUFFIX, DecryptFiles.MAX_HASH_COLUMNS, 0, new byte[0]);
    File overLimit = writeHashFile(input, PREFIX + "over-limit" + SUFFIX, DecryptFiles.MAX_HASH_COLUMNS + 1, 0, new byte[0]);

    DecryptFiles.decrypt(atLimit, privateKey, SUFFIX);
    LinkjaException error = assertThrows(LinkjaException.class, () -> DecryptFiles.decrypt(overLimit, privateKey, SUFFIX));

    List<String> headerLines = Files.readAllLines(input.resolve(PREFIX + "at-limit.csv"));
    assertAll(
      () -> assertEquals(1, headerLines.size()),
      () -> assertEquals(DecryptFiles.MAX_HASH_COLUMNS + 2, headerLines.get(0).split(",").length),
      () -> assertTrue(error.getMessage().contains(overLimit.getName()), error.getMessage()),
      () -> assertTrue(error.getMessage().contains(Integer.toString(DecryptFiles.MAX_HASH_COLUMNS + 1)), error.getMessage()),
      () -> assertTrue(error.getMessage().contains(Integer.toString(DecryptFiles.MAX_HASH_COLUMNS)), error.getMessage()),
      () -> assertEquals(
        List.of(PREFIX + "at-limit.csv", PREFIX + "at-limit.enc", PREFIX + "over-limit.enc"),
        fileNames(input)));
  }

  @Test
  void readOnlyFolderWithExistingPartPreservesPrimaryExceptionAndSuppressedCleanupError() throws Exception {
    File file = writeHashFile(input, PREFIX + "readonly-part" + SUFFIX, 2, 2, blocks(4));
    Path partial = input.resolve(PREFIX + "readonly-part.csv.part");
    Files.writeString(partial, "leftover\n");
    input.toFile().setWritable(false);
    try {
      assumeFalse(Files.isWritable(input), "this user can write every folder");

      LinkjaException error = assertThrows(LinkjaException.class, () -> DecryptFiles.decrypt(file, privateKey, SUFFIX));

      assertAll(
        () -> assertTrue(error.getMessage().contains(file.getName()), error.getMessage()),
        () -> assertTrue(error.getMessage().contains("AccessDeniedException"), error.getMessage()),
        () -> assertTrue(error.getMessage().contains(PREFIX + "readonly-part.csv.part"), error.getMessage()),
        () -> assertEquals(1, error.getSuppressed().length),
        () -> assertInstanceOf(AccessDeniedException.class, error.getSuppressed()[0]),
        () -> assertTrue(Files.isRegularFile(partial)));
    }
    finally {
      input.toFile().setWritable(true);
    }
  }

  @Test
  void runnerSummaryReportsExceptionTypeForReadOnlyFolderWithExistingPart() throws Exception {
    writeHashFile(input, PREFIX + "readonly-summary" + SUFFIX, 2, 2, blocks(4));
    Path partial = input.resolve(PREFIX + "readonly-summary.csv.part");
    Files.writeString(partial, "leftover\n");
    input.toFile().setWritable(false);
    try {
      assumeFalse(Files.isWritable(input), "this user can write every folder");

      RunResult result = runDecrypt(project);

      assertAll(
        () -> assertNotEquals(0, result.exitCode, result.output),
        () -> assertFalse(result.output.contains("\tat "), result.output),
        () -> assertTrue(result.output.contains(PREFIX + "readonly-summary.enc"), result.output),
        () -> assertTrue(result.output.contains("AccessDeniedException"), result.output),
        () -> assertTrue(Files.isRegularFile(partial)),
        () -> assertFalse(Files.exists(input.resolve(PREFIX + "readonly-summary.csv"))));
    }
    finally {
      input.toFile().setWritable(true);
    }
  }

  @Test
  void runnerRejectsOverLimitHeaderBeforeTouchingLeftoverPart() throws Exception {
    writeHashFile(input, PREFIX + "over-limit-part" + SUFFIX, DecryptFiles.MAX_HASH_COLUMNS + 1, 0, new byte[0]);
    Path partial = input.resolve(PREFIX + "over-limit-part.csv.part");
    Files.writeString(partial, "leftover\n");

    RunResult result = runDecrypt(project);

    assertAll(
      () -> assertNotEquals(0, result.exitCode, result.output),
      () -> assertFalse(result.output.contains("\tat "), result.output),
      () -> assertTrue(result.output.contains(PREFIX + "over-limit-part.enc"), result.output),
      () -> assertTrue(result.output.contains(Integer.toString(DecryptFiles.MAX_HASH_COLUMNS + 1)), result.output),
      () -> assertTrue(result.output.contains(Integer.toString(DecryptFiles.MAX_HASH_COLUMNS)), result.output),
      () -> assertFalse(Files.exists(input.resolve(PREFIX + "over-limit-part.csv"))));
    assertTrue(Files.isRegularFile(partial), result.output);
    assertEquals("leftover\n", Files.readString(partial));
  }

  @Test
  void missingNativeLibraryInReadOnlyFolderWithExistingPartPreservesLinkErrorAndSuppressedCleanupError() throws Exception {
    File file = writeHashFile(input, PREFIX + "error-cleanup" + SUFFIX, 2, 2, blocks(4));
    Path partial = input.resolve(PREFIX + "error-cleanup.csv.part");
    Files.writeString(partial, "leftover\n");
    Path emptyLibraryDir = Files.createDirectory(project.resolve("no-native-lib"));
    input.toFile().setWritable(false);
    try {
      assumeFalse(Files.isWritable(input), "this user can write every folder");

      RunResult result = runDirectDecrypt(file.toPath(), privateKey.toPath(), emptyLibraryDir);
      List<String> lines = result.output.lines().toList();

      assertAll(
        () -> assertEquals(0, result.exitCode, result.output),
        () -> assertTrue(lines.contains("THROWN=" + UnsatisfiedLinkError.class.getName()), result.output),
        () -> assertTrue(lines.contains("SUPPRESSED_COUNT=1"), result.output),
        () -> assertTrue(lines.contains("SUPPRESSED=" + AccessDeniedException.class.getName()), result.output),
        () -> assertTrue(Files.isRegularFile(partial), result.output),
        () -> assertFalse(Files.exists(input.resolve(PREFIX + "error-cleanup.csv"))));
    }
    finally {
      input.toFile().setWritable(true);
    }
  }

  private static byte[] blocks(int count) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] block = VALID_BLOCK.getBytes(StandardCharsets.US_ASCII);
    for (int i = 0; i < count; i++) {
      out.write(block);
    }
    return out.toByteArray();
  }

  private File writeHashFile(Path dir, String fileName, int columns, long rows, byte[] data) throws Exception {
    File file = dir.resolve(fileName).toFile();
    EncryptedHashFileMetadata metadata = new EncryptedHashFileMetadata(
      "site1", "project1", columns, rows, Library.generateKey(32), Library.getLibrarySignature());
    try (BufferedOutputStream stream = new BufferedOutputStream(Files.newOutputStream(file.toPath()))) {
      metadata.write(stream, publicKey);
      stream.write(data);
    }
    return file;
  }

  private static File writePem(Path dir, String name, String type, byte[] der) throws IOException {
    String body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der);
    Path path = dir.resolve(name);
    Files.writeString(path, "-----BEGIN " + type + "-----\n" + body + "\n-----END " + type + "-----\n");
    return path.toFile();
  }

  private static List<String> fileNames(Path dir) throws IOException {
    try (Stream<Path> files = Files.list(dir)) {
      return files.map(path -> path.getFileName().toString()).sorted().collect(Collectors.toList());
    }
  }

  private static RunResult runDecrypt(Path directory) throws Exception {
    return runJava(
      System.getProperty("java.library.path"),
      DecryptFilesRunner.class.getName(),
      "--directory", directory.toString(), "--prefix", PREFIX, "--suffix", SUFFIX, "--decryptionKey", PRIVATE_KEY_NAME);
  }

  private static RunResult runDirectDecrypt(Path encryptedFile, Path keyFile, Path nativeLibDir) throws Exception {
    return runJava(
      nativeLibDir.toAbsolutePath().toString(),
      DecryptHeaderLimitAndCleanupTest.class.getName(),
      encryptedFile.toString(), keyFile.toString(), SUFFIX);
  }

  private static RunResult runJava(String libraryPath, String mainClass, String... args) throws Exception {
    List<String> command = new ArrayList<>(List.of(
      Path.of(System.getProperty("java.home"), "bin", "java").toString(),
      "--enable-native-access=ALL-UNNAMED",
      "-Djava.library.path=" + libraryPath,
      "-cp", System.getProperty("java.class.path"),
      mainClass));
    command.addAll(List.of(args));
    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    if (!process.waitFor(2, TimeUnit.MINUTES)) {
      process.destroyForcibly();
      throw new IllegalStateException("decrypt did not end");
    }
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    return new RunResult(process.exitValue(), output);
  }

  /**
   * Child process entry point for calling DecryptFiles.decrypt without the
   * native library loaded in the parent test JVM.
   */
  public static void main(String[] args) {
    try {
      DecryptFiles.decrypt(new File(args[0]), new File(args[1]), args[2]);
      System.out.println("RESULT=OK");
    }
    catch (Throwable thrown) {
      System.out.println("THROWN=" + thrown.getClass().getName());
      Throwable[] suppressed = thrown.getSuppressed();
      System.out.println("SUPPRESSED_COUNT=" + suppressed.length);
      for (Throwable item : suppressed) {
        System.out.println("SUPPRESSED=" + item.getClass().getName());
      }
    }
  }

  private record RunResult(int exitCode, String output) {}
}
