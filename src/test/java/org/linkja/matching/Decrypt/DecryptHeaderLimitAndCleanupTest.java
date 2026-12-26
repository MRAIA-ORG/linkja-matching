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
 * Tests the header hash column upper limit and read-only folder cleanup when a
 * partial CSV file already exists.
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
    Process process = new ProcessBuilder(
      Path.of(System.getProperty("java.home"), "bin", "java").toString(),
      "--enable-native-access=ALL-UNNAMED",
      "-Djava.library.path=" + System.getProperty("java.library.path"),
      "-cp", System.getProperty("java.class.path"),
      DecryptFilesRunner.class.getName(),
      "--directory", directory.toString(), "--prefix", PREFIX, "--suffix", SUFFIX, "--decryptionKey", PRIVATE_KEY_NAME)
      .redirectErrorStream(true).start();
    if (!process.waitFor(2, TimeUnit.MINUTES)) {
      process.destroyForcibly();
      throw new IllegalStateException("decrypt did not end");
    }
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    return new RunResult(process.exitValue(), output);
  }

  private record RunResult(int exitCode, String output) {}
}
