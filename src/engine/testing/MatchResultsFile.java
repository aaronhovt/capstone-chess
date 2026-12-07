package engine.testing;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;

/**
 * Records the pairs of a match in a file as they finish, and reads a file
 * back to resume the match it records. The file holds a title line, a line naming the settings
 * that decide the games, and one line for each finished pair. A line left incomplete by a crash
 * is passed over when the file is read.
 *
 * @author Aaron Ho
 */
final class MatchResultsFile {

  /** The first line of a results file. */
  private static final String RESULTS_TITLE =
          "# SelfPlayMatch results: the settings, then one line per finished pair";

  /** The word starting the line of a results file that records the settings. */
  private static final String RESULTS_SETTINGS_WORD = "settings";

  /** The word starting each line of a results file that records a finished pair. */
  private static final String RESULTS_PAIR_WORD = "pair";

  /** The number of fields on a pair line of a results file, the leading word included. */
  private static final int RESULTS_PAIR_FIELDS = 16;

  /**
   * The number of fields on a pair line written before time losses were recorded, which is read
   * as a pair with no time losses.
   */
  private static final int RESULTS_PAIR_FIELDS_WITHOUT_TIME_LOSSES = 14;

  /** The file. */
  private final Path path;

  /** The writer each finished pair is appended through. */
  private final BufferedWriter writer;

  /** What the pairs the file already recorded when it was opened came to. */
  private final SelfPlayMatch.Accumulator accumulator;

  /** Whether the file recorded each pair when it was opened, indexed by pair. */
  private final boolean[] finished;

  /**
   * Creates a results file that has been opened for writing.
   *
   * @param path The file.
   * @param writer The writer each finished pair is appended through.
   * @param accumulator What the pairs the file already recorded came to.
   * @param finished Whether the file recorded each pair, indexed by pair.
   */
  private MatchResultsFile(final Path path, final BufferedWriter writer,
                           final SelfPlayMatch.Accumulator accumulator, final boolean[] finished) {
    this.path = path;
    this.writer = writer;
    this.accumulator = accumulator;
    this.finished = finished;
  }

  /**
   * Opens the results file a match records its pairs in. A fresh match renames any file already
   * at the path to its previous name and writes a new one. A resumed match reads the pairs the
   * file records, weighing the sequential test after each in the order the file records them,
   * reports what they came to, and appends to the file.
   *
   * @param settings The settings the match is played under.
   * @param pairs The number of pairs the match holds.
   * @return The opened results file.
   * @throws IOException If the file cannot be read, renamed or written.
   * @throws IllegalArgumentException If a resumed match has no results file, or the file was
   *                                  written under other settings.
   */
  static MatchResultsFile open(final MatchSettings settings, final int pairs)
          throws IOException {
    final Path path = Path.of(settings.resultsPath());
    final String settingsLine = RESULTS_SETTINGS_WORD + " " + fingerprint(settings);
    final SelfPlayMatch.Accumulator accumulator = new SelfPlayMatch.Accumulator();
    final boolean[] finished = new boolean[pairs];

    if (!settings.resume()) {
      if (path.getParent() != null) {
        Files.createDirectories(path.getParent());
      }
      if (Files.exists(path)) {
        Files.move(path, previousPath(path), StandardCopyOption.REPLACE_EXISTING);
      }
      final BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8);
      writer.write(RESULTS_TITLE);
      writer.newLine();
      writer.write(settingsLine);
      writer.newLine();
      writer.flush();
      return new MatchResultsFile(path, writer, accumulator, finished);
    }

    if (!Files.exists(path)) {
      throw new IllegalArgumentException("The results file " + path + " does not exist, so " +
              "there is no match to resume");
    }
    final String content = Files.readString(path, StandardCharsets.UTF_8);
    final List<String> fileLines = content.lines().toList();
    final String recorded = fileLines.stream()
            .filter(line -> line.startsWith(RESULTS_SETTINGS_WORD + " "))
            .findFirst()
            .orElse("none");
    if (!settingsLine.equals(recorded)) {
      throw new IllegalArgumentException("The results file " + path + " records a match " +
              "played under other settings, so it cannot be resumed." +
              System.lineSeparator() + "  recorded: " + recorded +
              System.lineSeparator() + "  given:    " + settingsLine);
    }

    int recordedPairs = 0;
    int skippedLines = 0;
    for (final String line : fileLines) {
      if (!line.startsWith(RESULTS_PAIR_WORD + " ")) {
        continue;
      }
      final SelfPlayMatch.PairResult result = parsePair(line, pairs, finished);
      if (result == null) {
        skippedLines++;
        continue;
      }
      accumulator.add(result);
      if (settings.sequentialTest() != null) {
        accumulator.settle(settings.sequentialTest());
      }
      recordedPairs++;
    }

    final BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8,
            StandardOpenOption.APPEND);
    if (!content.isEmpty() && !content.endsWith("\n")) {
      writer.newLine();
      writer.flush();
    }
    reportResumption(path, recordedPairs, skippedLines, accumulator,
            settings.sequentialTest());
    return new MatchResultsFile(path, writer, accumulator, finished);
  }

  /**
   * Reads one pair line, marking its pair finished.
   *
   * @param line The line to read.
   * @param pairs The number of pairs the match holds.
   * @param finished Whether each pair has already been read, indexed by pair.
   * @return What the pair came to, or {@code null} if the line is incomplete, names no pair of
   *         the match, or repeats a pair already read.
   */
  private static SelfPlayMatch.PairResult parsePair(final String line, final int pairs,
                                                    final boolean[] finished) {
    final String[] fields = line.trim().split(" ");
    if (fields.length != RESULTS_PAIR_FIELDS &&
            fields.length != RESULTS_PAIR_FIELDS_WITHOUT_TIME_LOSSES) {
      return null;
    }
    try {
      final int pair = Integer.parseInt(fields[1]);
      if (pair < 0 || pair >= pairs || finished[pair]) {
        return null;
      }
      final boolean timeLossesRecorded = fields.length == RESULTS_PAIR_FIELDS;
      final SelfPlayMatch.PairResult result = new SelfPlayMatch.PairResult(
              Integer.parseInt(fields[2]), Integer.parseInt(fields[3]), Integer.parseInt(fields[4]),
              Integer.parseInt(fields[5]), Integer.parseInt(fields[6]),
              timeLossesRecorded ? Integer.parseInt(fields[14]) : 0,
              timeLossesRecorded ? Integer.parseInt(fields[15]) : 0,
              parseTotals(fields, 8), parseTotals(fields, 11), Long.parseLong(fields[7]), null,
              List.of());
      finished[pair] = true;
      return result;
    } catch (final NumberFormatException exception) {
      return null;
    }
  }

  /**
   * Reads the search totals of one engine from the fields of a pair line.
   *
   * @param fields The fields of the line.
   * @param first The position of the first of the three fields holding the totals.
   * @return The search totals.
   * @throws NumberFormatException If a field is not a number.
   */
  private static MatchGame.SearchTotals parseTotals(final String[] fields, final int first) {
    final MatchGame.SearchTotals totals = new MatchGame.SearchTotals();
    totals.searches = Integer.parseInt(fields[first]);
    totals.depthSearches = Integer.parseInt(fields[first + 1]);
    totals.depth = Long.parseLong(fields[first + 2]);
    return totals;
  }

  /**
   * Reports what the pairs read back from a results file came to.
   *
   * @param path The file.
   * @param recordedPairs The number of pairs read back.
   * @param skippedLines The number of pair lines passed over.
   * @param accumulator What the pairs read back came to.
   * @param test The hypotheses the games are weighed between, or {@code null} if the match holds
   *     no test.
   */
  private static void reportResumption(final Path path, final int recordedPairs,
                                       final int skippedLines,
                                       final SelfPlayMatch.Accumulator accumulator,
                                       final MatchStatistics.SequentialTest test) {
    System.out.println("Resumed from " + path + ": " + recordedPairs + " pairs, " +
            accumulator.played + " games, A wins " + accumulator.engineAWins + ", B wins " +
            accumulator.engineBWins + ", drawn " + accumulator.draws +
            (skippedLines == 0 ? "" : ", " + skippedLines + " unreadable pair " +
                    (skippedLines == 1 ? "line" : "lines") + " passed over"));
    if (test != null && accumulator.played > 0) {
      final MatchStatistics statistics = new MatchStatistics(accumulator.engineAWins,
              accumulator.engineBWins, accumulator.draws);
      System.out.printf("  test    LLR %+.2f of %+.2f to %+.2f after %d games%n",
              statistics.logLikelihoodRatio(test), test.lowerBound(), test.upperBound(),
              statistics.games());
    }
    if (accumulator.settlement != null) {
      System.out.println("The recorded games settled the sequential test after " +
              accumulator.settlement.games() + " games, so no pair is played");
    }
    System.out.println();
  }

  /**
   * Appends one finished pair to the file and flushes it.
   *
   * @param pair The position of the pair's opening in the list of lines.
   * @param result What the games of the pair came to.
   * @throws IOException If the file cannot be written.
   */
  void record(final int pair, final SelfPlayMatch.PairResult result) throws IOException {
    final MatchGame.SearchTotals a = result.engineATotals();
    final MatchGame.SearchTotals b = result.engineBTotals();
    this.writer.write(String.format("%s %d %d %d %d %d %d %d %d %d %d %d %d %d %d %d",
            RESULTS_PAIR_WORD, pair, result.engineAWins(), result.engineBWins(), result.draws(),
            result.played(), result.adjudicated(), result.gameMillis(), a.searches,
            a.depthSearches, a.depth, b.searches, b.depthSearches, b.depth,
            result.engineATimeLosses(), result.engineBTimeLosses()));
    this.writer.newLine();
    this.writer.flush();
  }

  /**
   * Returns what the pairs the file recorded when it was opened came to. The accumulator is the
   * one the match goes on counting into.
   *
   * @return The accumulator.
   */
  SelfPlayMatch.Accumulator accumulator() {
    return this.accumulator;
  }

  /**
   * Returns whether the file recorded each pair when it was opened. The array is the one the
   * match reads.
   *
   * @return Whether each pair was recorded, indexed by pair.
   */
  boolean[] finished() {
    return this.finished;
  }

  /** Closes the file, reporting rather than throwing if it cannot be closed. */
  void close() {
    try {
      this.writer.close();
    } catch (final IOException exception) {
      System.out.println("The results file " + this.path + " could not be closed: " +
              exception.getMessage());
    }
  }

  /**
   * Names the settings that decide the games of a match, which a resumed match must share.
   *
   * @param settings The settings the match is played under.
   * @return The settings written out on one line.
   */
  private static String fingerprint(final MatchSettings settings) {
    final MatchStatistics.SequentialTest test = settings.sequentialTest();
    final String limits = settings.timeControl() != null ?
            "time-control " + settings.timeControl().description() :
            "limit-a " + settings.limitA().description() + " | " +
                    "limit-b " + settings.limitB().description();
    return String.join(" | ",
            "engine-a " + settings.engineACommand(),
            "engine-b " + settings.engineBCommand(),
            limits,
            "hash " + settings.tableSizeMB(),
            "threads " + settings.threadsA() + " " + settings.threadsB(),
            "book " + (settings.useBook() ? settings.bookPath() : "off"),
            "pairs " + settings.pairs(),
            "seed " + settings.seed(),
            "opening " + settings.openingIndex(),
            "plycap " + settings.plyCap(),
            "adjudication " + (settings.adjudicate() ?
                    settings.resignScore() + " " + settings.resignPlies() + " " +
                            settings.drawScore() + " " + settings.drawPlies() + " " +
                            settings.drawAfter() :
                    "off"),
            "test " + (test == null ? "off" :
                    test.nullElo() + " " + test.gainElo() + " " + test.falsePositiveRate() +
                            " " + test.falseNegativeRate()));
  }

  /**
   * Names the file an existing results file is renamed to when a fresh match starts: the same
   * name with ".previous" before its extension.
   *
   * @param path The results file.
   * @return The path it is renamed to.
   */
  private static Path previousPath(final Path path) {
    final String name = path.getFileName().toString();
    final int dot = name.lastIndexOf('.');
    return path.resolveSibling(dot > 0 ?
            name.substring(0, dot) + ".previous" + name.substring(dot) :
            name + ".previous");
  }
}
