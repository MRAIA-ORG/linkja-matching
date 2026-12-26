package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.GridPane;
import javafx.scene.text.Text;
import javafx.stage.Stage;

/**
 * Opens the real {@link GlobalMatchTasks} window with no screen in its own Java
 * process and checks that the failure text box wraps long error messages.
 */
@Execution(ExecutionMode.CONCURRENT)
class FailureTextBoxWrapTest {

	@Test
	void failureTextBoxWrapsLongMessagesInRealWindow() throws Exception {
		runProbe();
	}

	static final class Probe {

		private static final String LONG_FAILURE =
				"report step failed: GlobalMatch holds a negative Global ID (-5). "
						+ "Run the match step with a new seed above 0 (--seed, or the seed box in the window). "
						+ "The new Global IDs can repeat IDs from earlier reports, so replace all earlier reports with new reports.";

		public static void main(String[] args) throws Exception {
			CountDownLatch fxReady = new CountDownLatch(1);
			boolean fxStarted = false;
			try {
				Platform.startup(fxReady::countDown);
				fxStarted = true;
				require(fxReady.await(15, TimeUnit.SECONDS), "JavaFX headless platform did not start");
				verifyWindow();
			} finally {
				if (fxStarted) {
					Platform.exit();
				}
			}
		}

		private static void verifyWindow() throws Exception {
			runOnFxAndWait(() -> {
				Stage stage = new Stage();
				try {
					GlobalMatchTasks app = new GlobalMatchTasks();
					app.start(stage);

					Scene scene = stage.getScene();
					require(scene != null, "window has no scene");
					TextArea exceptionBox = findTextAreaNextToLabel(scene.getRoot(), "Exception:");
					require(exceptionBox.getText().isEmpty(),
							"expected empty failure text box, got: " + exceptionBox.getText());
					require(exceptionBox.getPrefColumnCount() == 60,
							"expected 60 columns, got: " + exceptionBox.getPrefColumnCount());
					require(exceptionBox.getPrefRowCount() == 3,
							"expected 3 rows, got: " + exceptionBox.getPrefRowCount());
					require(exceptionBox.isWrapText(),
							"expected failure text box wrapText=true, got false");

					exceptionBox.setText(LONG_FAILURE);
					scene.getRoot().applyCss();
					scene.getRoot().layout();
					exceptionBox.applyCss();
					exceptionBox.layout();

					Text textNode = findTextNode(exceptionBox, LONG_FAILURE);
					double boxWidth = exceptionBox.getWidth();
					double textWidth = textNode.getLayoutBounds().getWidth();
					double wrappingWidth = textNode.getWrappingWidth();
					require(boxWidth > 0, "expected positive box width, got: " + boxWidth);
					require(wrappingWidth > 0 && wrappingWidth <= boxWidth,
							"expected positive wrapping width inside box width (" + boxWidth
									+ "), got: " + wrappingWidth);
					require(textWidth > 0 && textWidth <= boxWidth,
							"expected positive wrapped failure text width inside box width (" + boxWidth
									+ "), got: " + textWidth);
				} finally {
					stage.close();
				}
			});
		}

		private static TextArea findTextAreaNextToLabel(Parent root, String labelText) {
			Deque<Node> queue = new ArrayDeque<>();
			queue.add(root);
			while (!queue.isEmpty()) {
				Node node = queue.remove();
				if (node instanceof GridPane grid) {
					TextArea found = findInGrid(grid, labelText);
					if (found != null) {
						return found;
					}
				}
				if (node instanceof Parent parent) {
					queue.addAll(parent.getChildrenUnmodifiable());
				}
			}
			throw new AssertionError("could not find TextArea next to label: " + labelText);
		}

		private static TextArea findInGrid(GridPane grid, String labelText) {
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
				if (child instanceof TextArea area && Objects.equals(targetRow, rowIndexOf(child))) {
					return area;
				}
			}
			return null;
		}

		private static Integer rowIndexOf(Node node) {
			Integer row = GridPane.getRowIndex(node);
			return row == null ? 0 : row;
		}

		private static Text findTextNode(Parent root, String expectedText) {
			Deque<Node> queue = new ArrayDeque<>();
			queue.add(root);
			while (!queue.isEmpty()) {
				Node node = queue.remove();
				if (node instanceof Text text && expectedText.equals(text.getText())) {
					return text;
				}
				if (node instanceof Parent parent) {
					queue.addAll(parent.getChildrenUnmodifiable());
				}
			}
			throw new AssertionError("could not find Text node with failure text inside failure text box");
		}

		private static void runOnFxAndWait(Runnable action) throws Exception {
			CountDownLatch done = new CountDownLatch(1);
			AtomicReference<Throwable> failure = new AtomicReference<>();
			Platform.runLater(() -> {
				try {
					action.run();
				} catch (Throwable t) {
					failure.set(t);
				} finally {
					done.countDown();
				}
			});
			require(done.await(15, TimeUnit.SECONDS), "FX action did not complete");
			if (failure.get() != null) {
				if (failure.get() instanceof Exception e) {
					throw e;
				}
				if (failure.get() instanceof Error e) {
					throw e;
				}
				throw new AssertionError(failure.get());
			}
		}

		private static void require(boolean condition, String detail) {
			if (!condition) {
				throw new AssertionError(detail);
			}
		}
	}

	private static void runProbe() throws Exception {
		List<String> command = List.of(
				Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"--enable-native-access=ALL-UNNAMED",
				"-Dglass.platform=Headless",
				"-Dprism.order=sw",
				"-cp", System.getProperty("java.class.path"),
				Probe.class.getName());
		Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		Thread reader = Thread.ofVirtual().start(() -> {
			try (InputStream in = process.getInputStream()) {
				in.transferTo(output);
			} catch (IOException ignored) {
			}
		});
		boolean finished = process.waitFor(1, TimeUnit.MINUTES);
		if (!finished) {
			process.destroyForcibly();
		}
		reader.join(TimeUnit.SECONDS.toMillis(5));
		String console = output.toString(StandardCharsets.UTF_8);
		if (!finished) {
			throw new IllegalStateException("headless failure text box probe did not finish\n" + console);
		}
		assertEquals(0, process.exitValue(), console);
	}
}
