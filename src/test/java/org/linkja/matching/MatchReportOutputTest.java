package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end match-to-report tests for {@link GlobalMatchSqlite#createReport1}:
 * per-site filtering, {@code All} reports, shared cross-site IDs, exclusion
 * rows, seed continuity, and temporary file cleanup.
 */
class MatchReportOutputTest {

	private static final String HEADER = "siteId,projectId,pathash,globalId";

	@TempDir
	Path root;

	private record Dataset(
			String aliasPid,
			String matchPid1,
			String matchPid2,
			String unmatchedPid1,
			String unmatchedPid2,
			String exclPid1,
			String exclPid2) {
	}

	@Test
	void perSiteReportFiltersSiteRowsAppendsSiteExclusionAndAdvancesSeed() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		Dataset data = populateMultiSiteDataset(support);
		support.runMatch(3);
		int seedAfterMatch = support.readSeed();

		Path report = support.runReport("001");
		List<String> lines = Files.readAllLines(report, StandardCharsets.UTF_8);
		List<String> outputFiles = support.outputFileNames();
		int seedAfterReport = support.readSeed();

		assertAll(
				() -> assertEquals(103, seedAfterMatch, "match step should end at seed 103"),
				() -> assertEquals(1, outputFiles.size(), "expected one output file: " + outputFiles),
				() -> assertTrue(report.getFileName().toString().startsWith("report1-001-"),
						"unexpected per-site report name: " + report.getFileName()),
				() -> assertTrue(outputFiles.stream().noneMatch(name -> name.endsWith(".tmp")),
						"no .tmp files should remain: " + outputFiles),
				() -> assertEquals(List.of(
						HEADER,
						"001,ProjA," + data.aliasPid() + ",1",
						"001,ProjA," + data.aliasPid() + ",1",
						"001,ProjA," + data.matchPid1() + ",101",
						"001,ProjA," + data.unmatchedPid1() + ",102",
						"001,ProjA," + data.exclPid1() + ",104"), lines),
				() -> assertTrue(lines.stream().noneMatch(line -> line.startsWith("002,")),
						"site 002 rows should be excluded: " + lines),
				() -> assertEquals(104, seedAfterReport, "seed should advance by 1 for site 001 exclusion"));
	}

	@Test
	void allReportEmitsBothSitesSharedCrossSiteIdAndSequentialExclusions() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		Dataset data = populateMultiSiteDataset(support);
		support.runMatch(3);

		Path report = support.runReport("All");
		List<String> lines = Files.readAllLines(report, StandardCharsets.UTF_8);
		List<String> outputFiles = support.outputFileNames();
		int seedAfterReport = support.readSeed();

		assertAll(
				() -> assertEquals(1, outputFiles.size(), "expected one output file: " + outputFiles),
				() -> assertTrue(report.getFileName().toString().startsWith("report1-All-"),
						"unexpected All report name: " + report.getFileName()),
				() -> assertTrue(outputFiles.stream().noneMatch(name -> name.endsWith(".tmp")),
						"no .tmp files should remain: " + outputFiles),
				() -> assertEquals(List.of(
						HEADER,
						"001,ProjA," + data.aliasPid() + ",1",
						"001,ProjA," + data.aliasPid() + ",1",
						"001,ProjA," + data.matchPid1() + ",101",
						"002,ProjB," + data.matchPid2() + ",101",
						"001,ProjA," + data.unmatchedPid1() + ",102",
						"002,ProjB," + data.unmatchedPid2() + ",103",
						"001,ProjA," + data.exclPid1() + ",104",
						"002,ProjB," + data.exclPid2() + ",105"), lines),
				() -> assertEquals(globalIdOf(lines.get(3)), globalIdOf(lines.get(4)),
						"cross-site matched rows should share Global ID: " + lines),
				() -> assertEquals(6, Stream.of(
						globalIdOf(lines.get(1)),
						globalIdOf(lines.get(3)),
						globalIdOf(lines.get(5)),
						globalIdOf(lines.get(6)),
						globalIdOf(lines.get(7)),
						globalIdOf(lines.get(8))).distinct().count(),
						"alias, matched, unmatched, and exclusion groups should have 6 distinct IDs: " + lines),
				() -> assertEquals(105, seedAfterReport, "seed should advance by 2 for both exclusions"));
	}

	@Test
	void seedContinuesFromMatchAcrossPerSiteAndAllReports() throws Exception {
		MatchRuleTestSupport support = MatchRuleTestSupport.create(root, "0 | start");
		Dataset data = populateMultiSiteDataset(support);
		support.runMatch(3);
		int matchSeed = support.readSeed();

		Path siteReport = support.runReport("001");
		int seedAfterSite = support.readSeed();
		Path allReport = support.runReport("All");
		int seedAfterAll = support.readSeed();

		List<String> siteLines = Files.readAllLines(siteReport, StandardCharsets.UTF_8);
		List<String> allLines = Files.readAllLines(allReport, StandardCharsets.UTF_8);
		List<String> outputFiles = support.outputFileNames();

		int siteExclId = globalIdOf(siteLines.get(siteLines.size() - 1));
		int allExcl1Id = globalIdOf(allLines.get(allLines.size() - 2));
		int allExcl2Id = globalIdOf(allLines.get(allLines.size() - 1));

		assertAll(
				() -> assertEquals("001,ProjA," + data.exclPid1() + "," + (matchSeed + 1),
						siteLines.get(siteLines.size() - 1)),
				() -> assertEquals(matchSeed + 1, seedAfterSite, "site 001 report should save N + 1"),
				() -> assertEquals("001,ProjA," + data.exclPid1() + "," + (matchSeed + 2),
						allLines.get(allLines.size() - 2)),
				() -> assertEquals("002,ProjB," + data.exclPid2() + "," + (matchSeed + 3),
						allLines.get(allLines.size() - 1)),
				() -> assertEquals(matchSeed + 3, seedAfterAll, "All report should save N + 3"),
				() -> assertEquals(3, Stream.of(siteExclId, allExcl1Id, allExcl2Id).distinct().count(),
						"sequential exclusion IDs should all be distinct"),
				() -> assertEquals(2, outputFiles.size(), "expected per-site and All reports: " + outputFiles),
				() -> assertTrue(outputFiles.stream().noneMatch(name -> name.endsWith(".tmp")),
						"no .tmp files should remain: " + outputFiles));
	}

	private static Dataset populateMultiSiteDataset(MatchRuleTestSupport support) throws SQLException {
		Dataset data = new Dataset(
				MatchRuleTestSupport.hex(101),
				MatchRuleTestSupport.hex(102),
				MatchRuleTestSupport.hex(103),
				MatchRuleTestSupport.hex(104),
				MatchRuleTestSupport.hex(105),
				MatchRuleTestSupport.hex(106),
				MatchRuleTestSupport.hex(107));
		String sharedHash = MatchRuleTestSupport.hex(200);

		support.insertRow("001", "ProjA", data.aliasPid(), Map.of());
		support.insertRow("001", "ProjA", data.aliasPid(), Map.of());
		support.insertRow("001", "ProjA", data.matchPid1(), Map.of(1, sharedHash));
		support.insertRow("002", "ProjB", data.matchPid2(), Map.of(1, sharedHash));
		support.insertRow("001", "ProjA", data.unmatchedPid1(), Map.of());
		support.insertRow("002", "ProjB", data.unmatchedPid2(), Map.of());
		support.insertExclusion("001", "ProjA", data.exclPid1());
		support.insertExclusion("002", "ProjB", data.exclPid2());
		return data;
	}

	private static int globalIdOf(String reportLine) {
		String[] cells = reportLine.split(",");
		return Integer.parseInt(cells[3]);
	}
}
