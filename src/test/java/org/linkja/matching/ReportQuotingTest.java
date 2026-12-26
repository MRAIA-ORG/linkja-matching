package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/**
 * Checks that report lines quote site IDs and project IDs that contain commas,
 * keep already-quoted names as they are, and keep plain names unchanged.
 */
@Execution(ExecutionMode.CONCURRENT)
class ReportQuotingTest {

	private static final String CSV_HEADER =
			"siteid,projectid,PIDHASH,hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10";
	private static final String PIPE_HEADER = CSV_HEADER.replace(',', '|');
	private static final String REPORT_HEADER = "siteId,projectId,pathash,globalId";

	private static final String P1 = "C1".repeat(32);
	private static final String P2 = "C2".repeat(32);
	private static final String P3 = "C3".repeat(32);
	private static final String P4 = "C4".repeat(32);
	private static final String P5 = "C5".repeat(32);

	@TempDir
	Path root;
	private Path input;
	private Path output;
	private Path configFile;
	private Path database;

	private record Run(int exitCode, String console) {
	}

	@BeforeEach
	void createProject() throws Exception {
		Path data = Files.createDirectories(root.resolve("data"));
		input = Files.createDirectories(data.resolve("input"));
		Files.createDirectories(data.resolve("processed"));
		output = Files.createDirectories(data.resolve("output"));
		database = data.resolve("matching.db");
		Path config = Files.createDirectories(root.resolve("config"));
		configFile = config.resolve("global-match.properties");
		writeConfig(".txt");
		Files.write(config.resolve("global-match-globalId.txt"), List.of("0 | start"));
		createSchema();
	}

	@Test
	void pipeDelimitedCommaProjectLoadsMatchesAndReportsFourColumns() throws Exception {
		Files.write(input.resolve("hashes_001.txt"), List.of(
				PIPE_HEADER,
				includedRow("|", "001", "Pro, ject", P1, 1),
				excludedRow("|", "001", "Pro, ject", P2, 11)));

		Run load = run("--load");
		Run match = run("--match", "0");
		Run report = run("--report", "All");

		Path reportFile = singleReport();
		List<String> lines = Files.readAllLines(reportFile, StandardCharsets.UTF_8);
		List<CSVRecord> records = parseCsv(reportFile);

		assertAll(
				() -> assertEquals(0, load.exitCode(), load.console()),
				() -> assertEquals(0, match.exitCode(), match.console()),
				() -> assertEquals(0, report.exitCode(), report.console()),
				() -> assertEquals(List.of(
						REPORT_HEADER,
						"001,\"Pro, ject\"," + P1 + ",1",
						"001,\"Pro, ject\"," + P2 + ",2"), lines),
				() -> assertEquals(3, records.size()),
				() -> assertEquals(List.of("siteId", "projectId", "pathash", "globalId"), records.get(0).toList()),
				() -> assertEquals(List.of("001", "Pro, ject", P1, "1"), records.get(1).toList()),
				() -> assertEquals(List.of("001", "Pro, ject", P2, "2"), records.get(2).toList()));
	}

	@Test
	void pipeDelimitedCommaSiteAndInternalQuotesReportFourColumns() throws Exception {
		Files.write(input.resolve("hashes_001.txt"), List.of(
				PIPE_HEADER,
				includedRow("|", "00,1", "Pro, \"A\" ject", P1, 1),
				excludedRow("|", "00,1", "Pro, \"A\" ject", P2, 11)));

		Run load = run("--load");
		Run match = run("--match", "0");
		Run report = run("--report", "All");

		Path reportFile = singleReport();
		List<String> lines = Files.readAllLines(reportFile, StandardCharsets.UTF_8);
		List<CSVRecord> records = parseCsv(reportFile);

		assertAll(
				() -> assertEquals(0, load.exitCode(), load.console()),
				() -> assertEquals(0, match.exitCode(), match.console()),
				() -> assertEquals(0, report.exitCode(), report.console()),
				() -> assertEquals(List.of(
						REPORT_HEADER,
						"\"00,1\",\"Pro, \"\"A\"\" ject\"," + P1 + ",1",
						"\"00,1\",\"Pro, \"\"A\"\" ject\"," + P2 + ",2"), lines),
				() -> assertEquals(3, records.size()),
				() -> assertEquals(List.of("00,1", "Pro, \"A\" ject", P1, "1"), records.get(1).toList()),
				() -> assertEquals(List.of("00,1", "Pro, \"A\" ject", P2, "2"), records.get(2).toList()));
	}

	@Test
	void alreadyQuotedProjectFromDecryptKeepsExactReportLine() throws Exception {
		writeConfig(".csv");
		Files.write(input.resolve("hashes_001.csv"), List.of(
				CSV_HEADER,
				includedRow(",", "001", "\"#1 Study\"", P1, 1),
				excludedRow(",", "001", "\"#1 Study\"", P2, 11)));

		Run load = run("--load");
		Run match = run("--match", "0");
		Run report = run("--report", "All");

		Path reportFile = singleReport();
		List<String> lines = Files.readAllLines(reportFile, StandardCharsets.UTF_8);
		List<CSVRecord> records = parseCsv(reportFile);

		assertAll(
				() -> assertEquals(0, load.exitCode(), load.console()),
				() -> assertEquals(0, match.exitCode(), match.console()),
				() -> assertEquals(0, report.exitCode(), report.console()),
				() -> assertEquals(List.of(
						REPORT_HEADER,
						"001,\"#1 Study\"," + P1 + ",1",
						"001,\"#1 Study\"," + P2 + ",2"), lines),
				() -> assertEquals(3, records.size()),
				() -> assertEquals(List.of("001", "#1 Study", P1, "1"), records.get(1).toList()),
				() -> assertEquals(List.of("001", "#1 Study", P2, "2"), records.get(2).toList()));
	}

	@Test
	void namesWithoutCommasOrQuotesStayByteIdentical() throws Exception {
		Files.write(input.resolve("hashes_001.txt"), List.of(
				PIPE_HEADER,
				includedRow("|", "001", "Test", P1, 1),
				includedRow("|", "001", "#1 Study", P2, 21),
				includedRow("|", "001", "!x", P3, 41),
				includedRow("|", "001", " padded ", P4, 61),
				excludedRow("|", "001", "Test", P5, 81)));

		Run load = run("--load");
		Run match = run("--match", "0");
		Run report = run("--report", "All");

		Path reportFile = singleReport();
		List<String> lines = Files.readAllLines(reportFile, StandardCharsets.UTF_8);

		assertAll(
				() -> assertEquals(0, load.exitCode(), load.console()),
				() -> assertEquals(0, match.exitCode(), match.console()),
				() -> assertEquals(0, report.exitCode(), report.console()),
				() -> assertEquals(List.of(
						REPORT_HEADER,
						"001,Test," + P1 + ",1",
						"001,#1 Study," + P2 + ",2",
						"001,!x," + P3 + ",3",
						"001, padded ," + P4 + ",4",
						"001,Test," + P5 + ",5"), lines));
	}

	@Test
	void formatFieldHandlesAlreadyQuotedAndEdgeValues() {
		assertAll(
				() -> assertEquals("null", ReportLineFormat.formatField(null)),
				() -> assertEquals("", ReportLineFormat.formatField("")),
				() -> assertEquals("\"", ReportLineFormat.formatField("\"")),
				() -> assertEquals("\"\"", ReportLineFormat.formatField("\"\"")),
				() -> assertEquals("\"#1 Study\"", ReportLineFormat.formatField("\"#1 Study\"")),
				() -> assertEquals("\"#1 \"\"A\"\" Study\"", ReportLineFormat.formatField("\"#1 \"\"A\"\" Study\"")),
				() -> assertEquals("\"Pro, ject\"", ReportLineFormat.formatField("\"Pro, ject\"")),
				() -> assertEquals("\"Pro, \"\"A\"\" ject\"", ReportLineFormat.formatField("\"Pro, \"\"A\"\" ject\"")),
				() -> assertEquals("\"\"\"a\"\", \"\"b\"\"\"", ReportLineFormat.formatField("\"a\", \"b\"")),
				() -> assertEquals("\"\"\"Pro, ject\"", ReportLineFormat.formatField("\"Pro, ject")),
				() -> assertEquals("\"Pro, ject\"\"\"", ReportLineFormat.formatField("Pro, ject\"")),
				() -> assertEquals("a\"b", ReportLineFormat.formatField("a\"b")));
	}

	private void writeConfig(String suffix) throws Exception {
		Files.write(configFile, List.of(
				"InputFilesDirectory=%ProjectRoot%/data/input",
				"OutputFilesDirectory=%ProjectRoot%/data/output",
				"ProcessedFilesDirectory=%ProjectRoot%/data/processed",
				"DbDirectory=%ProjectRoot%/data/",
				"DbName=matching.db",
				"InputFileNamePrefix=hashes",
				"InputFileNameSuffix=" + suffix,
				"MatchingRules=0"));
	}

	private static String includedRow(String delim, String site, String project, String pidhash, int hashStart) {
		return site + delim + project + delim + pidhash + delim + hashRange(delim, hashStart, 10);
	}

	private static String excludedRow(String delim, String site, String project, String pidhash, int hashStart) {
		return site + delim + project + delim + pidhash + delim + hashRange(delim, hashStart, 2)
				+ delim + delim + delim + hashRange(delim, hashStart + 4, 6);
	}

	private static String hashRange(String delim, int start, int count) {
		return IntStream.range(start, start + count)
				.mapToObj(n -> String.format("%064X", n))
				.collect(Collectors.joining(delim));
	}

	private static List<CSVRecord> parseCsv(Path file) throws Exception {
		try (CSVParser parser = CSVParser.parse(file, StandardCharsets.UTF_8, CSVFormat.DEFAULT)) {
			return parser.getRecords();
		}
	}

	private Path singleReport() throws Exception {
		try (Stream<Path> files = Files.list(output)) {
			List<Path> found = files.toList();
			assertEquals(1, found.size(), "expected one report file: " + found);
			return found.get(0);
		}
	}

	private Run run(String... step) throws Exception {
		Path console = Files.createTempFile(root, "console", ".txt");
		List<String> command = new ArrayList<>(List.of(
				Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"-cp", System.getProperty("java.class.path"),
				GlobalMatchSqlite.class.getName(), "--directory", root.toString()));
		command.addAll(List.of(step));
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

	private void sql(String statementText) throws SQLException {
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database);
				Statement statement = db.createStatement()) {
			statement.execute(statementText);
		}
	}

	private void createSchema() throws Exception {
		String ddl;
		try (InputStream in = ReportQuotingTest.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
			ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		for (String statement : ddl.split(";")) {
			if (statement.trim().startsWith("CREATE")) {
				sql(statement);
			}
		}
	}
}
