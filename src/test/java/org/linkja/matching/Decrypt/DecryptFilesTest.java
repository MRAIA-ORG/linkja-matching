package org.linkja.matching.Decrypt;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.linkja.core.EncryptedHashFileMetadata;
import org.linkja.crypto.Library;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Decrypt must refuse a damaged hash file. Each hash file here has two rows of two blocks, with invented values.
 * The tests need the native linkja-crypto library (see native.lib.dir in pom.xml). The public build is enough,
 * because the tests call only revertSecureHash and the RSA functions.
 */
class DecryptFilesTest {
  private static final int BLOCK_SIZE = 64;
  private static final String PREFIX = "invented-";
  private static final String SUFFIX = ".enc";
  private static final String PRIVATE_KEY_NAME = "private.key";
  private static final String VALID_BLOCK = "0123456789abcdef".repeat(4);
  private static final byte[] EMPTY_BLOCK = new byte[BLOCK_SIZE];
  // One key pair for all tests, because a new RSA key pair is slow.
  static final KeyPair KEY_PAIR = newKeyPair();

  @TempDir
  Path project;
  private Path input;
  private File publicKey;
  private File privateKey;

  @BeforeEach
  void makeProject() throws Exception {
    input = Files.createDirectories(project.resolve("data").resolve("input"));
    publicKey = writePem("public.key", "PUBLIC KEY", KEY_PAIR.getPublic().getEncoded());
    privateKey = writePem(PRIVATE_KEY_NAME, "PRIVATE KEY", KEY_PAIR.getPrivate().getEncoded());
  }

  private static KeyPair newKeyPair() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return generator.generateKeyPair();
    }
    catch (NoSuchAlgorithmException exc) {
      throw new IllegalStateException(exc);
    }
  }

  @Test
  void validFileGivesTheFullCsv() throws Exception {
    File file = writeHashFile("good", blocks(VALID_BLOCK, VALID_BLOCK, VALID_BLOCK, EMPTY_BLOCK));

    DecryptFiles.decrypt(file, privateKey, SUFFIX);

    List<String> lines = Files.readAllLines(input.resolve(PREFIX + "good.csv"));
    assertEquals(3, lines.size());
    assertEquals("siteid,projectid,PIDHASH,hash1", lines.get(0));
    assertTrue(lines.get(1).matches("site1,project1,[0-9A-F]{64},[0-9A-F]{64}"), lines.get(1));
    assertTrue(lines.get(2).matches("site1,project1,[0-9A-F]{64},"), lines.get(2));
    assertEquals(List.of(PREFIX + "good.csv", PREFIX + "good.enc"), inputFileNames());
  }

  @Test
  void blockThatIsNotHexIsRefused() throws Exception {
    assertRefusedAtBlock(3, blocks(VALID_BLOCK, VALID_BLOCK, "not hex text, ".repeat(5).substring(0, BLOCK_SIZE), VALID_BLOCK));
  }

  @Test
  void blockWithOneBadSecondCharacterIsRefused() throws Exception {
    assertRefusedAtBlock(2, blocks(VALID_BLOCK, "1g" + VALID_BLOCK.substring(2), VALID_BLOCK, VALID_BLOCK));
  }

  @Test
  void blockWithZeroFirstByteAndOtherDataIsRefused() throws Exception {
    byte[] damaged = VALID_BLOCK.getBytes(StandardCharsets.US_ASCII);
    damaged[0] = 0;
    assertRefusedAtBlock(4, blocks(VALID_BLOCK, VALID_BLOCK, VALID_BLOCK, damaged));
  }

  @Test
  void fileThatEndsWithAPartOfABlockIsRefused() throws Exception {
    byte[] full = blocks(VALID_BLOCK, VALID_BLOCK, VALID_BLOCK, VALID_BLOCK);
    File file = writeHashFile("damaged", Arrays.copyOf(full, full.length - 10));

    Exception error = assertThrows(Exception.class, () -> DecryptFiles.decrypt(file, privateKey, SUFFIX));

    assertTrue(error.getMessage().contains(file.getName()), error.getMessage());
    assertTrue(error.getMessage().contains("part of a block"), error.getMessage());
    assertEquals(List.of(PREFIX + "damaged.enc"), inputFileNames());
  }

  @Test
  void damagedFileDoesNotStopTheOtherFiles() throws Exception {
    writeHashFile("a-damaged", blocks(VALID_BLOCK, "1g" + VALID_BLOCK.substring(2), VALID_BLOCK, VALID_BLOCK));
    writeHashFile("b-good", blocks(VALID_BLOCK, VALID_BLOCK, VALID_BLOCK, VALID_BLOCK));

    RunResult result = runDecrypt(project);

    assertNotEquals(0, result.exitCode, result.output);
    assertTrue(result.output.contains(PREFIX + "a-damaged.enc"), result.output);
    assertTrue(result.output.contains("block 2"), result.output);
    assertNoStackTrace(result.output);
    assertEquals(List.of(PREFIX + "a-damaged.enc", PREFIX + "b-good.csv", PREFIX + "b-good.enc"), inputFileNames());
  }

  @Test
  void runSaysThatItWroteNoCsvAndNamesAnOlderCsv() throws Exception {
    writeHashFile("a-damaged", blocks(VALID_BLOCK, "1g" + VALID_BLOCK.substring(2), VALID_BLOCK, VALID_BLOCK));
    Path olderCsv = input.resolve(PREFIX + "a-damaged.csv");
    Files.writeString(olderCsv, "rows of an older run\n");

    RunResult result = runDecrypt(project);

    assertNotEquals(0, result.exitCode, result.output);
    assertTrue(result.output.contains("This run wrote no CSV file"), result.output);
    assertTrue(result.output.contains("older CSV file"), result.output);
    assertTrue(result.output.contains(PREFIX + "a-damaged.csv"), result.output);
    assertEquals("rows of an older run\n", Files.readString(olderCsv));
  }

  @Test
  void missingInputFolderGivesAMessageAndNoStackTrace() throws Exception {
    Path empty = Files.createDirectory(project.resolve("no-input-here"));

    RunResult result = runDecrypt(empty);

    assertNotEquals(0, result.exitCode, result.output);
    assertTrue(result.output.contains(empty.resolve("data").resolve("input").toString()), result.output);
    assertNoStackTrace(result.output);
  }

  @Test
  void differentSignaturesStopBeforeWritingAnyCsv() throws Exception {
    writeHashFile("site-a", blocks(VALID_BLOCK, VALID_BLOCK, VALID_BLOCK, VALID_BLOCK), "sig-a");
    writeHashFile("site-b", blocks(VALID_BLOCK, VALID_BLOCK, VALID_BLOCK, VALID_BLOCK), "sig-b");
    writeHashFile("site-c", blocks(VALID_BLOCK, VALID_BLOCK, VALID_BLOCK, VALID_BLOCK), "sig-a");

    RunResult result = runDecrypt(project);

    assertNotEquals(0, result.exitCode, result.output);
    assertNoStackTrace(result.output);
    assertEquals(
      List.of(PREFIX + "site-a.enc", PREFIX + "site-b.enc", PREFIX + "site-c.enc"),
      inputFileNames());
    assertEquals(
      List.of(
        "Group 1: " + PREFIX + "site-a.enc, " + PREFIX + "site-c.enc",
        "Group 2: " + PREFIX + "site-b.enc"),
      groupLines(result.output),
      result.output);
    assertTrue(result.output.contains("different library secrets"), result.output);
    assertTrue(result.output.contains("linkja-hashing --version"), result.output);
    assertFalse(result.output.contains("sig-a"), result.output);
    assertFalse(result.output.contains("sig-b"), result.output);
  }

  @Test
  void equalSignaturesGiveSameCsvAsDecryptFiles() throws Exception {
    File fileA = writeHashFile("site-a", blocks(VALID_BLOCK, VALID_BLOCK, VALID_BLOCK, EMPTY_BLOCK), "sig-a");
    File fileB = writeHashFile("site-b", blocks(VALID_BLOCK, EMPTY_BLOCK, VALID_BLOCK, VALID_BLOCK), "sig-a");

    DecryptFiles.decrypt(fileA, privateKey, SUFFIX);
    DecryptFiles.decrypt(fileB, privateKey, SUFFIX);
    Path csvA = input.resolve(PREFIX + "site-a.csv");
    Path csvB = input.resolve(PREFIX + "site-b.csv");
    String expectedA = Files.readString(csvA);
    String expectedB = Files.readString(csvB);
    Files.delete(csvA);
    Files.delete(csvB);

    RunResult result = runDecrypt(project);

    assertEquals(0, result.exitCode, result.output);
    assertEquals(expectedA, Files.readString(csvA));
    assertEquals(expectedB, Files.readString(csvB));
  }

  @Test
  void unreadableHeaderDoesNotStopSignatureCheck() throws Exception {
    Files.writeString(input.resolve(PREFIX + "a-unreadable" + SUFFIX), "not a hash file");
    writeHashFile("b-site", blocks(VALID_BLOCK, VALID_BLOCK, VALID_BLOCK, VALID_BLOCK), "sig-a");
    writeHashFile("c-site", blocks(VALID_BLOCK, VALID_BLOCK, VALID_BLOCK, VALID_BLOCK), "sig-b");

    RunResult result = runDecrypt(project);

    assertNotEquals(0, result.exitCode, result.output);
    assertNoStackTrace(result.output);
    assertEquals(
      List.of(PREFIX + "a-unreadable.enc", PREFIX + "b-site.enc", PREFIX + "c-site.enc"),
      inputFileNames());
    assertTrue(result.output.contains(PREFIX + "a-unreadable.enc"), result.output);
    assertEquals(
      List.of(
        "Group 1: " + PREFIX + "b-site.enc",
        "Group 2: " + PREFIX + "c-site.enc"),
      groupLines(result.output),
      result.output);
    assertFalse(result.output.contains("sig-a"), result.output);
    assertFalse(result.output.contains("sig-b"), result.output);
  }

  @ParameterizedTest
  @MethodSource("namesWithASeparator")
  void decryptStopsAtASeparatorInASiteOrProjectName(String field, String separator) throws Exception {
    String name = "na" + separator + "me";
    File file = writeHashFile("damaged", field.equals("site ID") ? name : "site1",
      field.equals("project ID") ? name : "project1");

    Exception error = assertThrows(Exception.class, () -> DecryptFiles.decrypt(file, privateKey, SUFFIX));

    assertTrue(error.getMessage().contains(file.getName()), error.getMessage());
    assertTrue(error.getMessage().contains(field), error.getMessage());
    assertFalse(error.getMessage().contains(name), error.getMessage());
    assertEquals(List.of(PREFIX + "damaged.enc"), inputFileNames());
  }

  private static Stream<Arguments> namesWithASeparator() {
    return Stream.of("site ID", "project ID").flatMap(field -> Stream.of(",", "|", "\"", "\r", "\n",
      "/", "\\", "..", "\t", "\0").map(separator -> Arguments.of(field, separator)));
  }

  @Test
  void anApostropheInASiteOrProjectNameIsAccepted() throws Exception {
    File file = writeHashFile("good", "o'site", "o'project");

    DecryptFiles.decrypt(file, privateKey, SUFFIX);

    String line = Files.readAllLines(input.resolve(PREFIX + "good.csv")).get(1);
    assertTrue(line.startsWith("o'site,o'project,"), line);
  }

  private void assertRefusedAtBlock(int blockNumber, byte[] data) throws Exception {
    File file = writeHashFile("damaged", data);

    Exception error = assertThrows(Exception.class, () -> DecryptFiles.decrypt(file, privateKey, SUFFIX));

    assertTrue(error.getMessage().contains(file.getName()), error.getMessage());
    assertTrue(error.getMessage().contains("block " + blockNumber), error.getMessage());
    assertEquals(List.of(PREFIX + "damaged.enc"), inputFileNames());
  }

  private static void assertNoStackTrace(String output) {
    assertFalse(output.contains("\tat "), output);
  }

  private static List<String> groupLines(String output) {
    return output.lines().filter(line -> line.startsWith("Group ")).collect(Collectors.toList());
  }

  /** Joins blocks. A String is a block of hex text, a byte[] is a block as it is. */
  private static byte[] blocks(Object... parts) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (Object part : parts) {
      out.write(part instanceof byte[] ? (byte[]) part : ((String) part).getBytes(StandardCharsets.US_ASCII));
    }
    return out.toByteArray();
  }

  private File writeHashFile(String name, byte[] data) throws Exception {
    return writeHashFile(name, data, Library.getLibrarySignature());
  }

  private File writeHashFile(String name, byte[] data, String signature) throws Exception {
    return writeHashFile(name, "site1", "project1", data, signature);
  }

  private File writeHashFile(String name, String siteId, String projectId, byte[] data, String signature)
      throws Exception {
    File file = input.resolve(PREFIX + name + SUFFIX).toFile();
    EncryptedHashFileMetadata metadata = new EncryptedHashFileMetadata(
      siteId, projectId, 2, 2, Library.generateKey(32), signature);
    try (BufferedOutputStream stream = new BufferedOutputStream(Files.newOutputStream(file.toPath()))) {
      metadata.write(stream, publicKey);
      stream.write(data);
    }
    return file;
  }

  private File writeHashFile(String name, String siteId, String projectId) throws Exception {
    return writeHashFile(name, siteId, projectId, blocks(VALID_BLOCK, VALID_BLOCK, VALID_BLOCK, VALID_BLOCK),
      Library.getLibrarySignature());
  }

  private File writePem(String name, String type, byte[] der) throws IOException {
    String body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der);
    Path path = project.resolve(name);
    Files.writeString(path, "-----BEGIN " + type + "-----\n" + body + "\n-----END " + type + "-----\n");
    return path.toFile();
  }

  private List<String> inputFileNames() throws IOException {
    try (Stream<Path> files = Files.list(input)) {
      return files.map(path -> path.getFileName().toString()).sorted().collect(Collectors.toList());
    }
  }

  /** Runs the decrypt program in its own JVM, so the test sees the exit code. */
  private RunResult runDecrypt(Path directory) throws Exception {
    Files.copy(privateKey.toPath(), directory.resolve(PRIVATE_KEY_NAME), StandardCopyOption.REPLACE_EXISTING);
    Process process = new ProcessBuilder(
      Path.of(System.getProperty("java.home"), "bin", "java").toString(),
      "--enable-native-access=ALL-UNNAMED",
      "-Djava.library.path=" + System.getProperty("java.library.path"),
      "-cp", System.getProperty("java.class.path"),
      DecryptFilesRunner.class.getName(),
      "--directory", directory.toString(), "--prefix", PREFIX, "--suffix", SUFFIX, "--decryptionKey", PRIVATE_KEY_NAME)
      .redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    return new RunResult(process.waitFor(), output);
  }

  private record RunResult(int exitCode, String output) {}
}
