package org.linkja.matching;

import java.util.Locale;

/** Text operations on file paths. No method reads the disk. */
final class PathHelpers {

	private static final String BAD_SUFFIX = ".bad";

	private PathHelpers() {
	}

	/** Changes each Windows separator to a forward slash. */
	static String normalizeSeparators(String path) {
		return path.replace('\\', '/');
	}

	static String joinPath(String directory, String fileName) {
		String folder = normalizeSeparators(directory);
		return folder.endsWith("/") ? folder + fileName : folder + "/" + fileName;
	}

	/**
	 * Puts the project root where the placeholder is. The replacement is literal,
	 * so a root can hold {@code $} or other regular expression characters.
	 */
	static String expandProjectRoot(String configuredPath, String placeholder, String projectRoot) {
		return normalizeSeparators(configuredPath).replace(placeholder, projectRoot);
	}

	/**
	 * Replaces the extension of the file name, or adds one when the name has
	 * none. A dot in a folder name is not the start of an extension.
	 */
	static String replaceExtension(String filePath, String newExtension) {
		int lastSlash = Math.max(filePath.lastIndexOf('/'), filePath.lastIndexOf('\\'));
		int lastDot = filePath.lastIndexOf('.');
		if (lastDot > lastSlash) {
			return filePath.substring(0, lastDot + 1) + newExtension;
		}
		return filePath + "." + newExtension;
	}

	/** True for a file of rejected rows, in any letter case. */
	static boolean isBadFile(String fileName) {
		return fileName.toLowerCase(Locale.ROOT).endsWith(BAD_SUFFIX);
	}
}
