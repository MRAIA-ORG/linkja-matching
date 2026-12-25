package org.linkja.matching;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Set;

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
			exception.setText(failureText(stepName, task.getException(), GlobalMatchSqlite.lastWrittenLog()));
		});
		task.setOnCancelled(event -> setButtonsDisabled(false, buttons));
		message.textProperty().bind(task.messageProperty());	// bind message area for communication
		runStatus.textProperty().bind(task.stateProperty().asString());	// bind runStatus label for communication
		new Thread(task).start();
	}

	/**
	 * The text for a failed step: the reason, and then the log file. A database
	 * error and an unexpected error can quote stored values, so their own text is
	 * not shown. The failure and the log file can each be null.
	 */
	static String failureText(String stepName, Throwable failure, Path logFile) {
		String reason = "The " + stepName + " step failed.";
		if (failure instanceof StepFailedException) {
			if (hasDatabaseError(failure)) {
				reason = "The " + stepName + " step failed with a database error.";
			} else if (failure.getMessage() != null && !failure.getMessage().isBlank()) {
				reason = failure.getMessage();
			}
		} else if (failure != null) {
			reason = "The " + stepName + " step stopped with an unexpected error: " + failure.getClass().getSimpleName();
		}
		boolean written = logFile != null && Files.exists(logFile);
		return reason + "\n" + (written ? "Log file: " + logFile : "No log file was written.");
	}

	/**
	 * True when a database error is the failure itself, or one of its causes or
	 * suppressed errors at any depth. Each error is read one time, so a loop ends.
	 */
	private static boolean hasDatabaseError(Throwable root) {
		Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
		Deque<Throwable> toRead = new ArrayDeque<>();
		toRead.add(root);
		while (!toRead.isEmpty()) {
			Throwable next = toRead.remove();
			if (!visited.add(next)) {
				continue;
			}
			if (next instanceof SQLException) {
				return true;
			}
			if (next.getCause() != null) {
				toRead.add(next.getCause());
			}
			Collections.addAll(toRead, next.getSuppressed());
		}
		return false;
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
