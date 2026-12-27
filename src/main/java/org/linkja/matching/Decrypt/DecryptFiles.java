package org.linkja.matching.Decrypt;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.linkja.core.EncryptedHashFileMetadata;
import org.linkja.core.LinkjaException;
import org.linkja.crypto.Library;
import org.linkja.matching.OwnerOnlyFile;
import org.linkja.matching.ReportFileName;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;

public class DecryptFiles {
  private static final int HASH_BLOCK_SIZE = 64;  // 32 bytes per SHA-256, x2 as byte representation
  // Format v1 uses 11 hash columns. This limit leaves headroom for planned new fields and hash rules while stopping damaged headers.
  static final int MAX_HASH_COLUMNS = 1024;
  // The load step reads each .csv file in the folder. So the rows go to a file with a different ending first.
  private static final String PARTIAL_FILE_SUFFIX = ".part";

  /**
   * Writes the CSV file of one encrypted hash file. The CSV file appears only when the full file is good.
   * Each error message starts with the path of the encrypted file.
   */
  public static void decrypt(File encryptedFile, File privateKeyFile, String encryptedFileSuffix) throws LinkjaException, IOException {
      String printableFilePath = encryptedFile.getAbsolutePath();
      Path csvPath = csvPath(encryptedFile, encryptedFileSuffix);
      Path partialPath = Paths.get(csvPath + PARTIAL_FILE_SUFFIX);
      Throwable primaryFailure = null;
      try {
        OwnerOnlyFile.createOrRestrict(partialPath);
        try (BufferedInputStream inputStream = new BufferedInputStream(new FileInputStream(encryptedFile));
             CSVPrinter csvPrinter = new CSVPrinter(Files.newBufferedWriter(partialPath), CSVFormat.DEFAULT)) {
          writeRows(inputStream, privateKeyFile, csvPrinter);
        }
        Files.move(partialPath, csvPath, StandardCopyOption.REPLACE_EXISTING);
      }
      catch (LinkjaException exc) {
        LinkjaException wrapped = new LinkjaException(String.format("%s: %s", printableFilePath, exc.getMessage()));
        primaryFailure = wrapped;
        throw wrapped;
      }
      catch (IOException | RuntimeException exc) {
        String reason = exc.getMessage();
        String detail = (reason == null || reason.isEmpty())
          ? exc.getClass().getSimpleName()
          : exc.getClass().getSimpleName() + ": " + reason;
        LinkjaException wrapped = new LinkjaException(String.format("%s: %s", printableFilePath, detail));
        primaryFailure = wrapped;
        throw wrapped;
      }
      catch (Error err) {
        primaryFailure = err;
        throw err;
      }
      finally {
        try {
          Files.deleteIfExists(partialPath);
        }
        catch (IOException cleanupError) {
          if (primaryFailure != null) {
            primaryFailure.addSuppressed(cleanupError);
          }
          else {
            throw cleanupError;
          }
        }
      }
  }

  /** The path of the CSV file that decrypt writes for an encrypted file. */
  static Path csvPath(File encryptedFile, String encryptedFileSuffix) {
      Path encryptedPath = encryptedFile.toPath().toAbsolutePath();
      String fileName = encryptedPath.getFileName().toString();
      String csvFileName = fileName.endsWith(encryptedFileSuffix)
        ? fileName.substring(0, fileName.length() - encryptedFileSuffix.length()) + ".csv"
        : fileName + ".csv";
      return encryptedPath.resolveSibling(csvFileName);
  }

  /**
   * Reads the header of an encrypted hash file. With linkja-core 1.1.0, a failed RSA decrypt returns null and
   * causes a NullPointerException inside EncryptedHashFileMetadata.readAndDecryptFromStream.
   */
  static EncryptedHashFileMetadata readMetadata(BufferedInputStream inputStream, File privateKeyFile)
      throws LinkjaException, IOException {
      EncryptedHashFileMetadata metadata;
      try {
        metadata = EncryptedHashFileMetadata.read(inputStream, privateKeyFile);
      }
      catch (NullPointerException exc) {
        if (isRsaDecryptNull(exc)) {
          throw new LinkjaException("the private key does not fit the file, or the file header is damaged");
        }
        throw exc;
      }
      int numHashColumns = metadata.getNumHashColumns();
      if (numHashColumns > MAX_HASH_COLUMNS) {
        throw new LinkjaException(String.format("the header lists %d hash columns, above the limit of %d",
          numHashColumns, MAX_HASH_COLUMNS));
      }
      expectedBlockCount(metadata);
      return metadata;
  }

  static long expectedBlockCount(EncryptedHashFileMetadata metadata) throws LinkjaException {
      try {
        return Math.multiplyExact((long) metadata.getNumHashColumns(), metadata.getNumHashRows());
      }
      catch (ArithmeticException exc) {
        throw new LinkjaException(String.format("the header block count overflows (%d columns x %d rows)",
          metadata.getNumHashColumns(), metadata.getNumHashRows()));
      }
  }

  private static boolean isRsaDecryptNull(NullPointerException exc) {
      StackTraceElement[] trace = exc.getStackTrace();
      return trace.length > 0
        && EncryptedHashFileMetadata.class.getName().equals(trace[0].getClassName())
        && "readAndDecryptFromStream".equals(trace[0].getMethodName());
  }

  private static void writeRows(BufferedInputStream inputStream, File privateKeyFile, CSVPrinter csvPrinter) throws LinkjaException, IOException {
      // Read and validate the file header before streaming the fixed-size hash blocks.
      EncryptedHashFileMetadata metadata = readMetadata(inputStream, privateKeyFile);

      String siteId = metadata.getSiteId().trim();
      String projectId = metadata.getProjectId().trim();
      checkName("site ID", siteId);
      checkName("project ID", projectId);

      csvPrinter.print("siteid");
      csvPrinter.print("projectid");
      csvPrinter.print("PIDHASH");

      int numHashColumns = metadata.getNumHashColumns();
      for (int columnCounter = 1; columnCounter <= (numHashColumns - 1); columnCounter++) {
        csvPrinter.print(String.format("hash%d", columnCounter));
      }
      csvPrinter.println();

      // Note that inputStream will have progressed as we read out the metadata.  At this point we can just read fixed-size
      // blocks from the input stream and begin the decryption process.
      long expectedBlocks = expectedBlockCount(metadata);
      long readBlocks = 0;
      long rowCounter = 1;
      int tokenCounter = 1;
      byte[] data = new byte[HASH_BLOCK_SIZE];
      while (true) {
        int dataSize = inputStream.readNBytes(data, 0, HASH_BLOCK_SIZE);
        if (dataSize == 0) {
          break;
        }
        if (dataSize != HASH_BLOCK_SIZE) {
          throw new LinkjaException(String.format("the file ends with a part of a block (%d of %d bytes after block %d)",
            dataSize, HASH_BLOCK_SIZE, readBlocks));
        }

        if (tokenCounter == 1) {
          csvPrinter.print(siteId);
          csvPrinter.print(projectId);
        }

        readBlocks++;

        if (isEmptyBlock(data, readBlocks)) {
          csvPrinter.print("");
        }
        else {
          csvPrinter.print(Library.revertSecureHash(
            new String(data, StandardCharsets.US_ASCII), metadata.getSessionKey(), Long.toString(rowCounter), Integer.toString(tokenCounter)).toUpperCase());
        }

        tokenCounter++;

        if (readBlocks % numHashColumns == 0) {
          rowCounter++;      // Progress to the next row
          tokenCounter = 1;  // Reset to start over
          csvPrinter.println();
        }
      }

      if (readBlocks != expectedBlocks) {
        throw new LinkjaException(String.format("expected %d data blocks but read %d", expectedBlocks, readBlocks));
      }
  }

  /**
   * The load step splits each line at a comma or a |, and reads one row from each line. So a site ID or project ID
   * cannot hold these characters. The IDs are also parts of file names, so they cannot hold a part of a path. The
   * messages do not give the value.
   */
  private static void checkName(String field, String value) throws LinkjaException {
      if (value.chars().anyMatch(c -> ",|\"\r\n".indexOf(c) >= 0)) {
        throw new LinkjaException(String.format("the %s holds a separator or line break character", field));
      }
      if (ReportFileName.isUnsafe(value)) {
        throw new LinkjaException(String.format("the %s holds a /, a \\, a .. or a control character", field));
      }
  }

  /**
   * A good block is 64 zero bytes (an empty value) or 64 hex characters. The check is here, before the library call,
   * because some releases of the library give an empty value for a bad block and no error.
   *
   * @return true for an empty value, false for a block of hex characters
   */
  private static boolean isEmptyBlock(byte[] block, long blockNumber) throws LinkjaException {
      int zeroBytes = 0;
      int hexCharacters = 0;
      for (byte value : block) {
        if (value == 0x00) {
          zeroBytes++;
        }
        else if (Character.digit(value, 16) >= 0) {
          hexCharacters++;
        }
      }

      if (zeroBytes != block.length && hexCharacters != block.length) {
        throw new LinkjaException(String.format("block %d is not %d hex characters or %d zero bytes",
          blockNumber, block.length, block.length));
      }
      return zeroBytes == block.length;
  }
}
