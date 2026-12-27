package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;

/**
 * Checks the format of one report field and one report line, with no database and no report file.
 * {@link ReportQuotingTest} checks the full report.
 */
class ReportLineFormatTest {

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

	@Test
	void formatFieldQuotesALineBreak() {
		assertAll(
				() -> assertEquals("\"a\rb\"", ReportLineFormat.formatField("a\rb")),
				() -> assertEquals("\"a\nb\"", ReportLineFormat.formatField("a\nb")),
				() -> assertEquals("\"'=1\n=2\"", ReportLineFormat.formatField("=1\n=2")));
	}

	@Test
	void aLineFeedInANameKeepsOneRecord() throws Exception {
		String line = ReportLineFormat.formatRow("0\n1", "=1\n=2", "A1", 7);

		try (CSVParser parser = CSVParser.parse(line, CSVFormat.DEFAULT)) {
			List<CSVRecord> records = parser.getRecords();
			assertEquals(1, records.size(), line);
			assertEquals(List.of("0\n1", "'=1\n=2", "A1", "7"), records.get(0).toList());
		}
	}
}
