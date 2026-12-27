package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * Checks report line quoting for site IDs and project IDs.
 * Values with commas or an unquoted leading double quote get CSV quotes.
 * Names that start with a formula character get a single quote.
 * Other valid quoted names and plain names stay unchanged.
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
	private static final String P6 = "C6".repeat(32);
	private static final String P7 = "C7".repeat(32);

	@TempDir
	Path root;
	private Path input;
	private Path output;
	private Path configFile;

	private record Run(int exitCode, String console) {
	}

	@BeforeEach
	void createProject() throws Exception {
		TwoProjectTestSupport.createProject(root, "0 | start");
		input = root.resolve("data/input");
		output = root.resolve("data/output");
		configFile = root.resolve("config/global-match.properties");
		writeConfig(".txt");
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
	void pipeDelimitedLeadingQuoteNamesLoadMatchAndReportValidCsv() throws Exception {
		Files.write(input.resolve("hashes_001.txt"), List.of(
				PIPE_HEADER,
				includedRow("|", "001", "\"Study", P1, 1),
				includedRow("|", "001", "\"", P2, 21),
				includedRow("|", "001", "\"\"Study", P3, 41),
				includedRow("|", "001", "\"A\" Study", P4, 61),
				excludedRow("|", "\"001", "\"A\" Study", P5, 81)));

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
						"001,\"\"\"Study\"," + P1 + ",1",
						"001,\"\"\"\"," + P2 + ",2",
						"001,\"\"\"\"\"Study\"," + P3 + ",3",
						"001,\"\"\"A\"\" Study\"," + P4 + ",4",
						"\"\"\"001\",\"\"\"A\"\" Study\"," + P5 + ",5"), lines),
				() -> assertEquals(6, records.size()),
				() -> assertEquals(List.of("001", "\"Study", P1, "1"), records.get(1).toList()),
				() -> assertEquals(List.of("001", "\"", P2, "2"), records.get(2).toList()),
				() -> assertEquals(List.of("001", "\"\"Study", P3, "3"), records.get(3).toList()),
				() -> assertEquals(List.of("001", "\"A\" Study", P4, "4"), records.get(4).toList()),
				() -> assertEquals(List.of("\"001", "\"A\" Study", P5, "5"), records.get(5).toList()));
	}

	@Test
	void namesWithoutCommasOrLeadingQuotesStayByteIdentical() throws Exception {
		Files.write(input.resolve("hashes_001.txt"), List.of(
				PIPE_HEADER,
				includedRow("|", "001", "Test", P1, 1),
				includedRow("|", "001", "#1 Study", P2, 21),
				includedRow("|", "001", "!x", P3, 41),
				includedRow("|", "001", " padded ", P4, 61),
				includedRow("|", "001", "a\"b", P5, 81),
				includedRow("|", "001", "Study\"", P6, 101),
				excludedRow("|", "001", "Test", P7, 121)));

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
						"001,a\"b," + P5 + ",5",
						"001,Study\"," + P6 + ",6",
						"001,Test," + P7 + ",7"), lines));
	}

	@Test
	void formatFieldHandlesAlreadyQuotedAndEdgeValues() {
		assertAll(
				() -> assertEquals("null", ReportLineFormat.formatField(null)),
				() -> assertEquals("", ReportLineFormat.formatField("")),
				() -> assertEquals("\"\"\"\"", ReportLineFormat.formatField("\"")),
				() -> assertEquals("\"\"", ReportLineFormat.formatField("\"\"")),
				() -> assertEquals("\"\"\"Study\"", ReportLineFormat.formatField("\"Study")),
				() -> assertEquals("\"\"\"\"\"Study\"", ReportLineFormat.formatField("\"\"Study")),
				() -> assertEquals("\"\"\"A\"\" Study\"", ReportLineFormat.formatField("\"A\" Study")),
				() -> assertEquals("\"\"\"A\"\"B\"\"\"", ReportLineFormat.formatField("\"A\"B\"")),
				() -> assertEquals("\"#1 Study\"", ReportLineFormat.formatField("\"#1 Study\"")),
				() -> assertEquals("\"#1 \"\"A\"\" Study\"", ReportLineFormat.formatField("\"#1 \"\"A\"\" Study\"")),
				() -> assertEquals("\"Pro, ject\"", ReportLineFormat.formatField("\"Pro, ject\"")),
				() -> assertEquals("\"Pro, \"\"A\"\" ject\"", ReportLineFormat.formatField("\"Pro, \"\"A\"\" ject\"")),
				() -> assertEquals("\"\"\"a\"\", \"\"b\"\"\"", ReportLineFormat.formatField("\"a\", \"b\"")),
				() -> assertEquals("\"\"\"x, 5\"\"\"\"\"", ReportLineFormat.formatField("\"x, 5\"\"")),
				() -> assertEquals("\"\"\"Pro, ject\"", ReportLineFormat.formatField("\"Pro, ject")),
				() -> assertEquals("\"Pro, ject\"\"\"", ReportLineFormat.formatField("Pro, ject\"")),
				() -> assertEquals("Test", ReportLineFormat.formatField("Test")),
				() -> assertEquals("#1 Study", ReportLineFormat.formatField("#1 Study")),
				() -> assertEquals("!x", ReportLineFormat.formatField("!x")),
				() -> assertEquals(" padded ", ReportLineFormat.formatField(" padded ")),
				() -> assertEquals("a\"b", ReportLineFormat.formatField("a\"b")),
				() -> assertEquals("Study\"", ReportLineFormat.formatField("Study\"")));
	}

	@Test
	void formulaStartNamesGetSingleQuoteInMatchedAndExcludedRows() throws Exception {
		Files.write(input.resolve("hashes_001.txt"), List.of(
				PIPE_HEADER,
				includedRow("|", "-01", "=1+1", P1, 1),
				includedRow("|", "-01", "\"@A, B\"", P2, 21),
				excludedRow("|", "-01", "+A, B", P3, 41)));

		Run load = run("--load");
		Run match = run("--match", "0");
		Run report = run("--report", "-01");

		Path reportFile = singleReport();
		List<String> lines = Files.readAllLines(reportFile, StandardCharsets.UTF_8);
		List<CSVRecord> records = parseCsv(reportFile);

		assertAll(
				() -> assertEquals(0, load.exitCode(), load.console()),
				() -> assertEquals(0, match.exitCode(), match.console()),
				() -> assertEquals(0, report.exitCode(), report.console()),
				() -> assertEquals(List.of(
						REPORT_HEADER,
						"'-01,'=1+1," + P1 + ",1",
						"'-01,\"'@A, B\"," + P2 + ",2",
						"'-01,\"'+A, B\"," + P3 + ",3"), lines),
				() -> assertEquals(4, records.size()),
				() -> assertEquals(List.of("'-01", "'=1+1", P1, "1"), records.get(1).toList()),
				() -> assertEquals(List.of("'-01", "'@A, B", P2, "2"), records.get(2).toList()),
				() -> assertEquals(List.of("'-01", "'+A, B", P3, "3"), records.get(3).toList()));
	}

	@Test
	void formatFieldPutsSingleQuoteBeforeFormulaStart() {
		assertAll(
				() -> assertEquals("'=", ReportLineFormat.formatField("=")),
				() -> assertEquals("'=1+1", ReportLineFormat.formatField("=1+1")),
				() -> assertEquals("'+1", ReportLineFormat.formatField("+1")),
				() -> assertEquals("'-01", ReportLineFormat.formatField("-01")),
				() -> assertEquals("'@A", ReportLineFormat.formatField("@A")),
				() -> assertEquals("'\t=1", ReportLineFormat.formatField("\t=1")),
				() -> assertEquals("\"'\r=1\"", ReportLineFormat.formatField("\r=1")),
				() -> assertEquals("\"'=1\r=2\"", ReportLineFormat.formatField("=1\r=2")),
				() -> assertEquals("\"'=1,2\"", ReportLineFormat.formatField("=1,2")),
				() -> assertEquals("'=\"A\"", ReportLineFormat.formatField("=\"A\"")),
				() -> assertEquals("\"'=1\"", ReportLineFormat.formatField("\"=1\"")),
				() -> assertEquals("\"'+1\"", ReportLineFormat.formatField("\"+1\"")),
				() -> assertEquals("\"'-1\"", ReportLineFormat.formatField("\"-1\"")),
				() -> assertEquals("\"'@A\"", ReportLineFormat.formatField("\"@A\"")),
				() -> assertEquals("\"'\t=1\"", ReportLineFormat.formatField("\"\t=1\"")),
				() -> assertEquals("\"'\r=1\"", ReportLineFormat.formatField("\"\r=1\"")));
	}

	@Test
	void formatFieldKeepsNamesWithFormulaCharacterInOtherPlaces() {
		assertAll(
				() -> assertEquals("A-1", ReportLineFormat.formatField("A-1")),
				() -> assertEquals("A=1", ReportLineFormat.formatField("A=1")),
				() -> assertEquals(" =1", ReportLineFormat.formatField(" =1")),
				() -> assertEquals("'=1", ReportLineFormat.formatField("'=1")),
				() -> assertEquals("\"A-1\"", ReportLineFormat.formatField("\"A-1\"")),
				() -> assertEquals("\"'=1\"", ReportLineFormat.formatField("\"'=1\"")),
				() -> assertEquals("\"\"\"=1\"", ReportLineFormat.formatField("\"=1")));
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
}
