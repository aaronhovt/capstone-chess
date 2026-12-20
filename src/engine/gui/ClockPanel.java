package engine.gui;

import engine.Alliance;

import javax.swing.JComponent;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/**
 * The two clocks of a game played on a clock, shown above the move list, one above the other.
 * The running clock is drawn light and the other dark, and a clock that has run out is drawn
 * red. Below twenty seconds a clock shows tenths of a second.
 *
 * @author Aaron Ho
 */
@SuppressWarnings("serial")
final class ClockPanel extends JComponent {

  /** The size the panel asks the window for. */
  private static final Dimension PREFERRED_SIZE = new Dimension(250, 132);

  /** The milliseconds below which a clock shows tenths of a second. */
  private static final long TENTHS_BELOW_MILLIS = 20_000;

  /** The colour behind the two clocks. */
  private static final Color BACKGROUND = new Color(0x3A2B22);

  /** The colour of the running clock. */
  private static final Color RUNNING_FACE = new Color(0xEDE0C8);

  /** The colour of the text on the running clock. */
  private static final Color RUNNING_TEXT = new Color(0x3A2B22);

  /** The colour of a clock that is not running. */
  private static final Color IDLE_FACE = new Color(0x56443A);

  /** The colour of the text on a clock that is not running. */
  private static final Color IDLE_TEXT = new Color(0xD8C6A6);

  /** The colour of a clock that has run out. */
  private static final Color FLAGGED_FACE = new Color(0xB23A2E);

  /** The colour of the text on a clock that has run out. */
  private static final Color FLAGGED_TEXT = new Color(0xFFF4EC);

  /** The space around and between the clocks, in pixels. */
  private static final int GAP = 8;

  /** White's milliseconds. */
  private long whiteMillis;

  /** Black's milliseconds. */
  private long blackMillis;

  /** The side whose clock is running, or {@code null}. */
  private Alliance running;

  /** Whether White's clock is drawn on top. */
  private boolean whiteOnTop;

  /** Creates the panel, showing two empty clocks. */
  ClockPanel() {
    setPreferredSize(PREFERRED_SIZE);
  }

  /**
   * Shows the given times. Must be called on the event dispatch thread.
   *
   * @param white White's milliseconds.
   * @param black Black's milliseconds.
   * @param runningSide The side whose clock is running, or {@code null} when neither is.
   * @param whiteShownOnTop Whether White's clock is drawn on top, as it is when the board is
   *                        shown from Black's side.
   */
  void showTimes(final long white, final long black, final Alliance runningSide,
                 final boolean whiteShownOnTop) {
    this.whiteMillis = white;
    this.blackMillis = black;
    this.running = runningSide;
    this.whiteOnTop = whiteShownOnTop;
    repaint();
  }

  @Override
  protected void paintComponent(final Graphics graphics) {
    final Graphics2D canvas = (Graphics2D) graphics.create();
    try {
      canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
              RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      canvas.setColor(BACKGROUND);
      canvas.fillRect(0, 0, getWidth(), getHeight());
      final int faceHeight = (getHeight() - 3 * GAP) / 2;
      final Alliance top = this.whiteOnTop ? Alliance.WHITE : Alliance.BLACK;
      final Alliance bottom = this.whiteOnTop ? Alliance.BLACK : Alliance.WHITE;
      paintClock(canvas, top, GAP, faceHeight);
      paintClock(canvas, bottom, 2 * GAP + faceHeight, faceHeight);
    } finally {
      canvas.dispose();
    }
  }

  /**
   * Paints one side's clock: a rounded face with the side's name on the left and its time on the
   * right.
   *
   * @param canvas The canvas.
   * @param side The side.
   * @param top The top of the face, in pixels.
   * @param height The height of the face, in pixels.
   */
  private void paintClock(final Graphics2D canvas, final Alliance side, final int top,
                          final int height) {
    if (height <= 0) {
      return;
    }
    final long millis = side.isWhite() ? this.whiteMillis : this.blackMillis;
    final Color face;
    final Color text;
    if (millis <= 0) {
      face = FLAGGED_FACE;
      text = FLAGGED_TEXT;
    } else if (side == this.running) {
      face = RUNNING_FACE;
      text = RUNNING_TEXT;
    } else {
      face = IDLE_FACE;
      text = IDLE_TEXT;
    }
    final int width = getWidth() - 2 * GAP;
    canvas.setColor(face);
    canvas.fillRoundRect(GAP, top, width, height, height / 3, height / 3);
    canvas.setColor(text);

    canvas.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, Math.max(9, height / 4)));
    final FontMetrics nameMetrics = canvas.getFontMetrics();
    canvas.drawString(side.toString(), GAP + height / 4,
            top + (height + nameMetrics.getAscent() - nameMetrics.getDescent()) / 2);

    canvas.setFont(new Font(Font.MONOSPACED, Font.BOLD, Math.max(10, height / 2)));
    final FontMetrics timeMetrics = canvas.getFontMetrics();
    final String time = format(millis);
    canvas.drawString(time, GAP + width - height / 4 - timeMetrics.stringWidth(time),
            top + (height + timeMetrics.getAscent() - timeMetrics.getDescent()) / 2);
  }

  /**
   * Returns a clock time as text: hours, minutes and seconds from an hour up, minutes and seconds
   * down to {@link #TENTHS_BELOW_MILLIS}, and minutes, seconds and tenths below it. Each part is
   * rounded down, and a time below zero reads as zero.
   *
   * @param millis The milliseconds.
   * @return The time as text, for example "1:05:00", "4:59" or "0:19.4".
   */
  static String format(final long millis) {
    final long shown = Math.max(0, millis);
    final long seconds = shown / 1000;
    if (shown < TENTHS_BELOW_MILLIS) {
      return String.format("0:%02d.%d", seconds, shown % 1000 / 100);
    }
    if (seconds >= 3600) {
      return String.format("%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }
    return String.format("%d:%02d", seconds / 60, seconds % 60);
  }
}
