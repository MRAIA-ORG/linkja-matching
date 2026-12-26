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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests block count overflow rejection in decrypt headers and relative or
 * absolute --decryptionKey path resolution in DecryptFilesRunner.
 */
class DecryptOverflowAndKeyPathTest {
  private static final String PREFIX = "invented-";
  private static final String SUFFIX = ".enc";
  private static final String PRIVATE_KEY_NAME = "private.key";
  private static final String VALID_BLOCK = "0123456789abcdef".repeat(4);

  @TempDir
  Path tempRoot;
  private Path project;
  private Path input;
  private File publicKey;
  private File privateKey;

  @BeforeEach
  void makeProject() throws Exception {
    project = Files.createDirectories(tempRoot.resolve("project"));
    input = Files.createDirectories(project.resolve("data").resolve("input"));
    publicKey = writePem(project, "public.key", "PUBLIC KEY", DecryptFilesTest.KEY_PAIR.getPublic().getEncoded());
    privateKey = writePem(project, PRIVATE_KEY_NAME, "PRIVATE KEY", DecryptFilesTest.KEY_PAIR.getPrivate().getEncoded());
  }

  @Test
  void headerOverflowWrappingToZeroIsRefused() throws Exception {
    long rows = 1L << 62;
    File file = writeHashFile(input, PREFIX + "overflow-zero" + SUFFIX, 4, rows, new byte[0]);

    LinkjaException error = assertThrows(LinkjaException.class, () -> DecryptFiles.decrypt(file, privateKey, SUFFIX));

    assertAll(
      () -> assertTrue(error.getMessage().contains(file.getName()), error.getMessage()),
      () -> assertTrue(error.getMessage().toLowerCase().contains("overflow"), error.getMessage()),
      () -> assertEquals(List.of(PREFIX + "overflow-zero.enc"), fileNames(input)));
  }

  @Test
  void headerOverflowWrappingToFourIsRefused() throws Exception {
    long rows = (1L << 62) + 1L;
    File file = writeHashFile(input, PREFIX + "overflow-four" + SUFFIX, 4, rows, blocks(4));

    LinkjaException error = assertThrows(LinkjaException.class, () -> DecryptFiles.decrypt(file, privateKey, SUFFIX));

    assertAll(
      () -> assertTrue(error.getMessage().contains(file.getName()), error.getMessage()),
      () -> assertTrue(error.getMessage().toLowerCase().contains("overflow"), error.getMessage()),
      () -> assertEquals(List.of(PREFIX + "overflow-four.enc"), fileNames(input)));
  }

  @Test
  void runnerRejectsOverflowHeaderBeforeTouchingLeftoverPart() throws Exception {
    long rows = 1L << 62;
    writeHashFile(input, PREFIX + "overflow-part" + SUFFIX, 4, rows, new byte[0]);
    Path partial = input.resolve(PREFIX + "overflow-part.csv.part");
    Files.writeString(partial, "leftover\n");

    RunResult result = runDecrypt(project, PRIVATE_KEY_NAME);

    assertAll(
      () -> assertNotEquals(0, result.exitCode, result.output),
      () -> assertFalse(result.output.contains("\tat "), result.output),
      () -> assertTrue(result.output.contains(PREFIX + "overflow-part.enc"), result.output),
      () -> assertTrue(result.output.toLowerCase().contains("overflow"), result.output),
      () -> assertFalse(Files.exists(input.resolve(PREFIX + "overflow-part.csv"))),
      () -> assertTrue(Files.isRegularFile(partial), result.output));
    assertEquals("leftover\n", Files.readString(partial));
  }

  @Test
  void runnerAcceptsAbsoluteDecryptionKeyPathOutsideProjectDirectory() throws Exception {
    Path keyDir = Files.createDirectories(tempRoot.resolve("keys-outside"));
    File outsideKey = writePem(keyDir, "external-private.key", "PRIVATE KEY",
      DecryptFilesTest.KEY_PAIR.getPrivate().getEncoded());
    Files.delete(privateKey.toPath());
    writeHashFile(input, PREFIX + "abs-key" + SUFFIX, 2, 2, blocks(4));

    RunResult result = runDecrypt(project, outsideKey.getAbsolutePath());

    Path csv = input.resolve(PREFIX + "abs-key.csv");
    assertAll(
      () -> assertEquals(0, result.exitCode, result.output),
      () -> assertTrue(Files.isRegularFile(csv), result.output),
      () -> assertEquals(3, Files.readAllLines(csv).size()),
      () -> assertEquals(List.of(PREFIX + "abs-key.csv", PREFIX + "abs-key.enc"), fileNames(input)));
  }

  @Test
  void runnerAcceptsRelativeDecryptionKeyInsideProjectDirectory() throws Exception {
    writeHashFile(input, PREFIX + "rel-key" + SUFFIX, 2, 2, blocks(4));

    RunResult result = runDecrypt(project, PRIVATE_KEY_NAME);

    Path csv = input.resolve(PREFIX + "rel-key.csv");
    assertAll(
      () -> assertEquals(0, result.exitCode, result.output),
      () -> assertTrue(Files.isRegularFile(csv), result.output),
      () -> assertEquals(3, Files.readAllLines(csv).size()),
      () -> assertEquals(List.of(PREFIX + "rel-key.csv", PREFIX + "rel-key.enc"), fileNames(input)));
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

  private static RunResult runDecrypt(Path directory, String decryptionKeyArg) throws Exception {
    Process process = new ProcessBuilder(
      Path.of(System.getProperty("java.home"), "bin", "java").toString(),
      "--enable-native-access=ALL-UNNAMED",
      "-Djava.library.path=" + System.getProperty("java.library.path"),
      "-cp", System.getProperty("java.class.path"),
      DecryptFilesRunner.class.getName(),
      "--directory", directory.toString(),
      "--prefix", PREFIX,
      "--suffix", SUFFIX,
      "--decryptionKey", decryptionKeyArg)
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
