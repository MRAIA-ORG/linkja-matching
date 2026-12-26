package org.linkja.matching.Decrypt;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.linkja.core.EncryptedHashFileMetadata;
import org.linkja.core.LinkjaException;
import org.linkja.crypto.Library;
import org.linkja.matching.GlobalMatchSqlite;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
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
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 * Tests the review follow-ups for decrypt: block count checks, read-only folder
 * errors, missing native library handling, zero-row hash files, and suffix
 * replacement at the end of the file name only.
 */
class DecryptFilesFollowUpTest {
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
  void fileWithTooFewFullBlocksIsRefused() throws Exception {
    File file = writeHashFile(input, PREFIX + "too-few" + SUFFIX, 2, 2, blocks(2));

    LinkjaException error = assertThrows(LinkjaException.class, () -> DecryptFiles.decrypt(file, privateKey, SUFFIX));

    assertTrue(error.getMessage().contains(file.getName()), error.getMessage());
    assertTrue(error.getMessage().contains("expected 4 data blocks but read 2"), error.getMessage());
    assertEquals(List.of(PREFIX + "too-few.enc"), fileNames(input));
  }

  @Test
  void fileWithTooManyFullBlocksIsRefused() throws Exception {
    File file = writeHashFile(input, PREFIX + "too-many" + SUFFIX, 2, 2, blocks(6));

    LinkjaException error = assertThrows(LinkjaException.class, () -> DecryptFiles.decrypt(file, privateKey, SUFFIX));

    assertTrue(error.getMessage().contains(file.getName()), error.getMessage());
    assertTrue(error.getMessage().contains("expected 4 data blocks but read 6"), error.getMessage());
    assertEquals(List.of(PREFIX + "too-many.enc"), fileNames(input));
  }

  @Test
  void readOnlyFolderErrorNamesExceptionType() throws Exception {
    File file = writeHashFile(input, PREFIX + "readonly" + SUFFIX, 2, 2, blocks(4));
    input.toFile().setWritable(false);
    try {
      assumeFalse(Files.isWritable(input), "this user can write every folder");

      LinkjaException error = assertThrows(LinkjaException.class, () -> DecryptFiles.decrypt(file, privateKey, SUFFIX));

      assertTrue(error.getMessage().contains(file.getName()), error.getMessage());
      assertTrue(error.getMessage().contains("AccessDeniedException"), error.getMessage());
      assertTrue(error.getMessage().contains(PREFIX + "readonly.csv.part"), error.getMessage());
    }
    finally {
      input.toFile().setWritable(true);
    }
  }

  @Test
  void missingNativeLibraryStopsAtFirstFailureWithNoStackTrace() throws Exception {
    writeHashFile(input, PREFIX + "site-a" + SUFFIX, 2, 2, blocks(4));
    writeHashFile(input, PREFIX + "site-b" + SUFFIX, 2, 2, blocks(4));
    Path emptyLibraryDir = Files.createDirectory(project.resolve("no-native-lib"));

    RunResult result = runDecrypt(project, emptyLibraryDir);

    assertAll(
      () -> assertNotEquals(0, result.exitCode, result.output),
      () -> assertFalse(result.output.contains("\tat "), result.output),
      () -> assertFalse(result.output.contains("Exception in thread"), result.output),
      () -> assertFalse(result.output.contains("NoClassDefFoundError"), result.output),
      () -> assertFalse(result.output.contains("Could not initialize class"), result.output),
      () -> assertTrue(result.output.contains("linkjacrypto"), result.output),
      () -> assertTrue(result.output.contains("java.library.path"), result.output),
      () -> assertEquals(List.of(PREFIX + "site-a.enc", PREFIX + "site-b.enc"), fileNames(input)));
  }

  @Test
  void zeroRowHashFileWritesHeaderOnlyCsvAndLoadsCleanly() throws Exception {
    File file = writeHashFile(input, PREFIX + "empty" + SUFFIX, 11, 0, new byte[0]);

    DecryptFiles.decrypt(file, privateKey, SUFFIX);

    Path csv = input.resolve(PREFIX + "empty.csv");
    List<String> lines = Files.readAllLines(csv);
    Path processed = setupLoadProject(project);
    RunResult loadResult = runLoad(project);

    assertAll(
      () -> assertEquals(
        List.of("siteid,projectid,PIDHASH,hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10"),
        lines),
      () -> assertEquals(0, loadResult.exitCode, loadResult.output),
      () -> assertFalse(loadResult.output.contains("ArrayIndexOutOfBoundsException"), loadResult.output),
      () -> assertTrue(Files.isRegularFile(processed.resolve(PREFIX + "empty.csv")), loadResult.output));
  }

  @Test
  void dotEncInParentFolderWritesCsvIntoThatFolder() throws Exception {
    Path encProject = project.resolve("study.enc");
    Path encInput = Files.createDirectories(encProject.resolve("data").resolve("input"));
    File file = writeHashFile(encInput, PREFIX + "good" + SUFFIX, 2, 2, blocks(4));

    DecryptFiles.decrypt(file, privateKey, SUFFIX);

    Path csv = encInput.resolve(PREFIX + "good.csv");
    assertTrue(Files.isRegularFile(csv), "expected CSV at " + csv);
    assertEquals(3, Files.readAllLines(csv).size());
    assertEquals(List.of(PREFIX + "good.csv", PREFIX + "good.enc"), fileNames(encInput));
  }

  @Test
  void dotEncTwiceInFileNameReplacesOnlyTheEndingSuffix() throws Exception {
    File file = writeHashFile(input, PREFIX + "part.enc.site" + SUFFIX, 2, 2, blocks(4));

    DecryptFiles.decrypt(file, privateKey, SUFFIX);

    Path csv = input.resolve(PREFIX + "part.enc.site.csv");
    assertTrue(Files.isRegularFile(csv), "expected CSV at " + csv);
    assertEquals(3, Files.readAllLines(csv).size());
    assertEquals(List.of(PREFIX + "part.enc.site.csv", PREFIX + "part.enc.site.enc"), fileNames(input));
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

  private static Path setupLoadProject(Path root) throws Exception {
    Path data = root.resolve("data");
    Path processed = Files.createDirectories(data.resolve("processed"));
    Files.createDirectories(data.resolve("output"));
    Path config = Files.createDirectories(root.resolve("config"));
    Files.write(config.resolve("global-match.properties"), List.of(
      "InputFilesDirectory=%ProjectRoot%/data/input",
      "OutputFilesDirectory=%ProjectRoot%/data/output",
      "ProcessedFilesDirectory=%ProjectRoot%/data/processed",
      "DbDirectory=%ProjectRoot%/data/",
      "DbName=matching.db",
      "InputFileNamePrefix=" + PREFIX,
      "InputFileNameSuffix=.csv",
      "MatchingRules=0"));
    Files.write(config.resolve("global-match-globalId.txt"), List.of("0 | start"));
    String ddl;
    try (InputStream in = DecryptFilesFollowUpTest.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
      ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + data.resolve("matching.db"));
         Statement statement = db.createStatement()) {
      for (String sql : ddl.split(";")) {
        if (sql.trim().toUpperCase().startsWith("CREATE TABLE")) {
          statement.execute(sql);
        }
      }
    }
    return processed;
  }

  private static RunResult runDecrypt(Path directory, Path nativeLibDir) throws Exception {
    Process process = new ProcessBuilder(
      Path.of(System.getProperty("java.home"), "bin", "java").toString(),
      "--enable-native-access=ALL-UNNAMED",
      "-Djava.library.path=" + nativeLibDir.toAbsolutePath(),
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

  private static RunResult runLoad(Path directory) throws Exception {
    Process process = new ProcessBuilder(
      Path.of(System.getProperty("java.home"), "bin", "java").toString(),
      "-cp", System.getProperty("java.class.path"),
      GlobalMatchSqlite.class.getName(),
      "--directory", directory.toString(), "--load")
      .redirectErrorStream(true).start();
    if (!process.waitFor(2, TimeUnit.MINUTES)) {
      process.destroyForcibly();
      throw new IllegalStateException("load did not end");
    }
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    return new RunResult(process.exitValue(), output);
  }

  private record RunResult(int exitCode, String output) {}
}
