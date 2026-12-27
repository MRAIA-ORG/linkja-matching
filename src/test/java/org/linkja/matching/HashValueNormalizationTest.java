package org.linkja.matching;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Checks that the load step reads NULL as an empty hash value in the exclusion
 * check, and that it stores each hash value in upper case. All values are invented.
 */
class HashValueNormalizationTest {

  private static final String P1 = "A1".repeat(32);
  private static final String P2 = "A2".repeat(32);
  private static final String SHARED = "AB".repeat(32);

  @TempDir
  Path root;
  private int nextFiller = 1;

  @BeforeEach
  void createProject() throws Exception {
    TwoProjectTestSupport.createProject(root, "0 | start");
  }

  @ParameterizedTest
  @CsvSource({
      "NULL, NULL, true",
      "NULL, '', true",
      "'', NULL, true",
      "'', '', true",
      "NULL, hash, false",
      "hash, NULL, false" })
  void aRowWithNoHash3AndNoHash4IsExcluded(String hash3, String hash4, boolean excluded) throws Exception {
    write("hashes_001.csv", row("001", P1, Map.of(3, cell(hash3), 4, cell(hash4))));

    load();

    assertAll(
        () -> assertEquals(excluded ? 0 : 1, stored("InclusionPatients").size()),
        () -> assertEquals(excluded ? 1 : 0, stored("ExclusionPatients").size()));
  }

  @Test
  void aRowWithNullHash3AndHash4DoesNotMatchAnotherSite() throws Exception {
    write("hashes_001.csv", row("001", P1, Map.of(1, SHARED)));
    write("hashes_002.csv", row("002", P2, Map.of(1, SHARED, 3, "NULL", 4, "NULL")));

    load();
    match(3);

    List<String[]> report = report();
    assertNotEquals(globalId(report, "001"), globalId(report, "002"));
  }

  /** Each rule joins a column of one site to a column of the other site. */
  @ParameterizedTest
  @CsvSource({ "0,1,1", "1,2,2", "2,4,4", "3,1,1", "4,1,2", "5,1,5", "6,1,9", "7,1,10", "8,3,3", "9,3,4", "10,3,6",
      "11,7,7", "12,8,8" })
  void eachRuleMatchesTwoLetterCases(int rule, int column, int matchToColumn) throws Exception {
    write("hashes_001.csv", row("001", P1, Map.of(column, SHARED)));
    write("hashes_002.csv", row("002", P2, Map.of(matchToColumn, small(SHARED))));

    load();
    match(rule);

    List<String[]> report = report();
    assertEquals(globalId(report, "001"), globalId(report, "002"));
  }

  @Test
  void oneIdInTwoLetterCasesIsOnePatientInTheReport() throws Exception {
    write("hashes_001.csv", row("001", P1, Map.of()), row("001", small(P1), Map.of()));

    load();
    match(3);

    List<String[]> report = report();
    assertAll(
        () -> assertEquals(List.of(P1, P1), report.stream().map(cells -> cells[2]).toList()),
        () -> assertEquals(1, report.stream().map(cells -> cells[3]).distinct().count()));
  }

  @Test
  void loadStoresEachKnownHashFormInUpperCase() throws Exception {
    String small = "ab".repeat(32);
    String capital = "CD".repeat(32);
    String smallLong = "ef".repeat(64);
    String capitalLong = "09AF".repeat(32);
    List<String> included = List.of(small, small, "", capital, "NULL", smallLong, capitalLong, "", "NULL", small,
        capital);
    List<String> excluded = List.of(capitalLong, "NULL", smallLong, "", "", capital, small, "", "NULL", "", capital);
    write("hashes_001.csv", "001,Proj," + String.join(",", included), "001,Proj," + String.join(",", excluded));

    load();

    assertAll(
        () -> assertEquals(List.of(upper(included)), stored("InclusionPatients")),
        () -> assertEquals(List.of(upper(excluded)), stored("ExclusionPatients")));
  }

  private static String cell(String name) {
    return name.equals("hash") ? SHARED : name;
  }

  private static String small(String value) {
    return value.toLowerCase(Locale.ROOT);
  }

  private static List<String> upper(List<String> values) {
    return values.stream().map(value -> value.toUpperCase(Locale.ROOT)).toList();
  }

  /** One input row. Each hash column that the test does not name gets its own value. */
  private String row(String site, String pidhash, Map<Integer, String> hashes) {
    List<String> cells = new ArrayList<>(List.of(site, "Proj", pidhash));
    for (int column = 1; column <= 10; column++) {
      cells.add(hashes.containsKey(column) ? hashes.get(column) : String.format("5%063X", nextFiller++));
    }
    return String.join(",", cells);
  }

  private void write(String fileName, String... rows) throws Exception {
    TwoProjectTestSupport.writeInput(root, fileName, rows);
  }

  private void load() {
    new GlobalMatchSqlite(root.toString(), 0).processInputFiles(1, "", "");
  }

  private void match(int rule) {
    new GlobalMatchSqlite(root.toString(), 0).runMatchRules(2, Collections.singletonList(rule));
  }

  /** The cells of each data line: site ID, project ID, PIDHASH and Global ID. */
  private List<String[]> report() throws Exception {
    new GlobalMatchSqlite(root.toString(), 0).createReport1("All");
    try (Stream<Path> files = Files.list(root.resolve("data/output"))) {
      return Files.readAllLines(files.findFirst().orElseThrow()).stream().skip(1).map(line -> line.split(","))
          .toList();
    }
  }

  private static String globalId(List<String[]> report, String site) {
    return report.stream().filter(cells -> cells[0].equals(site)).findFirst().orElseThrow()[3];
  }

  /** pidhash and hash1 to hash10 of each row, in insert order. */
  private List<List<String>> stored(String table) throws SQLException {
    List<List<String>> found = new ArrayList<>();
    try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("data/matching.db"));
        Statement statement = db.createStatement();
        ResultSet rows = statement.executeQuery("SELECT pidhash,hash1,hash2,hash3,hash4,hash5,hash6,hash7,"
            + "hash8,hash9,hash10 FROM " + table + " ORDER BY id")) {
      while (rows.next()) {
        List<String> row = new ArrayList<>();
        for (int column = 1; column <= 11; column++) {
          row.add(rows.getString(column));
        }
        found.add(row);
      }
    }
    return found;
  }
}
