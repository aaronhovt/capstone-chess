package engine.gui;

import engine.search.AlphaBeta;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridLayout;
import java.util.Locale;

/**
 * The strip along the bottom of the window that shows the computer's latest finished iteration:
 * a line of figures giving the depth, the score, the nodes searched, the speed and the time, and
 * below it the best line in move list notation. While the evaluation is hidden the score and the
 * line are left out. A Move now button at the right end is enabled only while the computer is
 * searching. Every method must be called on the event dispatch thread.
 *
 * @author Aaron Ho
 */
@SuppressWarnings("serial")
final class EnginePanel extends JPanel {

  /** The size the strip asks the window for. */
  private static final Dimension PREFERRED_SIZE = new Dimension(550, 56);

  /** The space between the figures on their line. */
  private static final String FIGURE_GAP = "     ";

  /** The centipawn score scale of the curve that turns a score into White's share of the bar. */
  private static final double SHARE_SCALE = 400.0;

  /** The line of figures. */
  private final JLabel figures = new JLabel(" ");

  /** The best line. */
  private final JLabel line = new JLabel(" ");

  /** The Move now button. */
  private final JButton moveNow = new JButton("Move now");

  /** Whether the score and the best line are shown. */
  private boolean evaluationShown = true;

  /** The depth of the latest iteration as text, or {@code null} if none is shown. */
  private String shownDepth;

  /**
   * The nodes, speed and time of the latest iteration as text, or {@code null} if none is shown.
   */
  private String shownStatistics;

  /** The score of the latest iteration as text, or {@code null} if none is shown. */
  private String shownScore;

  /** The best line of the latest iteration, or {@code null} if none is shown. */
  private String shownLine;

  /**
   * Creates the strip, empty, with the Move now button disabled.
   *
   * @param moveNowAction The action the Move now button runs.
   */
  EnginePanel(final Runnable moveNowAction) {
    super(new BorderLayout(8, 0));
    setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
    this.figures.setFont(this.figures.getFont().deriveFont(Font.BOLD));
    this.line.setFont(this.line.getFont().deriveFont(Font.PLAIN));
    final JPanel text = new JPanel(new GridLayout(2, 1));
    text.add(this.figures);
    text.add(this.line);
    add(text, BorderLayout.CENTER);
    this.moveNow.setFocusable(false);
    this.moveNow.setEnabled(false);
    this.moveNow.addActionListener(event -> moveNowAction.run());
    add(this.moveNow, BorderLayout.EAST);
    setPreferredSize(PREFERRED_SIZE);
  }

  /**
   * Shows an iteration of the computer's search.
   *
   * @param depth The depth of the iteration.
   * @param whiteScore The score of its best line from White's point of view, in centipawns or as
   *                   a mate score, as {@link AlphaBeta} scores positions.
   * @param nodes The nodes searched so far.
   * @param millis The milliseconds since the search started.
   * @param bestLine The best line in move list notation.
   */
  void showIteration(final int depth, final int whiteScore, final long nodes, final long millis,
                     final String bestLine) {
    this.shownDepth = "Depth " + depth;
    this.shownStatistics = count(nodes) + " nodes" + FIGURE_GAP +
            count(nodes * 1000 / Math.max(1, millis)) + " n/s" + FIGURE_GAP +
            String.format(Locale.ROOT, "%.1f s", millis / 1000.0);
    this.shownScore = scoreText(whiteScore);
    this.shownLine = bestLine;
    refresh();
  }

  /** Empties the strip. */
  void clear() {
    this.shownDepth = null;
    this.shownStatistics = null;
    this.shownScore = null;
    this.shownLine = null;
    refresh();
  }

  /**
   * Shows or hides the score and the best line.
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

  /** Puts the latest iteration's text, or nothing, into the two lines. */
  private void refresh() {
    if (this.shownDepth == null) {
      this.figures.setText(" ");
      this.line.setText(" ");
      return;
    }
    this.figures.setText(this.shownDepth + FIGURE_GAP +
            (this.evaluationShown ? this.shownScore + FIGURE_GAP : "") + this.shownStatistics);
    this.line.setText(this.evaluationShown && !this.shownLine.isEmpty() ? this.shownLine : " ");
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
   * Returns a score as text from White's point of view: in pawns with two decimals and a sign, as
   * "+0.45", or for a mate as "#" followed by the number of moves to it, negative when Black
   * mates, as "#3" or "#-3".
   *
   * @param whiteScore The score from White's point of view, as {@link AlphaBeta} scores positions.
   * @return The score as text.
   */
  static String scoreText(final int whiteScore) {
    final int magnitude = Math.abs(whiteScore);
    if (magnitude < AlphaBeta.MATE_THRESHOLD) {
      return String.format(Locale.ROOT, "%+.2f", whiteScore / 100.0);
    }
    final int moves = (AlphaBeta.MATE_VALUE - magnitude + 1) / 2;
    return "#" + (whiteScore < 0 ? -moves : moves);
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
}
