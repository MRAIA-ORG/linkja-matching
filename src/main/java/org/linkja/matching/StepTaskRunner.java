package org.linkja.matching;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;

import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;

/**
 * Starts one window step on its own thread, disables the step buttons while it
 * runs, and enables them again on the JavaFX thread when it ends. When the step
 * fails, it writes why into the exception box.
 */
final class StepTaskRunner {

	private StepTaskRunner() {
	}

	static void start(String stepName, Task<Void> task, TextArea message, TextArea exception, Label runStatus,
			Button... buttons) {
		setButtonsDisabled(true, buttons);
		task.setOnSucceeded(event -> setButtonsDisabled(false, buttons));
		task.setOnFailed(event -> {
			setButtonsDisabled(false, buttons);
			exception.setText(failureText(stepName, task.getException(), GlobalMatchSqlite.logFilePath()));
		});
		task.setOnCancelled(event -> setButtonsDisabled(false, buttons));
		message.textProperty().bind(task.messageProperty());	// bind message area for communication
		runStatus.textProperty().bind(task.stateProperty().asString());	// bind runStatus label for communication
		new Thread(task).start();
	}

	/**
	 * The text for a failed step: the reason, and then the log file. A database
	 * error and an unexpected error can quote stored values, so their own text is
	 * not shown.
	 */
	static String failureText(String stepName, Throwable failure, Path logFile) {
		String reason;
		if (!(failure instanceof StepFailedException)) {
			reason = "The " + stepName + " step stopped with an unexpected error: " + failure.getClass().getSimpleName();
		} else if (failure.getCause() instanceof SQLException) {
			reason = "The " + stepName + " step failed with a database error.";
		} else {
			reason = failure.getMessage();
		}
		return reason + "\n" + (Files.exists(logFile) ? "Log file: " + logFile : "No log file was written.");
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
