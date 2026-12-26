package org.linkja.matching.Decrypt;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.linkja.core.EncryptedHashFileMetadata;
import org.linkja.crypto.Library;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the signature-mismatch refusal and wrong-key messages of the decrypt command.
 * Each hash file here uses invented data and needs the public build of linkja-crypto.
 */
class DecryptSignatureCheckTest {
  private static final String PREFIX = "invented-";
  private static final String SUFFIX = ".enc";
  private static final String VALID_BLOCK = "0123456789abcdef".repeat(4);
  private static final byte[] VALID_DATA = VALID_BLOCK.repeat(4).getBytes(StandardCharsets.US_ASCII);
  private static final KeyPair OTHER_KEY_PAIR = newKeyPair();

  @TempDir
  Path project;
  private Path input;
  private File publicKey;
  private File privateKey;

  @BeforeEach
  void makeProject() throws Exception {
    input = Files.createDirectories(project.resolve("data").resolve("input"));
    publicKey = writePem("public.key", "PUBLIC KEY", DecryptFilesTest.KEY_PAIR.getPublic().getEncoded());
    privateKey = writePem("private.key", "PRIVATE KEY", DecryptFilesTest.KEY_PAIR.getPrivate().getEncoded());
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
  void differentSignaturesNameEachOlderCsvFile() throws Exception {
    writeHashFile("site-a", "sig-a");
    RunResult firstRun = runDecrypt(privateKey);
    assertEquals(0, firstRun.exitCode, firstRun.output);
    Path olderCsvA = input.resolve(PREFIX + "site-a.csv");
    String olderCsvAContent = Files.readString(olderCsvA);

    writeHashFile("site-b", "sig-b");
    writeHashFile("site-c", "sig-b");
    Path olderCsvC = input.resolve(PREFIX + "site-c.csv");
    Files.writeString(olderCsvC, "rows of an older run\n");

    RunResult result = runDecrypt(privateKey);

    assertNotEquals(0, result.exitCode, result.output);
    assertFalse(result.output.contains("\tat "), result.output);
    assertTrue(result.output.contains("different library secrets"), result.output);
    assertTrue(
      result.output.contains("An older CSV file is there, and this run did not change it: " + olderCsvA.toAbsolutePath()),
      result.output);
    assertTrue(
      result.output.contains("An older CSV file is there, and this run did not change it: " + olderCsvC.toAbsolutePath()),
      result.output);
    assertFalse(result.output.contains(PREFIX + "site-b.csv"), result.output);
    assertEquals(olderCsvAContent, Files.readString(olderCsvA));
    assertEquals("rows of an older run\n", Files.readString(olderCsvC));
    assertEquals(
      List.of(
        PREFIX + "site-a.csv", PREFIX + "site-a.enc", PREFIX + "site-b.enc",
        PREFIX + "site-c.csv", PREFIX + "site-c.enc"),
      inputFileNames());
  }

  @Test
  void wrongPrivateKeyGivesAClearMessage() throws Exception {
    writeHashFile("site-a", Library.getLibrarySignature());
    File otherPrivateKey = writePem("other-private.key", "PRIVATE KEY", OTHER_KEY_PAIR.getPrivate().getEncoded());

    RunResult result = runDecrypt(otherPrivateKey);

    assertNotEquals(0, result.exitCode, result.output);
    assertFalse(result.output.contains("\tat "), result.output);
    assertTrue(result.output.contains(PREFIX + "site-a.enc"), result.output);
    assertTrue(result.output.contains("the private key does not fit the file"), result.output);
    assertTrue(result.output.contains("header is damaged"), result.output);
    assertFalse(result.output.contains("decryptResult"), result.output);
    assertEquals(List.of(PREFIX + "site-a.enc"), inputFileNames());
  }

  private File writeHashFile(String name, String signature) throws Exception {
    File file = input.resolve(PREFIX + name + SUFFIX).toFile();
    EncryptedHashFileMetadata metadata = new EncryptedHashFileMetadata(
      "site1", "project1", 2, 2, Library.generateKey(32), signature);
    try (BufferedOutputStream stream = new BufferedOutputStream(Files.newOutputStream(file.toPath()))) {
      metadata.write(stream, publicKey);
      stream.write(VALID_DATA);
    }
    return file;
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
  private RunResult runDecrypt(File keyFile) throws Exception {
    Process process = new ProcessBuilder(
      Path.of(System.getProperty("java.home"), "bin", "java").toString(),
      "--enable-native-access=ALL-UNNAMED",
      "-Djava.library.path=" + System.getProperty("java.library.path"),
      "-cp", System.getProperty("java.class.path"),
      DecryptFilesRunner.class.getName(),
      "--directory", project.toString(), "--prefix", PREFIX, "--suffix", SUFFIX, "--decryptionKey", keyFile.getName())
      .redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    return new RunResult(process.waitFor(), output);
  }

  private record RunResult(int exitCode, String output) {}
}
