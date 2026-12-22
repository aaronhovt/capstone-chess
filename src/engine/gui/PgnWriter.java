package engine.gui;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;

/**
 * Writes a game in Portable Game Notation: its tag pairs, a blank line, and its moves with move
 * numbers and its side lines in brackets, wrapped at {@value #LINE_WIDTH} characters and ended by
 * the game's result.
 *
 * @author Aaron Ho
 */
final class PgnWriter {

  /** The longest line of move text written, in characters. */
  static final int LINE_WIDTH = 80;

  /** The value of a Date tag when the date is not known. */
  private static final String UNKNOWN_DATE = "????.??.??";

  /** The results of a game that has ended. */
  private static final List<String> FINAL_RESULTS = List.of("1-0", "0-1", "1/2-1/2");

  /** Not instantiable. */
  private PgnWriter() {
  }

  /**
   * Returns a game in Portable Game Notation.
   *
   * @param tags The tag pairs, by name, in the order they are written. They must include
   *             "Result", whose value also ends the move text.
   * @param tree The moves of the game and its side lines.
   * @return The game, each line ended by a line feed.
   */
  static String write(final SequencedMap<String, String> tags, final MoveTree tree) {
    final StringBuilder text = new StringBuilder();
    for (final Map.Entry<String, String> tag : tags.entrySet()) {
      text.append('[').append(tag.getKey()).append(" \"").append(escape(tag.getValue()))
          .append("\"]\n");
    }
    text.append('\n');
    final List<String> tokens = new ArrayList<>();
    addLine(tokens, tree.getStartPlyCount(), tree.getStart().getFirstReply());
    tokens.add(tags.get("Result"));
    int lineLength = 0;
    for (final String token : tokens) {
      if (lineLength > 0 && lineLength + 1 + token.length() > LINE_WIDTH) {
        text.append('\n');
        lineLength = 0;
      } else if (lineLength > 0) {
        text.append(' ');
        lineLength++;
      }
      text.append(token);
      lineLength += token.length();
    }
    return text.append('\n').toString();
  }

  /**
   * Adds the moves of a line as they are written, each side line that leaves it in brackets after
   * the move it replaces. White's moves have their move number before them, and so does a Black
   * move that begins the line or follows a bracket, with "..." after the number.
   *
   * @param tokens The list the moves are added to, each with its number and brackets.
   * @param startPlyCount The ply count of the position the game starts from.
   * @param first The first move of the line, or {@code null} for a line with no moves.
   */
  private static void addLine(final List<String> tokens, final int startPlyCount,
          final MoveTree.Node first) {
    boolean numbered = true;
    for (MoveTree.Node node = first; node != null; node = node.getFirstReply()) {
      final int ply = startPlyCount + node.getDepth() - 1;
      final int moveNumber = ply / 2 + 1;
      if (ply % 2 == 0) {
        tokens.add(moveNumber + ". " + node.getNotation());
      } else {
        tokens.add((numbered ? moveNumber + "... " : "") + node.getNotation());
      }
      numbered = false;
      if (node == node.getParent().getFirstReply()) {
        for (final MoveTree.Node side : node.getParent().getSideReplies()) {
          final int opening = tokens.size();
          addLine(tokens, startPlyCount, side);
          tokens.set(opening, "(" + tokens.get(opening));
          tokens.set(tokens.size() - 1, tokens.getLast() + ")");
          numbered = true;
        }
      }
    }
  }

  /**
   * Returns the tags to write for a game that was loaded: the seven standard tags, unknown where
   * the game had none, followed, if its moves are still those loaded, by its other tags in the
   * order loaded. The Result tag is the one loaded if the moves are still those loaded and it
   * gives the result of a game that has ended, and otherwise the result given. SetUp and FEN tags
   * are left out, for the caller to add.
   *
   * @param loaded The tags the game was loaded with, by name.
   * @param sameMoves Whether the game's moves are still those it was loaded with.
   * @param result The result of the position at the end of the game's moves.
   * @return The tags, by name, in the order they are to be written.
   */
  static SequencedMap<String, String> loadedTags(final Map<String, String> loaded,
          final boolean sameMoves, final String result) {
    final SequencedMap<String, String> tags = new LinkedHashMap<>();
    tags.put("Event", loaded.getOrDefault("Event", "?"));
    tags.put("Site", loaded.getOrDefault("Site", "?"));
    tags.put("Date", loaded.getOrDefault("Date", UNKNOWN_DATE));
    tags.put("Round", loaded.getOrDefault("Round", "?"));
    tags.put("White", loaded.getOrDefault("White", "?"));
    tags.put("Black", loaded.getOrDefault("Black", "?"));
    final String loadedResult = loaded.getOrDefault("Result", "*");
    tags.put("Result",
            sameMoves && FINAL_RESULTS.contains(loadedResult) ? loadedResult : result);
    if (sameMoves) {
      loaded.forEach(tags::putIfAbsent);
      tags.remove("SetUp");
      tags.remove("FEN");
    }
    return tags;
  }

  /**
   * Returns the value of a TimeControl tag for a clock with the given starting time and
   * increment, as "300+3": seconds on the clock, a plus sign and seconds added per move, each
   * written without trailing zeros.
   *
   * @param startMillis The milliseconds on each clock at the start.
   * @param incrementMillis The milliseconds added to a clock after each move.
   * @return The tag value.
   */
  static String timeControl(final long startMillis, final long incrementMillis) {
    return seconds(startMillis) + "+" + seconds(incrementMillis);
  }

  /**
   * Returns a number of milliseconds as seconds, without trailing zeros.
   *
   * @param millis The milliseconds.
   * @return The seconds, as "3" or "2.5".
   */
  private static String seconds(final long millis) {
    return BigDecimal.valueOf(millis, 3).stripTrailingZeros().toPlainString();
  }

  /**
   * Returns a tag value with each backslash and double quote preceded by a backslash.
   *
   * @param value The tag value.
   * @return The escaped value.
   */
  private static String escape(final String value) {
    return value.replace("\\", "\\\\").replace("\"", "\\\"");
  }
}
