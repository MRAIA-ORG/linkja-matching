package org.linkja.matching;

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

/**
 * Shared project setup, input CSV writing, and SQLite row-reading helpers for
 * tests that run {@link GlobalMatchSqlite} in temporary project directories.
 */
final class TwoProjectTestSupport {

	private static final String HEADER = "siteid,projectid,PIDHASH,hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10";

	private TwoProjectTestSupport() {
	}

	static Path createProject(Path projectRoot, String seedLine) throws Exception {
		return createProject(projectRoot, "0", seedLine);
	}

	static Path createProject(Path projectRoot, String matchingRules, String seedLine) throws Exception {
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
				"MatchingRules=" + matchingRules));
		if (seedLine != null) {
			Files.write(config.resolve("global-match-globalId.txt"), List.of(seedLine));
		}
		createTables(data.resolve("matching.db"));
		return projectRoot;
	}

	static void writeInput(Path projectRoot, String fileName, String... rows) throws IOException {
		List<String> lines = new ArrayList<>();
		lines.add(HEADER);
		lines.addAll(List.of(rows));
		Files.write(projectRoot.resolve("data/input").resolve(fileName), lines);
	}

	static String row(String site, String project, String pid, String hash1, String hash4) {
		return site + "," + project + "," + pid + "," + hash1 + ",,," + hash4 + ",,,,,,";
	}

	static Map<String, Integer> globalMatchRows(Path dbPath) throws SQLException {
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

	private static void createTables(Path dbFile) throws Exception {
		String ddl;
		try (InputStream in = TwoProjectTestSupport.class.getResourceAsStream("/GlobalMatchDDL-v2.txt")) {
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
