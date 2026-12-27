package org.linkja.matching;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

/**
 * The name of a report file. The site ID is a part of the name, so an unsafe site ID can put the report in a
 * different folder. Call {@link #isUnsafe} before you make a path or a message from an ID.
 */
public final class ReportFileName {
  /** The one message for a refused site ID. It does not give the site ID. */
  static final String REFUSED = "report step failed: the site ID holds a /, a \\, a .. or a control character,"
      + " which a report name cannot hold.";

  private ReportFileName() {
  }

  /**
   * True for an ID with a path separator of any operating system, a "..", or a control character. It reads only
   * the text, because a path with a NUL character is an error that shows the full path. A missing ID gives false.
   */
  public static boolean isUnsafe(String id) {
    return id != null && (id.contains("/") || id.contains("\\") || id.contains("..")
        || id.chars().anyMatch(Character::isISOControl));
  }

  static String of(String site, String timestamp) {
    return "report1-" + site + "-" + timestamp + ".txt";
  }

  /** True when the file is in the folder, and not in a folder above or below it. The folder can be ".". */
  static boolean isDirectlyIn(String folder, String file) {
    try {
      Path parent = Path.of(file).toAbsolutePath().normalize().getParent();
      return Path.of(folder).toAbsolutePath().normalize().equals(parent);
    } catch (InvalidPathException notAPath) { // e.g. a NUL character
      return false;
    }
  }

  /** Deletes the unfinished report, if there is one. A failed delete does not hide the first failure. */
  static void deleteUnfinished(Path unfinished, Exception failure) {
    if (unfinished == null) {
      return;
    }
    try {
      Files.deleteIfExists(unfinished);
    } catch (IOException deleteError) {
      failure.addSuppressed(deleteError);
    }
  }
}
