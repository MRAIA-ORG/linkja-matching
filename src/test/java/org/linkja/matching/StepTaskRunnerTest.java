package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.concurrent.Worker;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;

/**
 * Checks that {@link StepTaskRunner#start} disables step buttons while a step
 * runs and enables them again when the step succeeds or fails, using the
 * built-in JavaFX headless platform so it runs on Linux CI with no display.
 */
@Execution(ExecutionMode.CONCURRENT)
class StepTaskRunnerTest {

	@Test
	void startDisablesButtonsWhileRunningAndEnablesOnSuccess() throws Exception {
		runProbe("succeed");
	}

	@Test
	void startDisablesButtonsWhileRunningAndEnablesOnFailure() throws Exception {
		runProbe("fail");
	}

	static final class Probe {

		public static void main(String[] args) throws Exception {
			boolean shouldFail = "fail".equals(args[0]);
			CountDownLatch fxReady = new CountDownLatch(1);
			boolean fxStarted = false;
			try {
				Platform.startup(fxReady::countDown);
				fxStarted = true;
				require(fxReady.await(15, TimeUnit.SECONDS), "JavaFX headless platform did not start");
				verifyStep(shouldFail);
			} finally {
				if (fxStarted) {
					Platform.exit();
				}
			}
		}

		private static void verifyStep(boolean shouldFail) throws Exception {
			GlobalMatchSqlite.forgetLog();
			CountDownLatch taskStarted = new CountDownLatch(1);
			CountDownLatch allowFinish = new CountDownLatch(1);
			CountDownLatch taskFinished = new CountDownLatch(1);

			AtomicReference<Button[]> buttonsRef = new AtomicReference<>();
			AtomicReference<TextArea> messageRef = new AtomicReference<>();
			AtomicReference<TextArea> exceptionRef = new AtomicReference<>();
			AtomicReference<Label> statusRef = new AtomicReference<>();

			try {
				runOnFxAndWait(() -> {
					Button load = new Button("Load Data");
					Button match = new Button("Match Rules");
					Button report = new Button("Report Data");
					Button[] buttons = { load, match, report };
					TextArea message = new TextArea("");
					TextArea exception = new TextArea("");
					Label runStatus = new Label("");
					buttonsRef.set(buttons);
					messageRef.set(message);
					exceptionRef.set(exception);
					statusRef.set(runStatus);

					Task<Void> task = new Task<>() {
						@Override
						protected Void call() throws Exception {
							updateMessage(shouldFail ? "step failing" : "step running");
							taskStarted.countDown();
							require(allowFinish.await(15, TimeUnit.SECONDS), "test did not release task");
							if (shouldFail) {
								throw new StepFailedException("load step failed: injected failure", null);
							}
							return null;
						}
					};
					task.stateProperty().addListener((obs, oldState, newState) -> {
						if (newState == Worker.State.SUCCEEDED || newState == Worker.State.FAILED) {
							taskFinished.countDown();
						}
					});

					assertAllDisabled(buttons, false, "before StepTaskRunner.start");
					StepTaskRunner.start("load", task, message, exception, runStatus, load, match, report);
					assertAllDisabled(buttons, true, "immediately after StepTaskRunner.start");
				});

				require(taskStarted.await(15, TimeUnit.SECONDS), "task thread did not enter call()");
				runOnFxAndWait(() -> assertAllDisabled(buttonsRef.get(), true, "while task is running"));

				allowFinish.countDown();
				require(taskFinished.await(15, TimeUnit.SECONDS), "task did not reach terminal state");

				runOnFxAndWait(() -> {
					assertAllDisabled(buttonsRef.get(), false,
							shouldFail ? "after task failed" : "after task succeeded");
					String expectedStatus = shouldFail ? "FAILED" : "SUCCEEDED";
					require(expectedStatus.equals(statusRef.get().getText()),
							"expected status " + expectedStatus + ", got: " + statusRef.get().getText());
					if (shouldFail) {
						String expectedError = "load step failed: injected failure\nNo log file was written.";
						require(expectedError.equals(exceptionRef.get().getText()),
								"expected exception text [" + expectedError + "], got: [" + exceptionRef.get().getText() + "]");
					} else {
						require(exceptionRef.get().getText().isEmpty(),
								"expected empty exception text, got: " + exceptionRef.get().getText());
						require("step running".equals(messageRef.get().getText()),
								"expected message text [step running], got: " + messageRef.get().getText());
					}
				});
			} finally {
				allowFinish.countDown();
			}
		}

		private static void assertAllDisabled(Button[] buttons, boolean expected, String phase) {
			for (Button button : buttons) {
				require(button.isDisable() == expected,
						"button '" + button.getText() + "' disabled=" + button.isDisable()
								+ ", expected " + expected + " (" + phase + ")");
			}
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

	private static void runProbe(String mode) throws Exception {
		List<String> command = List.of(
				Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"--enable-native-access=ALL-UNNAMED",
				"-Dglass.platform=Headless",
				"-Dprism.order=sw",
				"-cp", System.getProperty("java.class.path"),
				Probe.class.getName(), mode);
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
			throw new IllegalStateException("headless StepTaskRunner probe did not finish (" + mode + ")\n" + console);
		}
		assertEquals(0, process.exitValue(), console);
	}
}
