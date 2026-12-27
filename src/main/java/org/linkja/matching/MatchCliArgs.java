package org.linkja.matching;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The command line of the load, match and report steps. {@link #parse} reads all arguments before a step starts,
 * and refuses each argument that it cannot use. It reads no file and changes no data.
 *
 * @param projectRoot the project folder, or an empty text
 * @param step 1 = load, 2 = match, 3 = report
 * @param matchRules the rules of --match, or an empty list to use the rules in the config file
 * @param prefix the start of the input file names, or an empty text
 * @param suffix the end of the input file names, or an empty text
 * @param site the site ID of --report
 * @param seed the value of --seed, or 0 to use the seed file
 */
record MatchCliArgs(String projectRoot, int step, List<Integer> matchRules, String prefix, String suffix,
    String site, int seed) {

  static final int LOAD = 1;
  static final int MATCH = 2;
  static final int REPORT = 3;
  static final String USAGE = "Valid params: --directory <project folder>, and one step:"
      + " --load [--prefix <text>] [--suffix <text>], --match <rules, e.g. 0,3> or --report <site ID or All>."
      + " Optional: --seed <number>. The step numbers 1 (load) and 2 (match, rules from the config file) also work.";

  private static final Set<String> OPTIONS_WITH_VALUE = Set.of("--directory", "--match", "--prefix", "--suffix",
      "--report", "--seed");

  /** Throws IllegalArgumentException, with a message for the user, for an argument that it cannot use. */
  static MatchCliArgs parse(String[] args) {
    String projectRoot = "";
    int step = 0;
    List<Integer> matchRules = List.of();
    String prefix = "";
    String suffix = "";
    String site = "";
    int seed = 0;
    for (int i = 0; i < args.length; i++) {
      String option = args[i].toLowerCase(Locale.ROOT);
      String value = OPTIONS_WITH_VALUE.contains(option) ? valueAfter(args, i++) : null;
      switch (option) {
        case "--directory" -> projectRoot = notEmpty(option, value);
        case "--prefix" -> prefix = value;
        case "--suffix" -> suffix = value;
        case "--seed" -> seed = SeedCheck.parseSeed("--seed value", value);
        case "--load", "1" -> step = onlyStep(step, LOAD);
        case "2" -> step = onlyStep(step, MATCH); // keeps the rules of an earlier --match
        case "--match" -> {
          step = onlyStep(step, MATCH);
          matchRules = parseRules(value);
        }
        case "--report" -> {
          step = onlyStep(step, REPORT);
          site = notEmpty(option, value);
        }
        default -> {
          if (option.startsWith("--") || !(option.contains("/") || option.contains("\\"))) {
            throw invalid("argument: \"" + args[i] + "\" is not a known option");
          }
          projectRoot = args[i];
        }
      }
    }
    if (step == 0) {
      throw invalid("command: no step is given");
    }
    return new MatchCliArgs(projectRoot, step, matchRules, prefix, suffix, site, seed);
  }

  /** The value of the option at this index. The name of a different option is not a value. */
  private static String valueAfter(String[] args, int index) {
    if (index + 1 == args.length || isOption(args[index + 1])) {
      throw invalid("argument: " + args[index] + " needs a value after it");
    }
    return args[index + 1];
  }

  private static String notEmpty(String option, String value) {
    if (value.isEmpty()) {
      throw invalid("argument: the value after " + option + " is empty");
    }
    return value;
  }

  private static boolean isOption(String arg) {
    String option = arg.toLowerCase(Locale.ROOT);
    return option.equals("--load") || OPTIONS_WITH_VALUE.contains(option);
  }

  private static int onlyStep(int earlier, int step) {
    if (earlier != 0 && earlier != step) {
      throw invalid("command: more than one step is given. Run each step in its own command");
    }
    return step;
  }

  private static List<Integer> parseRules(String value) {
    List<Integer> rules = new ArrayList<>();
    for (String text : value.split(",", -1)) {
      try {
        rules.add(Integer.valueOf(text));
      } catch (NumberFormatException notANumber) {
        throw invalidRules(value);
      }
    }
    if (!GlobalMatchSqlite.matchRule.keySet().containsAll(rules)) {
      throw invalidRules(value);
    }
    return rules;
  }

  private static IllegalArgumentException invalidRules(String value) {
    return invalid("--match value: \"" + value + "\" (enter rule numbers from 0 to "
        + (GlobalMatchSqlite.matchRule.size() - 1) + " with commas and no spaces, e.g. 0,3)");
  }

  private static IllegalArgumentException invalid(String problem) {
    return new IllegalArgumentException("Invalid " + problem + ". " + USAGE);
  }
}
