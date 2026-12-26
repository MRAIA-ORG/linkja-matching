package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/**
 * Checks that switching projects in one Java process (the way the window
 * buttons run) keeps each project's database, reports, logs and seed file
 * separate. Each test runs one window session in a child process so its static
 * fields start clean.
 */
@Execution(ExecutionMode.CONCURRENT)
class OneDatabasePerProjectTest {

	private static final String HEADER = "siteid,projectid,PIDHASH,hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10";

	// invented values, 64 hex digits. The PIDHASH values of each project start the same way.
	private static final String PA_START = "AAAA";
	private static final String PB_START = "BBBB";
	private static final String PA1 = PA_START + "1".repeat(60);
	private static final String PA2 = PA_START + "2".repeat(60);
	private static final String PA3 = PA_START + "3".repeat(60);
	private static final String PB1 = PB_START + "1".repeat(60);
	private static final String PB2 = PB_START + "2".repeat(60);
	private static final String P1 = "C1".repeat(32);
	private static final String P2 = "C2".repeat(32);
	private static final String P3 = "D3".repeat(32);
	private static final String H1 = "C3".repeat(32);
	private static final String H2 = "C4".repeat(32);
	private static final String U1 = "C5".repeat(32);
	private static final String U2 = "C6".repeat(32);
	private static final String U3 = "C7".repeat(32);
	private static final String A_H1 = "C8".repeat(32);
	private static final String A_H2 = "C9".repeat(32);
	private static final String B_H1 = "CA".repeat(32);
	private static final String A_U1 = "CB".repeat(32);
	private static final String A_U2 = "CC".repeat(32);
	private static final String A_U3 = "CD".repeat(32);
	private static final String B_U1 = "CE".repeat(32);
	private static final String B_U2 = "CF".repeat(32);

	@TempDir
	Path tempRoot;

	@Test
	void twoProjectsInOneProcessKeepDatabasesAndReportsApart() throws Exception {
		Path projectA = createProject(tempRoot.resolve("projectA"), "0 | start");
		Path projectB = createProject(tempRoot.resolve("projectB"), "0 | start");
		writeInput(projectA, "hashes_A.csv",
				row("001", "ProjA", PA1, A_H1, A_U1),
				row("001", "ProjA", PA2, A_H1, A_U2),
				row("001", "ProjA", PA3, A_H2, A_U3));
		writeInput(projectB, "hashes_B.csv",
				row("002", "ProjB", PB1, B_H1, B_U1),
				row("002", "ProjB", PB2, B_H1, B_U2));

		runWindowSession(
				"load", projectA.toString(),
				"load", projectB.toString(),
				"match", projectA.toString(),
				"match", projectB.toString(),
				"report", projectA.toString(),
				"report", projectB.toString());

		Map<String, Integer> dbRowsA = globalMatchRows(projectA.resolve("data/matching.db"));
		Map<String, Integer> dbRowsB = globalMatchRows(projectB.resolve("data/matching.db"));
		List<String> reportA = readSingleReport(projectA.resolve("data/output"));
		List<String> reportB = readSingleReport(projectB.resolve("data/output"));

		assertAll(
				() -> assertEquals(List.of(PA1, PA2, PA3), List.copyOf(dbRowsA.keySet())),
				() -> assertEquals(List.of(PB1, PB2), List.copyOf(dbRowsB.keySet())),
				() -> assertTrue(dbRowsA.values().stream().allMatch(id -> id > 0)),
				() -> assertTrue(dbRowsB.values().stream().allMatch(id -> id > 0)),
				() -> assertEquals(4, reportA.size(), "report A should have header + 3 rows: " + reportA),
				() -> assertEquals(3, reportB.size(), "report B should have header + 2 rows: " + reportB),
				() -> assertTrue(reportA.stream().noneMatch(line -> line.contains(PB_START))),
				() -> assertTrue(reportB.stream().noneMatch(line -> line.contains(PA_START))),
				() -> assertTrue(hasLogFile(projectA.resolve("data/processed"))),
				() -> assertTrue(hasLogFile(projectB.resolve("data/processed"))),
				() -> assertFalse(Files.readString(projectA.resolve("config/global-match-globalId.txt")).startsWith("0 |")),
				() -> assertFalse(Files.readString(projectB.resolve("config/global-match-globalId.txt")).startsWith("0 |")));
	}

	@Test
	void reportForBWithNoLoadOfBHasNoRowsOfA() throws Exception {
		Path projectA = createProject(tempRoot.resolve("projectA_noLoad"), "0 | start");
		Path projectB = createProject(tempRoot.resolve("projectB_noLoad"), "500 | start");
		writeInput(projectA, "hashes_A.csv",
				row("001", "ProjA", PA1, A_H1, A_U1),
				row("001", "ProjA", PA2, A_H1, A_U2));

		runWindowSession(
				"load", projectA.toString(),
				"match", projectA.toString(),
				"report", projectB.toString());

		List<Path> filesWithARows = new ArrayList<>();
		int dbFilesChecked = 0;
		try (Stream<Path> walk = Files.walk(projectB)) {
			for (Path file : walk.filter(Files::isRegularFile).toList()) {
				String name = file.getFileName().toString();
				if (name.startsWith("match-log-")) {
					continue;
				}
				if (name.endsWith(".db")) {
					dbFilesChecked++;
					if (dbHasProjectARows(file)) {
						filesWithARows.add(file);
					}
					continue;
				}
				String text = Files.readString(file, StandardCharsets.UTF_8);
				if (text.contains(PA1) || text.contains(PA2)) {
					filesWithARows.add(file);
				}
			}
		}
		assertEquals(1, dbFilesChecked, "project B should have its SQLite database");
		assertEquals(List.of(), filesWithARows, "project B should contain no rows of project A");
	}

	@Test
	void oneProcessMatchesThreeCommandLineRuns() throws Exception {
		Path inProcess = createProject(tempRoot.resolve("inProcess"), "0 | start");
		Path cli = createProject(tempRoot.resolve("cli"), "0 | start");
		List<String> rows = List.of(
				row("001", "Proj", P1, H1, U1),
				row("001", "Proj", P2, H1, U2),
				row("001", "Proj", P3, H2, U3));
		writeInput(inProcess, "hashes_001.csv", rows.toArray(String[]::new));
		writeInput(cli, "hashes_001.csv", rows.toArray(String[]::new));

		runWindowSession(
				"load", inProcess.toString(),
				"match", inProcess.toString(),
				"report", inProcess.toString());

		runCli(cli, "--load");
		runCli(cli, "--match", "0");
		runCli(cli, "--report", "All");

		assertAll(
				() -> assertEquals(
						globalMatchRows(cli.resolve("data/matching.db")),
						globalMatchRows(inProcess.resolve("data/matching.db"))),
				() -> assertEquals(
						readSingleReport(cli.resolve("data/output")),
						readSingleReport(inProcess.resolve("data/output"))),
				() -> assertEquals(
						Files.readString(cli.resolve("config/global-match-globalId.txt")),
						Files.readString(inProcess.resolve("config/global-match-globalId.txt"))));
	}

	@Test
	void existingValidWindowFlowsStillWork() throws Exception {
		Path firstLoad = createProject(tempRoot.resolve("firstLoad"), "0 | start");
		writeInput(firstLoad, "hashes_1.csv", row("001", "Proj", P1, H1, U1));
		runWindowSession("load", firstLoad.toString());
		assertEquals(1, globalMatchRows(firstLoad.resolve("data/matching.db")).size());

		Path multiLoad = createProject(tempRoot.resolve("multiLoad"), "0 | start");
		writeInput(multiLoad, "hashes_1.csv", row("001", "Proj", P1, H1, U1));
		runWindowSession("load", multiLoad.toString());
		writeInput(multiLoad, "hashes_2.csv", row("001", "Proj", P2, H1, U2));
		runWindowSession(
				"load", multiLoad.toString(),
				"match", multiLoad.toString(),
				"report", multiLoad.toString());

		Map<String, Integer> rows = globalMatchRows(multiLoad.resolve("data/matching.db"));
		List<String> report = readSingleReport(multiLoad.resolve("data/output"));
		assertAll(
				() -> assertEquals(2, rows.size()),
				() -> assertEquals(rows.get(P1), rows.get(P2)),
				() -> assertEquals(3, report.size()));
	}

	static final class WindowSessionProbe {
		public static void main(String[] args) {
			for (int i = 0; i < args.length; i += 2) {
				String step = args[i];
				String projectRoot = args[i + 1];
				switch (step) {
				case "load" -> new GlobalMatchSqlite(projectRoot, 0).processInputFiles(1, "hashes", ".csv");
				case "match" -> new GlobalMatchSqlite(projectRoot, 0).runMatchRules(2, new ArrayList<>(List.of(0)));
				case "report" -> new GlobalMatchSqlite(projectRoot, 0).createReport1("All");
				default -> throw new IllegalArgumentException(step);
				}
			}
		}
	}

	private Path createProject(Path projectRoot, String seedLine) throws Exception {
		Path data = Files.createDirectories(projectRoot.resolve("data"));
		Files.createDirectories(data.resolve("input"));
		Files.createDirectories(data.resolve("processed"));
		Files.createDirectories(data.resolve("output"));
		Path config = Files.createDirectories(projectRoot.resolve("config"));
		Files.write(config.resolve("global-match.properties"), List.of(
				"InputFilesDirectory=%ProjectRoot%/data/input",
				"OutputFilesDirectory=%ProjectRoot%/data/output",
				"ProcessedFilesDirectory=%ProjectRoot%/data/processed",
				"DbDirectory=%ProjectRoot%/data/",
				"DbName=matching.db",
				"InputFileNamePrefix=hashes",
				"InputFileNameSuffix=.csv",
				"MatchingRules=0"));
		Files.write(config.resolve("global-match-globalId.txt"), List.of(seedLine));
		createTables(data.resolve("matching.db"));
		return projectRoot;
	}

	private static void writeInput(Path projectRoot, String fileName, String... rows) throws IOException {
		List<String> lines = new ArrayList<>();
		lines.add(HEADER);
		lines.addAll(List.of(rows));
		Files.write(projectRoot.resolve("data/input").resolve(fileName), lines);
	}

	private static String row(String site, String project, String pid, String hash1, String hash4) {
		return site + "," + project + "," + pid + "," + hash1 + ",,," + hash4 + ",,,,,,";
	}

	private static Map<String, Integer> globalMatchRows(Path dbPath) throws SQLException {
		Map<String, Integer> rows = new LinkedHashMap<>();
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
				Statement s = db.createStatement();
				ResultSet rs = s.executeQuery("SELECT pidhash, globalId FROM GlobalMatch ORDER BY pidhash")) {
			while (rs.next()) {
				rows.put(rs.getString(1), rs.getInt(2));
			}
		}
		return rows;
	}

	private static List<String> readSingleReport(Path outputDir) throws IOException {
		List<Path> reports;
		try (Stream<Path> files = Files.list(outputDir)) {
			reports = files.filter(f -> f.getFileName().toString().startsWith("report1-")).toList();
		}
		assertEquals(1, reports.size(), "expected 1 report in " + outputDir + ", found " + reports);
		return Files.readAllLines(reports.get(0));
	}

	private static boolean hasLogFile(Path processedDir) throws IOException {
		try (Stream<Path> files = Files.list(processedDir)) {
			return files.anyMatch(f -> f.getFileName().toString().startsWith("match-log-"));
		}
	}

	private static void runWindowSession(String... args) throws Exception {
		runJava(WindowSessionProbe.class.getName(), args);
	}

	private static void runCli(Path projectRoot, String... step) throws Exception {
		List<String> args = new ArrayList<>(List.of("--directory", projectRoot.toString()));
		args.addAll(List.of(step));
		runJava(GlobalMatchSqlite.class.getName(), args.toArray(String[]::new));
	}

	private static boolean dbHasProjectARows(Path dbPath) throws SQLException {
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
				Statement s = db.createStatement()) {
			for (String table : List.of("GlobalMatch", "InclusionPatients", "ExclusionPatients")) {
				try (ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM " + table
						+ " WHERE pidhash IN ('" + PA1 + "', '" + PA2 + "') OR projectId = 'ProjA'")) {
					if (rs.next() && rs.getInt(1) > 0) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private static void runJava(String mainClass, String... args) throws Exception {
		List<String> command = new ArrayList<>(List.of(
				Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"-cp", System.getProperty("java.class.path"), mainClass));
		command.addAll(List.of(args));
		Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		Thread reader = Thread.ofVirtual().start(() -> {
			try (InputStream in = process.getInputStream()) {
				in.transferTo(output);
			} catch (IOException ignored) {
			}
		});
		boolean finished = process.waitFor(2, TimeUnit.MINUTES);
		if (!finished) {
			process.destroyForcibly();
		}
		reader.join(TimeUnit.SECONDS.toMillis(5));
		String console = output.toString(StandardCharsets.UTF_8);
		if (!finished) {
			throw new IllegalStateException("run did not finish: " + mainClass + "\n" + console);
		}
		assertEquals(0, process.exitValue(), console);
	}

	private static void createTables(Path dbFile) throws Exception {
		String ddl;
		try (InputStream in = OneDatabasePerProjectTest.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
			ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
				Statement statement = db.createStatement()) {
			for (String sql : ddl.split(";")) {
				if (sql.trim().toUpperCase().startsWith("CREATE")) {
					statement.execute(sql);
				}
			}
		}
	}
}
