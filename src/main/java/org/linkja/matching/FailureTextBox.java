package org.linkja.matching;

import javafx.scene.control.TextArea;

/**
 * Makes the failure text box for the matching window, with line wrap on so long
 * error messages stay inside the box width.
 */
final class FailureTextBox {

	private static final int PREF_COLUMNS = 60;
	private static final int PREF_ROWS = 3;

	private FailureTextBox() {
	}

	/**
	 * Makes an empty failure {@link TextArea} with 60 columns, 3 rows, and line
	 * wrap on.
	 */
	static TextArea create() {
		TextArea box = new TextArea("");
		box.setPrefColumnCount(PREF_COLUMNS);
		box.setPrefRowCount(PREF_ROWS);
		box.setWrapText(true);
		return box;
	}
}
