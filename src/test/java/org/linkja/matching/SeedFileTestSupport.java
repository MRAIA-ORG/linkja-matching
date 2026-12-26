package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Shared project setup, process runner, database, and seed-guidance helpers for
 * seed-file message tests.
 */
final class SeedFileTestSupport {

	static final String SEED_FILE_NAME = "global-match-globalId.txt";

	private final Path root;
	private final Path output;
	private final Path processed;
	private final Path seedFile;
	private final Path database;

	/** Result of one process run: the exit code and the console text. */
	record Run(int exitCode, String console) {
	}

	private SeedFileTestSupport(Path root) {
		this.root = root;
		this.output = root.resolve("data/output");
		this.processed = root.resolve("data/processed");
		this.seedFile = root.resolve("config").resolve(SEED_FILE_NAME);
		this.database = root.resolve("data/matching.db");
	}

	static SeedFileTestSupport create(Path root) throws Exception {
		TwoProjectTestSupport.createProject(root, "3", null);
		return new SeedFileTestSupport(root);
	}

	Path seedFile() {
		return seedFile;
	}

	Path writeLoadInput() throws Exception {
		TwoProjectTestSupport.writeInput(root, "hashes_001.csv", loadRow());
		return root.resolve("data/input/hashes_001.csv");
	}

	Run run(String... step) throws Exception {
		List<String> args = new ArrayList<>(List.of("--directory", root.toString()));
		args.addAll(List.of(step));
		return runClass(GlobalMatchSqlite.class.getName(), args.toArray(String[]::new));
	}

	Run runWindow(String mode, String... extraArgs) throws Exception {
		List<String> args = new ArrayList<>();
		args.add(mode);
		args.add(root.toString());
		args.addAll(List.of(extraArgs));
		return runClass(WindowProbe.class.getName(), args.toArray(String[]::new));
	}

	Run runClass(String mainClass, String... args) throws Exception {
		Path console = Files.createTempFile(root, "console", ".txt");
		List<String> command = new ArrayList<>(List.of(
				Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"-cp", System.getProperty("java.class.path"), mainClass));
		command.addAll(List.of(args));
		Process process = new ProcessBuilder(command)
				.redirectErrorStream(true)
				.redirectOutput(console.toFile())
				.start();
		if (!process.waitFor(2, TimeUnit.MINUTES)) {
			process.destroyForcibly();
			throw new IllegalStateException("the run did not end: " + Files.readString(console));
		}
		return new Run(process.exitValue(), Files.readString(console, StandardCharsets.UTF_8));
	}

	String takeOnlyLog() throws Exception {
		try (Stream<Path> files = Files.list(processed)) {
			List<Path> logFiles = files.filter(f -> f.getFileName().toString().startsWith("match-log-")).toList();
			assertEquals(1, logFiles.size(), "expected one match log file: " + logFiles);
			String text = Files.readString(logFiles.get(0), StandardCharsets.UTF_8);
			Files.delete(logFiles.get(0));
			return text;
		}
	}

	String readLog() throws Exception {
		try (Stream<Path> files = Files.list(processed)) {
			Path logFile = files.filter(f -> f.getFileName().toString().startsWith("match-log-"))
					.findFirst().orElseThrow();
			return Files.readString(logFile, StandardCharsets.UTF_8);
		}
	}

	void assertNoReport() throws Exception {
		try (Stream<Path> files = Files.list(output)) {
			assertEquals(List.of(), files.toList());
		}
	}

	void insert(int globalId, String pidhash, String hash1) throws SQLException {
		StringBuilder values = new StringBuilder();
		for (int i = 2; i <= 10; i++) {
			values.append(",'").append(pidhash).append('-').append(i).append('\'');
		}
		sql("INSERT INTO GlobalMatch (globalId,siteId,projectId,pidhash,hash1,hash2,hash3,hash4,hash5,hash6,hash7,"
				+ "hash8,hash9,hash10) VALUES (" + globalId + ",'001','Test','" + pidhash + "','" + hash1 + "'" + values
				+ ")");
	}

	void sql(String statementText) throws SQLException {
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database);
				Statement statement = db.createStatement()) {
			statement.execute(statementText);
		}
	}

	int queryInt(String query) throws SQLException {
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database);
				Statement s = db.createStatement();
				ResultSet rs = s.executeQuery(query)) {
			rs.next();
			return rs.getInt(1);
		}
	}

	static void assertSafeSeedGuidance(String text, String detail) {
		String line = findLineContainingAll(text,
				"seed file step failed",
				SEED_FILE_NAME,
				detail,
				"Run the match step with a seed above 0",
				"--seed",
				"seed box",
				"no lower than the highest Global ID",
				"earlier report",
				"Global Id ending seed",
				"match logs",
				"replace all earlier reports",
				"new Global IDs",
				"repeat earlier ones",
				Integer.toString(Integer.MAX_VALUE));
		assertFalse(line.contains("does not exist"), line);
		assertFalse(line.toLowerCase(Locale.ROOT).contains("database"), line);
		assertFalse(line.toLowerCase(Locale.ROOT).contains("globalmatch"), line);
	}

	static String findLineContainingAll(String text, String... parts) {
		return text.lines().filter(line -> {
			for (String part : parts) {
				if (!line.contains(part)) {
					return false;
				}
			}
			return true;
		}).findFirst().orElseThrow(() -> new AssertionError("no single line with " + List.of(parts) + ": " + text));
	}

	/** One test input row with 64 hex digits in each hash column. */
	private static String loadRow() {
		StringBuilder row = new StringBuilder("001,Test");
		for (int i = 1; i <= 11; i++) {
			row.append(',').append(String.format("%064X", i));
		}
		return row.toString();
	}

	/** Calls window step paths in a child process so static state stays isolated. */
	static final class WindowProbe {
		public static void main(String[] args) {
			String mode = args[0];
			String projectRoot = args[1];
			switch (mode) {
			case "match-fail" -> {
				int seed = Integer.parseInt(args[2]);
				try {
					GlobalMatchTasks.runMatchStep(projectRoot, seed, List.of(3), ignored -> {
					});
					throw new AssertionError("expected match step to fail");
				} catch (StepFailedException failure) {
					System.out.println(StepTaskRunner.failureText("match", failure, GlobalMatchSqlite.lastWrittenLog()));
				}
			}
			case "match-ok" -> {
				int seed = Integer.parseInt(args[2]);
				GlobalMatchTasks.runMatchStep(projectRoot, seed, List.of(3), ignored -> {
				});
			}
			case "report-fail" -> {
				try {
					GlobalMatchTasks.runReportStep(projectRoot, "All", ignored -> {
					});
					throw new AssertionError("expected report step to fail");
				} catch (StepFailedException failure) {
					System.out.println(StepTaskRunner.failureText("report", failure, GlobalMatchSqlite.lastWrittenLog()));
				}
			}
			default -> throw new IllegalArgumentException(mode);
			}
		}
	}
}
