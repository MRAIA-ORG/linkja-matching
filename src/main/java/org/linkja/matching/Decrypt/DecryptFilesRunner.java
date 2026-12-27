package org.linkja.matching.Decrypt;

import org.linkja.core.LinkjaException;

import java.io.*;
import java.nio.file.FileSystems;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class DecryptFilesRunner {
  private static final String PROGRAM_NAME = "Linkja Matching - Decrypt Utility";
  private static final String PROGRAM_VERSION = "v1.3";

  public static void main(String[] args) {
    System.out.println(String.format("%s %s", PROGRAM_NAME, PROGRAM_VERSION));

    String dataFileDirectory = "";
    String encryptedFilePrefix = "";
    String encryptedFileSuffix = "";
    String decryptionKeyName = "";

    try {
      for (int param = 0; param < args.length; ++param) {
        if (args[param].equalsIgnoreCase("--directory") && args.length > param + 1) {
          param++;
          dataFileDirectory = args[param];
        } else if (args[param].equalsIgnoreCase("--prefix") && args.length > param + 1) {
          param++;
          encryptedFilePrefix = args[param];
        } else if (args[param].equalsIgnoreCase("--suffix") && args.length > param + 1) {
          param++;
          encryptedFileSuffix = args[param];
          if (!encryptedFileSuffix.startsWith(".")) {
            encryptedFileSuffix = "." + encryptedFileSuffix;
          }
        } else if (args[param].equalsIgnoreCase("--decryptionKey") && args.length > param + 1) {
          param++;
          decryptionKeyName = args[param];
        }
      }
    } catch (Exception e) {
      printUsage();
      System.exit(-1);
    }

    boolean invalidParameters = false;
    if (dataFileDirectory.equals("")) {
      System.out.println("You must specify a data file directory with --directory (e.g., --directory /Users/linkja/data)");
      invalidParameters = true;
    }
    if (encryptedFilePrefix.equals("")) {
      System.out.println("You must specify a prefix for the encrypted files with --prefix (e.g., --prefix TestProject-)");
      invalidParameters = true;
    }
    if (encryptedFileSuffix.equals("")) {
      System.out.println("You must specify a suffix for the encrypted files with --suffix (e.g., --suffix enc)");
      invalidParameters = true;
    }
    if (decryptionKeyName.equals("")) {
      System.out.println("You must specify a path to your private RSA key with --decryptionKey (e.g., --decryptionKey test-project-priv.key)");
      invalidParameters = true;
    }

    if (invalidParameters) {
      printUsage();
      System.exit(-1);
    }

    File projectDirectory = FileSystems.getDefault().getPath(dataFileDirectory).normalize().toAbsolutePath().toFile();
    String finalEncryptedFilePrefix = encryptedFilePrefix;
    String finalEncryptedFileSuffix = encryptedFileSuffix;
    File inputDirectory = Paths.get(projectDirectory.getAbsolutePath(), "data", "input").toFile();

    File[] fileList = inputDirectory.listFiles(new FilenameFilter() {
      @Override
      public boolean accept(File dir, String name) {
        return name.startsWith(finalEncryptedFilePrefix) && name.endsWith(finalEncryptedFileSuffix);
      }
    });

    if (fileList == null) {
      System.out.println(String.format("Unable to read the input folder %s. Make sure that --directory is the project folder and that it holds data/input.", inputDirectory.getAbsolutePath()));
      System.exit(1);
    }

    Arrays.sort(fileList);
    File privateKeyFile = projectDirectory.toPath().resolve(decryptionKeyName).toFile();
    List<String> failures = new ArrayList<>();
    List<File> readableFiles = new ArrayList<>();
    Map<String, List<String>> signatureGroups = new LinkedHashMap<>();
    SidecarComparison sidecars = new SidecarComparison();

    try {
      for (File file : fileList) {
        try {
          Optional<HashFileSidecarVerifier.Sidecar> sidecar = HashFileSidecarVerifier.verify(file);
          String signature = readSignature(file, privateKeyFile);
          signatureGroups.computeIfAbsent(signature, ignored -> new ArrayList<>()).add(file.getName());
          sidecars.add(file.getName(), sidecar);
          readableFiles.add(file);
        }
        catch (Exception exc) {
          failures.add(formatFailure(file, encryptedFileSuffix, exc.getMessage()));
        }
      }

      if (signatureGroups.size() > 1) {
        printFailures(failures, fileList.length);
        System.out.println("The groups of hash files used different library secrets. This run wrote no CSV file.");
        System.out.println("Each site can compare the signature that linkja-hashing --version prints.");
        printGroups(signatureGroups.values(), readableFiles, encryptedFileSuffix);
        System.exit(1);
      }

      sidecars.warnings().forEach(System.out::println);
      if (sidecars.settingsGroups().size() > 1) {
        printFailures(failures, fileList.length);
        System.out.println("The groups of hash files used different hashing settings or reference lists. This run wrote no CSV file.");
        System.out.println("All sites must run linkja-hashing again with the same version and settings.");
        printGroups(sidecars.settingsGroups(), readableFiles, encryptedFileSuffix);
        System.exit(1);
      }

      for (File file : readableFiles) {
        System.out.printf("Processing %s\r\n", file.getAbsolutePath());
        try {
          DecryptFiles.decrypt(file, privateKeyFile, encryptedFileSuffix);
        }
        catch (Exception exc) {
          // The message starts with the path of the file. We proceed with the next file.
          failures.add(formatFailure(file, encryptedFileSuffix, exc.getMessage()));
        }
      }
    }
    catch (UnsatisfiedLinkError exc) {
      System.out.println("Unable to load the native linkjacrypto library: " + exc.getMessage());
      System.out.println("Run Java with -Djava.library.path=<folder> pointing to the folder that holds the linkjacrypto library.");
      System.exit(1);
    }

    if (!failures.isEmpty()) {
      printFailures(failures, fileList.length);
      System.exit(1);
    }
  }

  private static String readSignature(File file, File privateKeyFile) throws LinkjaException, IOException {
    try (BufferedInputStream inputStream = new BufferedInputStream(new FileInputStream(file))) {
      return DecryptFiles.readMetadata(inputStream, privateKeyFile).getCryptoSignature();
    }
  }

  private static String formatFailure(File file, String encryptedFileSuffix, String message) {
    String prefix = file.getAbsolutePath() + ": ";
    String failure = (message != null && message.startsWith(prefix)) ? message : prefix + message;
    String olderCsv = olderCsvLine(file, encryptedFileSuffix);
    if (olderCsv != null) {
      failure += String.format("%n  %s", olderCsv);
    }
    return failure;
  }

  private static String olderCsvLine(File file, String encryptedFileSuffix) {
    File csvFile = DecryptFiles.csvPath(file, encryptedFileSuffix).toFile();
    if (!csvFile.exists()) {
      return null;
    }
    return String.format("An older CSV file is there, and this run did not change it: %s", csvFile.getAbsolutePath());
  }

  /** Prints one line for each group of file names, and the older CSV files that a stopped run did not change. */
  private static void printGroups(Collection<List<String>> groups, List<File> files, String encryptedFileSuffix) {
    int groupNumber = 1;
    for (List<String> group : groups) {
      System.out.println(String.format("Group %d: %s", groupNumber++, String.join(", ", group)));
    }
    for (File file : files) {
      String olderCsv = olderCsvLine(file, encryptedFileSuffix);
      if (olderCsv != null) {
        System.out.println(olderCsv);
      }
    }
  }

  private static void printFailures(List<String> failures, int totalFiles) {
    if (failures.isEmpty()) {
      return;
    }
    System.out.println(String.format("Decryption failed for %d of %d files. This run wrote no CSV file for these files:", failures.size(), totalFiles));
    for (String failure : failures) {
      System.out.println(failure);
    }
  }

  private static void printUsage() {
    System.out.println("Valid parameters: --directory, --prefix, --suffix, --decryptionKey");
  }
}
