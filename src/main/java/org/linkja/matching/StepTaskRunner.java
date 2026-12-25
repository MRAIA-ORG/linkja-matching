package org.linkja.matching;

import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;

/**
 * Starts one window step on its own thread, disables the step buttons while it
 * runs, and enables them again on the JavaFX thread when it ends.
 */
final class StepTaskRunner {

	private StepTaskRunner() {
	}

	static void start(Task<Void> task, TextArea message, Label runStatus, Button... buttons) {
		setButtonsDisabled(true, buttons);
		task.setOnSucceeded(event -> setButtonsDisabled(false, buttons));
		task.setOnFailed(event -> setButtonsDisabled(false, buttons));
		task.setOnCancelled(event -> setButtonsDisabled(false, buttons));
		message.textProperty().bind(task.messageProperty());	// bind message area for communication
		runStatus.textProperty().bind(task.stateProperty().asString());	// bind runStatus label for communication
		new Thread(task).start();
	}

	private static void setButtonsDisabled(boolean disabled, Button... buttons) {
		if (Platform.isFxApplicationThread()) {
			for (Button button : buttons) {
				button.setDisable(disabled);
			}
		} else {
			Platform.runLater(() -> setButtonsDisabled(disabled, buttons));
		}
	}
}
