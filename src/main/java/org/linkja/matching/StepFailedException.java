package org.linkja.matching;

/**
 * A step of the run failed, and the run must stop. The message is already in the
 * log. The command line entry point prints it and sets the exit code. The window
 * stays open and shows it, but not the text of a database error.
 */
public class StepFailedException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public StepFailedException(String message, Throwable cause) {
		super(message, cause);
	}
}
