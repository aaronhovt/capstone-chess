package engine.gui;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;

/**
 * Writes a game in Portable Game Notation: its tag pairs, a blank line, and its moves with move
 * numbers, wrapped at {@value #LINE_WIDTH} characters and ended by the game's result.
 *
 * @author Aaron Ho
 */
final class PgnWriter {

  /** The longest line of move text written, in characters. */
  static final int LINE_WIDTH = 80;

  /** Not instantiable. */
  private PgnWriter() {
  }

  /**
   * Returns a game in Portable Game Notation.
   *
   * @param tags The tag pairs, by name, in the order they are written. They must include
   *             "Result", whose value also ends the move text.
   * @param startPlyCount The ply count of the position the game starts from, which numbers the
   *                      moves.
   * @param moves The moves in standard algebraic notation, each with its check or mate sign.
   * @return The game, each line ended by a line feed.
   */
  static String write(final SequencedMap<String, String> tags, final int startPlyCount,
          final List<String> moves) {
    final StringBuilder text = new StringBuilder();
    for (final Map.Entry<String, String> tag : tags.entrySet()) {
      text.append('[').append(tag.getKey()).append(" \"").append(escape(tag.getValue()))
          .append("\"]\n");
    }
    text.append('\n');
    int lineLength = 0;
    for (int index = 0; index <= moves.size(); index++) {
      final String token;
      if (index == moves.size()) {
        token = tags.get("Result");
      } else {
        final int ply = startPlyCount + index;
        final int moveNumber = ply / 2 + 1;
        if (ply % 2 == 0) {
          token = moveNumber + ". " + moves.get(index);
        } else if (index == 0) {
          token = moveNumber + "... " + moves.get(index);
        } else {
          token = moves.get(index);
        }
      }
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
