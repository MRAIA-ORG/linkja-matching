package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.linkja.matching.FxHeadlessTestSupport.require;
import static org.linkja.matching.FxHeadlessTestSupport.runOnFxAndWait;
import static org.linkja.matching.FxHeadlessTestSupport.runProbe;
import static org.linkja.matching.FxHeadlessTestSupport.runWithHeadlessFx;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
 * process. Runs Match Rules with seed 0 and checks that the Exception box stays
 * empty right after OK and after the match completes.
 */
@Execution(ExecutionMode.CONCURRENT)
class SeedZeroExceptionBoxTest {

	// Invented 64-hex test values for two matching patients.
	private static final String P1 = "11".repeat(32);
	private static final String P2 = "22".repeat(32);
	private static final String SHARED_HASH1 = "AA".repeat(32);
	private static final String UNIQUE_HASH4_A = "B1".repeat(32);
	private static final String UNIQUE_HASH4_B = "B2".repeat(32);

	@TempDir
	Path tempRoot;

	@Test
	void seedZeroMatchRunKeepsExceptionBoxEmpty() throws Exception {
		TwoProjectTestSupport.createProject(tempRoot, "500 | start");
		TwoProjectTestSupport.writeInput(tempRoot, "hashes_001.csv",
				TwoProjectTestSupport.row("001", "Proj", P1, SHARED_HASH1, UNIQUE_HASH4_A),
				TwoProjectTestSupport.row("001", "Proj", P2, SHARED_HASH1, UNIQUE_HASH4_B));

		runProbe(Probe.class, "seed zero exception box", tempRoot.toString());

		Map<String, Integer> rows = TwoProjectTestSupport.globalMatchRows(tempRoot.resolve("data/matching.db"));
		String seedLine = Files.readString(tempRoot.resolve("config/global-match-globalId.txt"));
		assertAll(
				() -> assertEquals(List.of(P1, P2), List.copyOf(rows.keySet())),
				() -> assertEquals(501, rows.get(P1)),
				() -> assertEquals(501, rows.get(P2)),
				() -> assertTrue(seedLine.startsWith("501 | "),
						"expected updated seed file starting with 501, got: " + seedLine));
	}

	static final class Probe {

		public static void main(String[] args) throws Exception {
			String projectRoot = args[0];
			GlobalMatchTasks.runLoadStep(projectRoot, "hashes", ".csv", ignored -> {});
			runWithHeadlessFx(() -> verifySeedZeroMatch(projectRoot));
		}

		private static void verifySeedZeroMatch(String projectRoot) throws Exception {
			CountDownLatch matchFinished = new CountDownLatch(1);
			AtomicReference<Stage> mainStageRef = new AtomicReference<>();
			AtomicReference<Label> statusLabelRef = new AtomicReference<>();
			AtomicReference<TextArea> messageBoxRef = new AtomicReference<>();
			AtomicReference<TextArea> exceptionBoxRef = new AtomicReference<>();
			AtomicReference<Button> matchButtonRef = new AtomicReference<>();
			AtomicReference<String> exceptionRightAfterOkRef = new AtomicReference<>("");
			AtomicReference<String> finalStatusRef = new AtomicReference<>("");
			AtomicReference<String> finalMessageRef = new AtomicReference<>("");
			AtomicReference<String> finalExceptionRef = new AtomicReference<>("");
			AtomicBoolean finalMatchDisabledRef = new AtomicBoolean(true);

			try {
				runOnFxAndWait(() -> {
					Stage mainStage = new Stage();
					mainStageRef.set(mainStage);
					GlobalMatchTasks app = new GlobalMatchTasks();
					app.start(mainStage);

					Scene scene = mainStage.getScene();
					require(scene != null, "window has no scene");
					Parent root = scene.getRoot();

					TextField rootField = findControlNextToLabel(root, "Project Root: ", TextField.class);
					Label statusLabel = findControlNextToLabel(root, "Processing: ", Label.class);
					TextArea messageBox = findControlNextToLabel(root, "Message: ", TextArea.class);
					TextArea exceptionBox = findControlNextToLabel(root, "Exception:", TextArea.class);
					CheckBox ruleZero = findCheckBox(root, "Rule 0");
					Button matchButton = findButton(root, "Match Rules");

					statusLabelRef.set(statusLabel);
					messageBoxRef.set(messageBox);
					exceptionBoxRef.set(exceptionBox);
					matchButtonRef.set(matchButton);

					rootField.setText(projectRoot);
					ruleZero.setSelected(true);

					Runnable notifyIfDone = () -> {
						String state = statusLabel.getText();
						boolean terminal = "SUCCEEDED".equals(state)
								|| "FAILED".equals(state)
								|| "CANCELLED".equals(state);
						if (terminal && !matchButton.isDisable()) {
							matchFinished.countDown();
						}
					};
					statusLabel.textProperty().addListener((obs, oldValue, newValue) -> notifyIfDone.run());
					matchButton.disableProperty().addListener((obs, oldValue, newValue) -> notifyIfDone.run());

					AtomicBoolean dialogSeen = new AtomicBoolean(false);
					AtomicBoolean fireFinished = new AtomicBoolean(false);
					AtomicReference<Throwable> dialogFailure = new AtomicReference<>();

					Platform.runLater(() -> answerSeedDialogWithZero(mainStage, dialogSeen, fireFinished, dialogFailure));
					matchButton.fire();
					fireFinished.set(true);

					rethrowIfPresent(dialogFailure.get());
					require(dialogSeen.get(), "Match Rules dialog did not open");
					exceptionRightAfterOkRef.set(exceptionBox.getText());

					boolean taskStarted = matchButton.isDisable() || !statusLabel.getText().isEmpty();
					require(taskStarted, "Match Rules task did not start (Exception box: " + exceptionBox.getText() + ")");
					notifyIfDone.run();
				});

				require(matchFinished.await(30, TimeUnit.SECONDS), "Match Rules task did not finish");

				runOnFxAndWait(() -> {
					finalStatusRef.set(statusLabelRef.get().getText());
					finalMessageRef.set(messageBoxRef.get().getText());
					finalExceptionRef.set(exceptionBoxRef.get().getText());
					finalMatchDisabledRef.set(matchButtonRef.get().isDisable());
				});

				String exceptionRightAfterOk = exceptionRightAfterOkRef.get();
				String finalStatus = finalStatusRef.get();
				String finalMessage = finalMessageRef.get();
				String finalException = finalExceptionRef.get();

				require(exceptionRightAfterOk.isEmpty(),
						"expected empty Exception box right after OK, got: " + exceptionRightAfterOk);
				require("SUCCEEDED".equals(finalStatus),
						"expected SUCCEEDED match status, got: " + finalStatus + " (Exception box: " + finalException + ")");
				require(!finalMatchDisabledRef.get(), "expected Match Rules button enabled after match completed");
				require(finalException.isEmpty(),
						"expected empty Exception box after match completed, got: " + finalException);
				require(finalMessage.contains("Completed global patient match rules"),
						"expected completion message in Message box, got: " + finalMessage);
			} finally {
				if (mainStageRef.get() != null) {
					runOnFxAndWait(() -> mainStageRef.get().close());
				}
			}
		}

		private static void answerSeedDialogWithZero(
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
			boolean confirmed = false;
			try {
				Scene dialogScene = dialogStage.getScene();
				require(dialogScene != null && dialogScene.getRoot() instanceof DialogPane,
						"expected DialogPane root in Match Rules dialog");
				DialogPane dialogPane = (DialogPane) dialogScene.getRoot();
				TextField seedInput = findTextField(dialogPane.getContent());
				seedInput.setText("0");

				Node okNode = dialogPane.lookupButton(ButtonType.OK);
				require(okNode instanceof Button, "could not find OK button in Match Rules dialog");
				((Button) okNode).fire();
				confirmed = true;
			} catch (Throwable t) {
				dialogFailure.set(t);
			} finally {
				if (!confirmed && dialogStage.isShowing()) {
					dialogStage.close();
				}
			}
		}

		private static void rethrowIfPresent(Throwable error) {
			if (error == null) {
				return;
			}
			if (error instanceof RuntimeException runtime) {
				throw runtime;
			}
			if (error instanceof Error err) {
				throw err;
			}
			throw new AssertionError(error);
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
			Label matchedLabel = null;
			for (Node child : grid.getChildren()) {
				if (child instanceof Label label && labelText.equals(label.getText())) {
					matchedLabel = label;
					break;
				}
			}
			if (matchedLabel == null) {
				return null;
			}
			Integer targetRow = rowIndexOf(matchedLabel);
			for (Node child : grid.getChildren()) {
				if (child != matchedLabel && type.isInstance(child) && Objects.equals(targetRow, rowIndexOf(child))) {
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
