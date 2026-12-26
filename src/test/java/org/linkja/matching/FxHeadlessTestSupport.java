package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javafx.application.Platform;

/**
 * Shared helpers for running JavaFX window probes with no display in an
 * isolated child Java process.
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
