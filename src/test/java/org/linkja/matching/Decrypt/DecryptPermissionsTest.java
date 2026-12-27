package org.linkja.matching.Decrypt;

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
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Checks that a decrypted CSV file is open to its owner only. */
class DecryptPermissionsTest {
  private static final String SUFFIX = ".enc";
  private static final String OWNER_ONLY = "rw-------";
  private static final String OPEN_TO_ALL = "rw-r--r--";
  private static final String VALID_BLOCK = "0123456789abcdef".repeat(4);
  private static final int COLUMNS = 2;

  @TempDir
  Path folder;

  @Test
  void aDecryptedFileIsOwnerOnlyAlsoAfterAnOlderPartFile() throws Exception {
    assumeTrue(folder.getFileSystem().supportedFileAttributeViews().contains("posix"), "no posix view");
    File publicKey = writePem("public.key", "PUBLIC KEY", DecryptFilesTest.KEY_PAIR.getPublic().getEncoded());
    File privateKey = writePem("private.key", "PRIVATE KEY", DecryptFilesTest.KEY_PAIR.getPrivate().getEncoded());
    File first = writeHashFile("invented-first", publicKey);
    File second = writeHashFile("invented-second", publicKey);
    Path olderPart = Files.writeString(folder.resolve("invented-second.csv.part"), "older row\n");
    Files.setPosixFilePermissions(olderPart, PosixFilePermissions.fromString(OPEN_TO_ALL));

    DecryptFiles.decrypt(first, privateKey, SUFFIX);
    DecryptFiles.decrypt(second, privateKey, SUFFIX);

    assertAll(
      () -> assertEquals(OWNER_ONLY, mode(folder.resolve("invented-first.csv"))),
      () -> assertEquals(OWNER_ONLY, mode(folder.resolve("invented-second.csv"))),
      () -> assertEquals(2, Files.readAllLines(folder.resolve("invented-second.csv")).size()),
      () -> assertFalse(Files.exists(olderPart)));
  }

  private File writeHashFile(String name, File publicKey) throws Exception {
    Path file = folder.resolve(name + SUFFIX);
    EncryptedHashFileMetadata metadata = new EncryptedHashFileMetadata(
      "site1", "project1", COLUMNS, 1, Library.generateKey(32), Library.getLibrarySignature());
    try (BufferedOutputStream stream = new BufferedOutputStream(Files.newOutputStream(file))) {
      metadata.write(stream, publicKey);
      stream.write(VALID_BLOCK.repeat(COLUMNS).getBytes(StandardCharsets.US_ASCII));
    }
    return file.toFile();
  }

  private File writePem(String name, String type, byte[] der) throws IOException {
    String body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der);
    Path path = folder.resolve(name);
    Files.writeString(path, "-----BEGIN " + type + "-----\n" + body + "\n-----END " + type + "-----\n");
    return path.toFile();
  }

  private static String mode(Path file) throws IOException {
    return PosixFilePermissions.toString(Files.getPosixFilePermissions(file));
  }
}
