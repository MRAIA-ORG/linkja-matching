package org.linkja.matching;

import java.io.BufferedWriter;
import java.io.FileWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashSet;
import java.util.Set;

/**
 * Makes files that only the user who runs the program can read and write. The files hold patient hash values.
 * Call it before you write data, so that no other user can read the data at any time. A file system with no
 * posix view, e.g. on Windows, has no such permissions. The files are then made as usual.
 */
public final class OwnerOnlyFile {
  private static final Set<PosixFilePermission> OWNER_ONLY =
      Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
  // A copy gets the name of the target only when it is complete.
  private static final String UNFINISHED_SUFFIX = ".part";

  private OwnerOnlyFile() {
  }

  /**
   * Makes an empty owner-only file, or removes the access of other users from a file that is there. It never
   * adds a permission, so a read-only file stays read-only. A symbolic link to a missing file is an error,
   * because the next writer would make that file with open permissions.
   */
  public static void createOrRestrict(Path file) throws IOException {
    try {
      create(file);
    } catch (FileAlreadyExistsException alreadyThere) {
      restrict(file);
    }
  }

  /** Adds one line at the end of an owner-only file. */
  static void appendLine(Path file, String line) throws IOException {
    createOrRestrict(file);
    try (PrintWriter out = new PrintWriter(new BufferedWriter(new FileWriter(file.toFile(), true)))) {
      out.println(line);
      if (out.checkError()) { // PrintWriter keeps its errors to itself
        throw new IOException("the line was not written to " + file);
      }
    }
  }

  /**
   * Copies a file to an owner-only target, and keeps the modified time. A copy that fails leaves no new file,
   * and an older target stays as it was.
   */
  static void copy(Path source, Path target) throws IOException {
    // The caller deletes the source after the copy, which would remove the only file.
    if (Files.exists(target) && Files.isSameFile(source, target)) {
      throw new IOException("the source and the target are the same file: " + source);
    }
    Files.createDirectories(target.toAbsolutePath().getParent());
    Path unfinished = target.resolveSibling(target.getFileName() + UNFINISHED_SUFFIX);
    Files.deleteIfExists(unfinished); // from a run that stopped
    create(unfinished);
    try {
      // Files.copy to a path would replace the owner-only file with one that has the mode of the source.
      try (OutputStream out = Files.newOutputStream(unfinished, StandardOpenOption.WRITE)) {
        Files.copy(source, out);
      }
      Files.setLastModifiedTime(unfinished, Files.getLastModifiedTime(source));
      Files.move(unfinished, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException | RuntimeException failure) {
      try {
        Files.deleteIfExists(unfinished);
      } catch (IOException deleteError) {
        failure.addSuppressed(deleteError);
      }
      throw failure;
    }
  }

  /** Makes a new file. The mode is set when the file is made, so the file is never open to other users. */
  private static void create(Path file) throws IOException {
    if (hasPosixView(file)) {
      Files.createFile(file, PosixFilePermissions.asFileAttribute(OWNER_ONLY));
    } else {
      Files.createFile(file);
    }
  }

  private static void restrict(Path file) throws IOException {
    if (!Files.exists(file)) { // follows a link
      throw new IOException("the file is a symbolic link to a missing file: " + file);
    }
    if (!Files.isRegularFile(file) || !hasPosixView(file)) {
      return;
    }
    Set<PosixFilePermission> permissions = new HashSet<>(Files.getPosixFilePermissions(file));
    if (permissions.retainAll(OWNER_ONLY)) { // true when it removed a permission
      Files.setPosixFilePermissions(file, permissions);
    }
  }

  private static boolean hasPosixView(Path file) {
    return file.getFileSystem().supportedFileAttributeViews().contains("posix");
  }
}
