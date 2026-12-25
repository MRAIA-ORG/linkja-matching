package org.linkja.matching;

/**
 * A step of the run failed, and the run must stop. The message is already in the
 * log. Only the command line entry point prints it and sets the exit code, so
 * that the window stays open.
 */
public class StepFailedException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public StepFailedException(String message, Throwable cause) {
		super(message, cause);
	}
}
