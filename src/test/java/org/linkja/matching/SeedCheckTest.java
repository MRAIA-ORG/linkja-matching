package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** Checks {@link SeedCheck} with no project folder. {@link MatchCliArgsTest} checks the load seed in a full run. */
class SeedCheckTest {

  @Test
  void aMissingStateGivesNoLoadError() {
    assertNull(SeedCheck.loadError(null, "no-such-seed-file.txt", "|"));
  }
}
