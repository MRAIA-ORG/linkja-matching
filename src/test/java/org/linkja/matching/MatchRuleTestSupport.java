package org.linkja.matching;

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

/**
 * Shared SQLite fixture for match rule tests. Builds on
 * {@link TwoProjectTestSupport} and reads {@code GlobalMatch} rows by SQLite
 * {@code id} so rows that share one {@code pidhash} stay distinct.
 */
final class MatchRuleTestSupport {

	private static final String INSERT_SQL =
			"INSERT INTO GlobalMatch (globalId,siteId,projectId,pidhash,"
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
		return insertRow("001", "Proj", hashOverrides);
	}

	int insertRow(String siteId, String projectId, Map<Integer, String> hashOverrides) throws SQLException {
		try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + database);
				PreparedStatement insert = db.prepareStatement(INSERT_SQL);
				Statement idQuery = db.createStatement()) {
			insert.setString(1, siteId);
			insert.setString(2, projectId);
			insert.setString(3, nextUniqueHex());
			for (int col = 1; col <= 10; col++) {
				String value = hashOverrides.containsKey(col) ? hashOverrides.get(col) : nextUniqueHex();
				insert.setString(3 + col, value);
			}
			insert.executeUpdate();
			try (ResultSet rs = idQuery.executeQuery("SELECT last_insert_rowid()")) {
				rs.next();
				return rs.getInt(1);
			}
		}
	}

	void runMatch(Integer... rules) {
		new GlobalMatchSqlite(root.toString(), 0).runMatchRules(2, new ArrayList<>(List.of(rules)));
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

	/** 64 hex digits starting with '5' so values never collide with hex() or highHex(). */
	private String nextUniqueHex() {
		return String.format("5%063X", nextUnique++);
	}
}
