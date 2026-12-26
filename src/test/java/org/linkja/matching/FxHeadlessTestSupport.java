package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.stage.Stage;
import javafx.stage.Window;

/**
 * Shared helpers for headless JavaFX window probes in an isolated Java process.
 * Includes lookups for open dialogs and controls in the scene graph.
 */
final class FxHeadlessTestSupport {

	@FunctionalInterface
	interface ThrowingRunnable {
		void run() throws Exception;
	}

	private FxHeadlessTestSupport() {
	}

	static void runWithHeadlessFx(ThrowingRunnable action) throws Exception {
		CountDownLatch fxReady = new CountDownLatch(1);
		boolean fxStarted = false;
		try {
			Platform.startup(fxReady::countDown);
			fxStarted = true;
			require(fxReady.await(15, TimeUnit.SECONDS), "JavaFX headless platform did not start");
			action.run();
		} finally {
			if (fxStarted) {
				Platform.exit();
			}
		}
	}

	static void runOnFxAndWait(Runnable action) throws Exception {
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

	static void require(boolean condition, String detail) {
		if (!condition) {
			throw new AssertionError(detail);
		}
	}

	static void rethrowIfPresent(Throwable error) {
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

	static Stage findShowingDialogStage(Stage mainStage) {
		for (Window window : Window.getWindows()) {
			if (window != mainStage && window instanceof Stage candidate && candidate.isShowing()) {
				return candidate;
			}
		}
		return null;
	}

	static <T extends Node> T findControlNextToLabel(Parent root, String labelText, Class<T> type) {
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

	static <T extends Node> T findInGrid(GridPane grid, String labelText, Class<T> type) {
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

	static CheckBox findCheckBox(Parent root, String text) {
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

	static Button findButton(Parent root, String text) {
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

	static TextField findTextField(Node root) {
		require(root != null, "search root is null");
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
		throw new AssertionError("could not find TextField");
	}

	static void runProbe(Class<?> probeClass, String label, String... probeArgs) throws Exception {
		List<String> command = new ArrayList<>(List.of(
				Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"--enable-native-access=ALL-UNNAMED",
				"-Dglass.platform=Headless",
				"-Dprism.order=sw",
				"-cp", System.getProperty("java.class.path"),
				probeClass.getName()));
		command.addAll(Arrays.asList(probeArgs));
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
			throw new IllegalStateException("headless " + label + " probe did not finish\n" + console);
		}
		assertEquals(0, process.exitValue(), console);
	}
}
