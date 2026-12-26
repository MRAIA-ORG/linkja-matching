package org.linkja.matching;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Shared SQLite fixture for match rule, ID assignment, and report tests.
 * Uses {@link TwoProjectTestSupport} and reads {@code GlobalMatch} rows by
 * SQLite {@code id} so rows that share one {@code pidhash} stay distinct.
 */
final class MatchRuleTestSupport {

	private static final String INSERT_SQL =
			"INSERT INTO GlobalMatch (globalId,siteId,projectId,pidhash,"
					+ "hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10) "
					+ "VALUES (0,?,?,?,?,?,?,?,?,?,?,?,?,?)";

	private static final String INSERT_WITH_ID_SQL =
			"INSERT INTO GlobalMatch (id,globalId,siteId,projectId,pidhash,"
					+ "hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10) "
					+ "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";

	private static final String INSERT_EXCLUSION_SQL =
			"INSERT INTO ExclusionPatients (globalId,siteId,projectId,pidhash,"
					+ "hash1,hash2,hash3,hash4,hash5,hash6,hash7,hash8,hash9,hash10) "
					+ "VALUES (0,?,?,?,?,?,?,?,?,?,?,?,?,?)";

	private final Path root;
	private final Path database;
	private int nextUnique = 1;

	private MatchRuleTestSupport(Path root) {
		this.root = root;
		this.database = root.resolve("data/matching.db");
	}

	static MatchRuleTestSupport create(Path root, String seedLine) throws Exception {
		TwoProjectTestSupport.createProject(root, "0", seedLine);
		return new MatchRuleTestSupport(root);
	}

	/** 64 hex digits starting with '0' so it sorts before unique filler values. */
	static String hex(int value) {
		return String.format("%064X", value);
	}

	/** 64 hex digits starting with 'F' so it sorts after unique filler values. */
	static String highHex(int value) {
		return String.format("F%063X", value);
	}

	int insertRow(Map<Integer, String> hashOverrides) throws SQLException {
		return insertRow("001", "Proj", nextUniqueHex(), hashOverrides);
	}

	int insertRow(String siteId, String projectId, Map<Integer, String> hashOverrides) throws SQLException {
		return insertRow(siteId, projectId, nextUniqueHex(), hashOverrides);
	}

	int insertRow(String siteId, String projectId, String pidhash, Map<Integer, String> hashOverrides)
			throws SQLException {
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database);
				PreparedStatement insert = db.prepareStatement(INSERT_SQL);
				Statement idQuery = db.createStatement()) {
			insert.setString(1, siteId);
			insert.setString(2, projectId);
			insert.setString(3, pidhash);
			bindHashes(insert, 4, hashOverrides);
			insert.executeUpdate();
			try (ResultSet rs = idQuery.executeQuery("SELECT last_insert_rowid()")) {
				rs.next();
				return rs.getInt(1);
			}
		}
	}

	void insertRowWithId(int rowId, int globalId) throws SQLException {
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database);
				PreparedStatement insert = db.prepareStatement(INSERT_WITH_ID_SQL)) {
			insert.setInt(1, rowId);
			insert.setInt(2, globalId);
			insert.setString(3, "001");
			insert.setString(4, "Proj");
			insert.setString(5, nextUniqueHex());
			bindHashes(insert, 6, Map.of());
			insert.executeUpdate();
		}
	}

	void insertExclusion(String siteId, String projectId, String pidhash) throws SQLException {
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database);
				PreparedStatement insert = db.prepareStatement(INSERT_EXCLUSION_SQL)) {
			insert.setString(1, siteId);
			insert.setString(2, projectId);
			insert.setString(3, pidhash);
			// Empty hash3 and hash4 match the exclusion load rule in GlobalMatchSqlite.java line 293.
			bindHashes(insert, 4, Map.of(3, "", 4, ""));
			insert.executeUpdate();
		}
	}

	void runMatch(Integer... rules) {
		runMatchWithSeed(0, rules);
	}

	void runMatchWithSeed(int seedOverride, Integer... rules) {
		new GlobalMatchSqlite(root.toString(), seedOverride).runMatchRules(2, new ArrayList<>(List.of(rules)));
	}

	Path runReport(String site) throws IOException {
		new GlobalMatchSqlite(root.toString(), 0).createReport1(site);
		String prefix = "report1-" + site + "-";
		try (Stream<Path> files = Files.list(root.resolve("data/output"))) {
			List<Path> matches = files
					.filter(path -> {
						String name = path.getFileName().toString();
						return name.startsWith(prefix) && name.endsWith(".txt");
					})
					.toList();
			if (matches.size() != 1) {
				throw new IllegalStateException("expected one report for " + site + ", found " + matches);
			}
			return matches.get(0);
		}
	}

	List<String> outputFileNames() throws IOException {
		try (Stream<Path> files = Files.list(root.resolve("data/output"))) {
			return files.map(path -> path.getFileName().toString()).sorted().toList();
		}
	}

	int readSeed() throws IOException {
		String content = Files.readString(root.resolve("config/global-match-globalId.txt"), StandardCharsets.UTF_8);
		return Integer.parseInt(content.split("\\|")[0].trim());
	}

	Map<Integer, Integer> globalIdsByRowId() throws SQLException {
		Map<Integer, Integer> rows = new LinkedHashMap<>();
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database);
				Statement statement = db.createStatement();
				ResultSet rs = statement.executeQuery("SELECT id, globalId FROM GlobalMatch ORDER BY id")) {
			while (rs.next()) {
				rows.put(rs.getInt(1), rs.getInt(2));
			}
		}
		return rows;
	}

	private void bindHashes(PreparedStatement insert, int firstHashIndex, Map<Integer, String> hashOverrides)
			throws SQLException {
		for (int col = 1; col <= 10; col++) {
			String value = hashOverrides.containsKey(col) ? hashOverrides.get(col) : nextUniqueHex();
			insert.setString(firstHashIndex + col - 1, value);
		}
	}

	/** 64 hex digits starting with '5' so values never collide with hex() or highHex(). */
	private String nextUniqueHex() {
		return String.format("5%063X", nextUnique++);
	}
}
