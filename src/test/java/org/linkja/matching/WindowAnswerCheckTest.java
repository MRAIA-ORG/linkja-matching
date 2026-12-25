package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests the window answer checks in {@link GlobalMatchTasks} without starting JavaFX.
 */
class WindowAnswerCheckTest {

	@ParameterizedTest
	@ValueSource(strings = { "abc", "", "   ", "-5", "2147483648", "+5" })
	void parseGlobalIdSeedRejectsInvalidAnswersAndNamesThem(String answer) {
		IllegalArgumentException error = assertThrows(
				IllegalArgumentException.class,
				() -> GlobalMatchTasks.parseGlobalIdSeed(answer));
		if (answer.isBlank()) {
			assertTrue(error.getMessage().contains("empty"), error.getMessage());
		}
		assertTrue(error.getMessage().contains(answer), error.getMessage());
	}

	@Test
	void parseGlobalIdSeedAcceptsValidWholeNumbersAndTrimsSpaces() {
		assertEquals(0, GlobalMatchTasks.parseGlobalIdSeed("0"));
		assertEquals(500, GlobalMatchTasks.parseGlobalIdSeed(" 500 "));
		assertEquals(500, GlobalMatchTasks.parseGlobalIdSeed("500"));
		assertEquals(Integer.MAX_VALUE, GlobalMatchTasks.parseGlobalIdSeed("2147483647"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "   ", "\u3000", "\u2003 " })
	void parseSiteIdRejectsEmptyAndBlankAnswersAndNamesThem(String answer) {
		IllegalArgumentException error = assertThrows(
				IllegalArgumentException.class,
				() -> GlobalMatchTasks.parseSiteId(answer));
		assertTrue(error.getMessage().contains("empty"), error.getMessage());
		assertTrue(error.getMessage().contains(answer), error.getMessage());
	}

	@Test
	void parseSiteIdAcceptsAllAndTrimmedSiteId() {
		assertEquals("All", GlobalMatchTasks.parseSiteId("All"));
		assertEquals("001", GlobalMatchTasks.parseSiteId(" 001 "));
	}
}
