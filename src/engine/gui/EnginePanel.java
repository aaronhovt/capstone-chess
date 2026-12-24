package engine.gui;

import engine.search.AlphaBeta;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The strip along the bottom of the window that shows the computer's latest finished iteration, or
 * that its latest move came from the opening book. An iteration is shown as a row of figures giving
 * the depth, the nodes searched, the speed and the time, and below it one row for each line the
 * search finds, each giving the line's score and its moves in move list notation. While the
 * evaluation is hidden the line rows are left empty. A Move now button at the right end is enabled
 * only while the computer is searching for a move to play. Every method must be called on the event
 * dispatch thread.
 *
 * @author Aaron Ho
 */
@SuppressWarnings("serial")
final class EnginePanel extends JPanel {

  /** The width the strip asks the window for. */
  private static final int PREFERRED_WIDTH = 550;

  /** The height of one row of the strip, in pixels. */
  private static final int ROW_HEIGHT = 20;

  /** The height of the strip's top and bottom borders together, in pixels. */
  private static final int BORDER_HEIGHT = 12;

  /** The width of the score at the start of each line row, in pixels. */
  private static final int SCORE_WIDTH = 64;

  /** The space between the figures on their line. */
  private static final String FIGURE_GAP = "     ";

  /** What the row of figures shows after a move from the opening book. */
  private static final String BOOK_MOVE = "Opening book";

  /** The centipawn score scale of the curve that turns a score into White's share of the bar. */
  private static final double SHARE_SCALE = 400.0;

  /** The score {@link AlphaBeta} gives for one pawn, shown as 1.00. */
  private static final double PAWN_SCORE = 230.0;

  /** The line of figures. */
  private final JLabel figures = new JLabel(" ");

  /** The rows of the strip: the figures, then the line rows. */
  private final JPanel rows = new JPanel(new GridLayout(0, 1));

  /** The score of each line row. */
  private final List<JLabel> lineScores = new ArrayList<>();

  /** The moves of each line row. */
  private final List<JLabel> lineMoves = new ArrayList<>();

  /** The Move now button. */
  private final JButton moveNow = new JButton("Move now");

  /** Whether the score and the best line are shown. */
  private boolean evaluationShown = true;

  /**
   * The row of figures: those of the latest iteration, the words that name the opening book, or a
   * space if neither is shown.
   */
  private String shownFigures = " ";

  /** The lines of the latest iteration, best first, empty if none is shown. */
  private List<Line> shownLines = List.of();

  /**
   * Creates the strip, empty, with one line row and the Move now button disabled.
   *
   * @param moveNowAction The action the Move now button runs.
   */
  EnginePanel(final Runnable moveNowAction) {
    super(new BorderLayout(8, 0));
    setBorder(BorderFactory.createEmptyBorder(BORDER_HEIGHT / 2, 12, BORDER_HEIGHT / 2, 12));
    setOpaque(false);
    this.rows.setOpaque(false);
    this.figures.setFont(this.figures.getFont().deriveFont(Font.BOLD));
    add(this.rows, BorderLayout.CENTER);
    this.moveNow.setFocusable(false);
    this.moveNow.setEnabled(false);
    this.moveNow.addActionListener(event -> moveNowAction.run());
    final JPanel buttonSpace = new JPanel(new GridBagLayout());
    buttonSpace.setOpaque(false);
    buttonSpace.add(this.moveNow);
    add(buttonSpace, BorderLayout.EAST);
    setLineCount(1);
  }

  @Override
  protected void paintComponent(final Graphics graphics) {
    Card.paint(graphics, getWidth(), getHeight());
  }

  /**
   * Sets the number of line rows, resizing the strip to hold them, and shows the lines of the
   * latest iteration that fit.
   *
   * @param count The number of line rows, at least one.
   */
  void setLineCount(final int count) {
    this.rows.removeAll();
    this.lineScores.clear();
    this.lineMoves.clear();
    this.rows.add(this.figures);
    for (int index = 0; index < count; index++) {
      final JLabel score = new JLabel(" ");
      score.setFont(score.getFont().deriveFont(Font.BOLD));
      score.setPreferredSize(new Dimension(SCORE_WIDTH, ROW_HEIGHT));
      final JLabel moves = new JLabel(" ");
      moves.setFont(moves.getFont().deriveFont(Font.PLAIN));
      final JPanel row = new JPanel(new BorderLayout());
      row.setOpaque(false);
      row.add(score, BorderLayout.WEST);
      row.add(moves, BorderLayout.CENTER);
      this.rows.add(row);
      this.lineScores.add(score);
      this.lineMoves.add(moves);
    }
    setPreferredSize(new Dimension(PREFERRED_WIDTH, BORDER_HEIGHT + ROW_HEIGHT * (count + 1)));
    revalidate();
    refresh();
  }

  /**
   * Shows an iteration of the computer's search.
   *
   * @param depth The depth of the iteration.
   * @param nodes The nodes searched so far.
   * @param millis The milliseconds since the search started.
   * @param lines The lines of the iteration, best first. Lines beyond the number of line rows are
   *              not shown.
   */
  void showIteration(final int depth, final long nodes, final long millis,
                     final List<Line> lines) {
    this.shownFigures = "Depth " + depth + FIGURE_GAP + count(nodes) + " nodes" + FIGURE_GAP +
            count(nodes * 1000 / Math.max(1, millis)) + " n/s" + FIGURE_GAP +
            String.format(Locale.ROOT, "%.1f s", millis / 1000.0);
    this.shownLines = List.copyOf(lines);
    refresh();
  }

  /** Shows that the computer's move came from the opening book, in place of an iteration. */
  void showBookMove() {
    this.shownFigures = BOOK_MOVE;
    this.shownLines = List.of();
    refresh();
  }

  /** Empties the strip. */
  void clear() {
    this.shownFigures = " ";
    this.shownLines = List.of();
    refresh();
  }

  /**
   * Shows or hides the line rows' scores and moves.
   *
   * @param shown Whether they are shown.
   */
  void setEvaluationShown(final boolean shown) {
    this.evaluationShown = shown;
    refresh();
  }

  /**
   * Enables or disables the Move now button.
   *
   * @param enabled Whether the button is enabled.
   */
  void setMoveNowEnabled(final boolean enabled) {
    this.moveNow.setEnabled(enabled);
  }

  /** Puts the text now to be shown into the rows. */
  private void refresh() {
    this.figures.setText(this.shownFigures);
    for (int index = 0; index < this.lineScores.size(); index++) {
      final Line shown = this.evaluationShown && index < this.shownLines.size() ?
              this.shownLines.get(index) : null;
      this.lineScores.get(index).setText(shown == null ? " " : scoreText(shown.whiteScore()));
      this.lineMoves.get(index).setText(shown == null || shown.moves().isEmpty() ? " " :
              shown.moves());
    }
  }

  /**
   * Returns a count shortened with a suffix: as it is below a thousand, then in thousands ("k"),
   * millions ("M") or billions ("G") with up to three significant digits.
   *
   * @param count The count, zero or more.
   * @return The count as text, for example "512", "48.2k" or "2.31M".
   */
  static String count(final long count) {
    if (count < 1000) {
      return Long.toString(count);
    }
    final String[] suffixes = { "k", "M", "G" };
    double value = count / 1000.0;
    int index = 0;
    while (value >= 999.5 && index < suffixes.length - 1) {
      value /= 1000.0;
      index++;
    }
    final String format = value < 9.995 ? "%.2f%s" : value < 99.95 ? "%.1f%s" : "%.0f%s";
    return String.format(Locale.ROOT, format, value, suffixes[index]);
  }

  /**
   * Returns a score as text from White's point of view: in pawns of {@link #PAWN_SCORE} each, with
   * two decimals and a sign, as "+0.45", or for a mate as "#" followed by the number of moves to
   * it, negative when Black mates, as "#3" or "#-3".
   *
   * @param whiteScore The score from White's point of view, as {@link AlphaBeta} scores positions.
   * @return The score as text.
   */
  static String scoreText(final int whiteScore) {
    final int magnitude = Math.abs(whiteScore);
    if (magnitude < AlphaBeta.MATE_THRESHOLD) {
      final long hundredths = Math.round(100 * whiteScore / PAWN_SCORE);
      return String.format(Locale.ROOT, "%+.2f", hundredths / 100.0);
    }
    final int moves = (AlphaBeta.MATE_VALUE - magnitude + 1) / 2;
    return "#" + (whiteScore < 0 ? -moves : moves);
  }

  /**
   * Returns the score a text gives, as {@link #scoreText} writes it. The sign of a score that is
   * not negative may be left out. A score no mate has is held short of those of mates.
   *
   * @param text The text.
   * @return The score from White's point of view, as {@link AlphaBeta} scores positions, or
   *     {@code null} if the text gives none.
   */
  static Integer readScore(final String text) {
    final boolean mate = text.startsWith("#");
    final String number = mate ? text.substring(1) : text;
    if (!number.matches(mate ? "[+-]?\\d{1,9}" : "[+-]?(\\d+(\\.\\d*)?|\\.\\d+)")) {
      return null;
    }
    if (mate) {
      final int magnitude = Math.clamp(
              AlphaBeta.MATE_VALUE - 2L * Math.abs(Integer.parseInt(number)) + 1,
              AlphaBeta.MATE_THRESHOLD, AlphaBeta.MATE_VALUE);
      return number.startsWith("-") ? -magnitude : magnitude;
    }
    return Math.clamp(Math.round(Double.parseDouble(number) * PAWN_SCORE),
            1 - AlphaBeta.MATE_THRESHOLD, AlphaBeta.MATE_THRESHOLD - 1);
  }

  /**
   * Returns White's share of the evaluation bar for a score: one half for an even score, moving
   * toward one as White's score grows and toward zero as it falls, along
   * 1 / (1 + 10<sup>-score / 400</sup>), and exactly one or zero for a mate.
   *
   * @param whiteScore The score from White's point of view, as {@link AlphaBeta} scores positions.
   * @return White's share, from zero to one.
   */
  static double whiteShare(final int whiteScore) {
    if (whiteScore >= AlphaBeta.MATE_THRESHOLD) {
      return 1.0;
    }
    if (whiteScore <= -AlphaBeta.MATE_THRESHOLD) {
      return 0.0;
    }
    return 1.0 / (1.0 + Math.pow(10.0, -whiteScore / SHARE_SCALE));
  }

  /**
   * One line of a search, as the strip shows it.
   *
   * @param whiteScore The line's score from White's point of view, as {@link AlphaBeta} scores
   *                   positions.
   * @param moves The line's moves in move list notation.
   */
  record Line(int whiteScore, String moves) {
  }
}
