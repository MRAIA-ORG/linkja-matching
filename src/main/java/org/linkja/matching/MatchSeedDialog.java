package org.linkja.matching;

import javafx.scene.control.TextInputDialog;

/**
 * Makes the Match Rules seed dialog for the matching window.
 * The box defaults to 0 so existing projects use the saved seed file.
 */
final class MatchSeedDialog {

	private static final String DEFAULT_SEED = "0";
	private static final String TITLE = "Global Id Selection Dialog";
	private static final String HEADER_TEXT = "Select Global Id seed to use";
	private static final String CONTENT_TEXT =
			"Please enter Global Id seed (0 = use number from seed file).\n"
					+ "If the project has no seed file, enter a number above 0.\n"
					+ "Use a number no lower than the highest Global ID already used:";

	private MatchSeedDialog() {
	}

	/**
	 * Makes the Match Rules seed {@link TextInputDialog} with default 0 and text
	 * for projects with no seed file.
	 */
	static TextInputDialog create() {
		TextInputDialog dialog = new TextInputDialog(DEFAULT_SEED);
		dialog.setTitle(TITLE);
		dialog.setHeaderText(HEADER_TEXT);
		dialog.setContentText(CONTENT_TEXT);
		return dialog;
	}
}
