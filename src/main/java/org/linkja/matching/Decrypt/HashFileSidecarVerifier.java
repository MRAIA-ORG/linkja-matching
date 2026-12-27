package org.linkja.matching.Decrypt;

import org.linkja.core.LinkjaException;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * Checks a hash file against the .meta file that linkja-hashing writes next to it. An older hash file has no .meta
 * file, and stays valid. The checksum finds damage only: a person who changes the hash file can also change the
 * .meta file. No message here gives a path or a value from the .meta file.
 */
final class HashFileSidecarVerifier {
  /** The .meta file has the name of the hash file plus this text. */
  private static final String FILE_SUFFIX = ".meta";
  // A good .meta file has less than 2 KB. The limit keeps a wrong file out of memory.
  private static final int MAX_BYTES = 64 * 1024;
  private static final Pattern SIDECAR_VERSION = Pattern.compile("1");
  private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");
  // The run prints this value, so it cannot hold a control character.
  private static final Pattern TOOL_VERSION = Pattern.compile("[0-9A-Za-z._+-]{1,64}");

  /** The values that the run compares between hash files. */
  record Sidecar(String settingsListsSha256, String toolVersion) {}

  private HashFileSidecarVerifier() {
  }

  /**
   * Compares the bytes of a hash file with the checksum in its .meta file. Call it before you read the hash file.
   *
   * @return the values to compare between files, or empty when there is no .meta file
   */
  static Optional<Sidecar> verify(File hashFile) throws LinkjaException, IOException {
    Path sidecarPath = Path.of(hashFile.getPath() + FILE_SUFFIX);
    // A link to a missing file is not "no .meta file", so do not follow links here.
    if (Files.notExists(sidecarPath, LinkOption.NOFOLLOW_LINKS)) {
      return Optional.empty();
    }

    Properties properties = read(sidecarPath);
    value(properties, "sidecar_version", SIDECAR_VERSION);
    String expected = value(properties, "hash_file_sha256", SHA_256);
    Sidecar sidecar = new Sidecar(value(properties, "settings_lists_sha256", SHA_256),
      value(properties, "tool_version", TOOL_VERSION));
    if (!expected.equals(sha256(hashFile))) {
      throw new LinkjaException("the file does not match the checksum in its .meta file, so one of the two is damaged."
        + " Ask the site to send both files again");
    }
    return Optional.of(sidecar);
  }

  private static Properties read(Path sidecarPath) throws LinkjaException {
    // The read of a pipe can wait without end, so check the type before you open the file.
    if (!Files.isRegularFile(sidecarPath)) {
      throw new LinkjaException("the .meta file is not a regular file");
    }
    UniqueKeyProperties properties = new UniqueKeyProperties();
    try (InputStream input = Files.newInputStream(sidecarPath)) {
      byte[] bytes = input.readNBytes(MAX_BYTES + 1);
      if (bytes.length > MAX_BYTES) {
        throw new LinkjaException("the .meta file is too large");
      }
      // A new decoder gives an error for bytes that are not UTF-8. A charset in its place hides them.
      Reader reader = new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8.newDecoder());
      properties.load(reader);
    }
    catch (IOException | IllegalArgumentException exc) {  // e.g. no read permission, not UTF-8, or a bad escape
      // The message of the exception can hold a path, so give its type only.
      throw new LinkjaException(String.format("the .meta file cannot be read (%s)", exc.getClass().getSimpleName()));
    }
    if (properties.sameKeyTwice) {
      throw new LinkjaException("the .meta file has a key more than once");
    }
    return properties;
  }

  /** Properties keeps the last value of a key and gives no error. This class remembers that a key came twice. */
  private static final class UniqueKeyProperties extends Properties {
    private boolean sameKeyTwice;

    @Override
    public synchronized Object put(Object key, Object value) {
      Object earlier = super.put(key, value);
      sameKeyTwice |= earlier != null;
      return earlier;
    }
  }

  private static String value(Properties properties, String key, Pattern pattern) throws LinkjaException {
    String value = properties.getProperty(key);
    if (value == null || !pattern.matcher(value).matches()) {
      throw new LinkjaException(String.format("the .meta file has no %s that this program can use", key));
    }
    return value;
  }

  /** The SHA-256 of all bytes of a file. A hash file can be large, so this does not load it into memory. */
  private static String sha256(File file) throws IOException {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    }
    catch (NoSuchAlgorithmException exc) {
      throw new IllegalStateException("This Java has no SHA-256", exc);  // Every Java platform must have it
    }
    try (InputStream input = new FileInputStream(file);
         OutputStream sink = new DigestOutputStream(OutputStream.nullOutputStream(), digest)) {
      input.transferTo(sink);
    }
    return HexFormat.of().formatHex(digest.digest());
  }
}
