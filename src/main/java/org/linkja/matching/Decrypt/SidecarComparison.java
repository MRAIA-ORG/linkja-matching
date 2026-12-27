package org.linkja.matching.Decrypt;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Compares the .meta values of the hash files of one run. Different settings give different hash values for the same
 * patient, so the run must stop. Different program versions can still give the same hash values, so they give a
 * warning only: old and new versions must be able to join one project.
 */
final class SidecarComparison {
  private final Map<String, List<String>> filesBySettings = new LinkedHashMap<>();
  private final Map<String, List<String>> filesByVersion = new LinkedHashMap<>();
  private final List<String> filesWithoutSidecar = new ArrayList<>();

  void add(String fileName, Optional<HashFileSidecarVerifier.Sidecar> sidecar) {
    if (sidecar.isEmpty()) {
      filesWithoutSidecar.add(fileName);
      return;
    }
    filesBySettings.computeIfAbsent(sidecar.get().settingsListsSha256(), ignored -> new ArrayList<>()).add(fileName);
    filesByVersion.computeIfAbsent(sidecar.get().toolVersion(), ignored -> new ArrayList<>()).add(fileName);
  }

  /** The file names, in one group for each different settings value. More than one group must stop the run. */
  Collection<List<String>> settingsGroups() {
    return filesBySettings.values();
  }

  /** The lines that do not stop the run. There are none when no file has a .meta file. */
  List<String> warnings() {
    List<String> lines = new ArrayList<>();
    if (filesByVersion.size() > 1) {
      lines.add("Warning: different versions of linkja-hashing made these files. Make sure that they use the same hash rules.");
      filesByVersion.forEach((version, files) ->
        lines.add(String.format("Version %s: %s", version, String.join(", ", files))));
    }
    if (!filesWithoutSidecar.isEmpty() && !filesBySettings.isEmpty()) {
      lines.add("Warning: these files have no .meta file, so this run did not check their checksum, settings or version: "
        + String.join(", ", filesWithoutSidecar));
    }
    return lines;
  }
}
