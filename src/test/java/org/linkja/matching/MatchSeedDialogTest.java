package org.linkja.matching;

import static org.linkja.matching.FxHeadlessTestSupport.require;
import static org.linkja.matching.FxHeadlessTestSupport.runOnFxAndWait;
import static org.linkja.matching.FxHeadlessTestSupport.runProbe;
import static org.linkja.matching.FxHeadlessTestSupport.runWithHeadlessFx;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.stage.Stage;
import javafx.stage.Window;

/**
 * Opens the real {@link GlobalMatchTasks} window with no screen in its own Java
 * process and checks the Match Rules seed dialog default, text, and width.
 */
@Execution(ExecutionMode.CONCURRENT)
class MatchSeedDialogTest {

	@Test
	void matchRulesDialogDefaultsToZeroAndExplainsMissingSeedFile() throws Exception {
		runProbe(Probe.class, "Match seed dialog");
	}

	static final class Probe {

		private static final double MAIN_WINDOW_WIDTH = 975.0;

		public static void main(String[] args) throws Exception {
			runWithHeadlessFx(Probe::verifyDialog);
		}

		private static void verifyDialog() throws Exception {
			runOnFxAndWait(() -> {
				Stage mainStage = new Stage();
				try {
					GlobalMatchTasks app = new GlobalMatchTasks();
					app.start(mainStage);

					Scene scene = mainStage.getScene();
					require(scene != null, "window has no scene");
					Parent root = scene.getRoot();

					TextField rootField = findControlNextToLabel(root, "Project Root: ", TextField.class);
					rootField.setText("/tmp");
					CheckBox ruleZero = findCheckBox(root, "Rule 0");
					ruleZero.setSelected(true);
					Button matchButton = findButton(root, "Match Rules");
					TextArea exceptionBox = findControlNextToLabel(root, "Exception:", TextArea.class);

					AtomicBoolean dialogSeen = new AtomicBoolean(false);
					AtomicBoolean fireFinished = new AtomicBoolean(false);
					AtomicReference<Throwable> dialogFailure = new AtomicReference<>();

					Platform.runLater(() -> inspectOpenDialog(mainStage, dialogSeen, fireFinished, dialogFailure));
					matchButton.fire();
					fireFinished.set(true);

					if (dialogFailure.get() != null) {
						if (dialogFailure.get() instanceof RuntimeException e) {
							throw e;
						}
						if (dialogFailure.get() instanceof Error e) {
							throw e;
						}
						throw new AssertionError(dialogFailure.get());
					}
					require(dialogSeen.get(), "Match Rules dialog did not open");
					require("Match cancelled".equals(exceptionBox.getText()),
							"expected cancelled status in exception box, got: " + exceptionBox.getText());
				} finally {
					mainStage.close();
				}
			});
		}

		private static void inspectOpenDialog(
				Stage mainStage,
				AtomicBoolean dialogSeen,
				AtomicBoolean fireFinished,
				AtomicReference<Throwable> dialogFailure) {
			if (fireFinished.get()) {
				return;
			}
			Stage dialogStage = findShowingDialogStage(mainStage);
			if (dialogStage == null) {
				dialogFailure.set(new AssertionError("could not find open Match Rules dialog window"));
				return;
			}
			dialogSeen.set(true);
			DialogPane dialogPane = null;
			try {
				require("Global Id Selection Dialog".equals(dialogStage.getTitle()),
						"expected dialog title \"Global Id Selection Dialog\", got: " + dialogStage.getTitle());
				Scene dialogScene = dialogStage.getScene();
				require(dialogScene != null && dialogScene.getRoot() instanceof DialogPane,
						"expected DialogPane root in Match Rules dialog");
				dialogPane = (DialogPane) dialogScene.getRoot();
				dialogPane.applyCss();
				dialogPane.layout();

				require("Select Global Id seed to use".equals(dialogPane.getHeaderText()),
						"expected dialog header \"Select Global Id seed to use\", got: " + dialogPane.getHeaderText());

				TextField seedInput = findTextField(dialogPane.getContent());
				require("0".equals(seedInput.getText()),
						"expected default seed \"0\", got: \"" + seedInput.getText() + "\"");

				String contentText = dialogPane.getContentText();
				require(contentText != null, "expected non-null dialog content text");
				String lower = contentText.toLowerCase(Locale.ROOT);
				require(lower.contains("0") && lower.contains("seed file"),
						"expected dialog text to explain 0 uses the seed file, got: " + contentText);
				require(lower.contains("no seed file"),
						"expected dialog text to mention missing seed file, got: " + contentText);
				require(lower.contains("above 0"),
						"expected dialog text to advise a number above 0, got: " + contentText);
				require(lower.contains("no lower than the highest global id already used"),
						"expected dialog text to advise no lower than highest Global ID already used, got: "
								+ contentText);
				require(contentText.contains("\n"),
						"expected line break in dialog content text, got: " + contentText);

				double stageWidth = dialogStage.getWidth();
				double paneWidth = dialogPane.getWidth();
				require(stageWidth > 0 && stageWidth <= MAIN_WINDOW_WIDTH,
						"expected dialog stage width inside " + MAIN_WINDOW_WIDTH + " px, got: " + stageWidth);
				require(paneWidth > 0 && paneWidth <= MAIN_WINDOW_WIDTH,
						"expected dialog pane width inside " + MAIN_WINDOW_WIDTH + " px, got: " + paneWidth);
			} catch (Throwable t) {
				dialogFailure.set(t);
			} finally {
				if (dialogPane != null) {
					Node cancelNode = dialogPane.lookupButton(ButtonType.CANCEL);
					if (cancelNode instanceof Button cancelButton) {
						cancelButton.fire();
					}
				}
				if (dialogStage.isShowing()) {
					dialogStage.close();
				}
			}
		}

		private static Stage findShowingDialogStage(Stage mainStage) {
			for (Window window : Window.getWindows()) {
				if (window != mainStage && window instanceof Stage candidate && candidate.isShowing()) {
					return candidate;
				}
			}
			return null;
		}

		private static <T extends Node> T findControlNextToLabel(Parent root, String labelText, Class<T> type) {
			Deque<Node> queue = new ArrayDeque<>();
			queue.add(root);
			while (!queue.isEmpty()) {
				Node node = queue.remove();
				if (node instanceof GridPane grid) {
					T found = findInGrid(grid, labelText, type);
					if (found != null) {
						return found;
					}
				}
				if (node instanceof Parent parent) {
					queue.addAll(parent.getChildrenUnmodifiable());
				}
			}
			throw new AssertionError("could not find " + type.getSimpleName() + " next to label: " + labelText);
		}

		private static <T extends Node> T findInGrid(GridPane grid, String labelText, Class<T> type) {
			Integer targetRow = null;
			for (Node child : grid.getChildren()) {
				if (child instanceof Label label && labelText.equals(label.getText())) {
					targetRow = rowIndexOf(child);
					break;
				}
			}
			if (targetRow == null) {
				return null;
			}
			for (Node child : grid.getChildren()) {
				if (type.isInstance(child) && Objects.equals(targetRow, rowIndexOf(child))) {
					return type.cast(child);
				}
			}
			return null;
		}

		private static Integer rowIndexOf(Node node) {
			Integer row = GridPane.getRowIndex(node);
			return row == null ? 0 : row;
		}

		private static CheckBox findCheckBox(Parent root, String text) {
			Deque<Node> queue = new ArrayDeque<>();
			queue.add(root);
			while (!queue.isEmpty()) {
				Node node = queue.remove();
				if (node instanceof CheckBox box && text.equals(box.getText())) {
					return box;
				}
				if (node instanceof Parent parent) {
					queue.addAll(parent.getChildrenUnmodifiable());
				}
			}
			throw new AssertionError("could not find CheckBox: " + text);
		}

		private static Button findButton(Parent root, String text) {
			Deque<Node> queue = new ArrayDeque<>();
			queue.add(root);
			while (!queue.isEmpty()) {
				Node node = queue.remove();
				if (node instanceof Button button && text.equals(button.getText())) {
					return button;
				}
				if (node instanceof Parent parent) {
					queue.addAll(parent.getChildrenUnmodifiable());
				}
			}
			throw new AssertionError("could not find Button: " + text);
		}

		private static TextField findTextField(Node root) {
			require(root != null, "dialog has no content node");
			Deque<Node> queue = new ArrayDeque<>();
			queue.add(root);
			while (!queue.isEmpty()) {
				Node node = queue.remove();
				if (node instanceof TextField field) {
					return field;
				}
				if (node instanceof Parent parent) {
					queue.addAll(parent.getChildrenUnmodifiable());
				}
			}
			throw new AssertionError("could not find TextField inside Match Rules dialog");
		}
	}
}
