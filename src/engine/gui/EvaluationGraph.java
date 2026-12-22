package engine.gui;

import engine.search.AlphaBeta;

import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The graph under the move list of how a game went: White's share of the evaluation bar after each
 * move of the main line, light from the bottom up, with a line across the middle where the game is
 * even. The scores are those written in the moves' comments, as "[%eval 0.45]", and a move that
 * mates needs none. A stretch of moves with no score is left plain. A move with a glyph for a
 * brilliant or great move is marked with a diamond just above its score and one for an
 * inaccuracy, mistake or blunder with a dot just below it, each in its own colour. The move that
 * led to the position on the board is tinted.
 *
 * <p>Every move has an equal width of the graph, where pointing shows its notation and score and
 * a click tells a listener of it. The graph is hidden while no move has a score.
 *
 * @author Aaron Ho
 */
@SuppressWarnings("serial")
final class EvaluationGraph extends JPanel {

  /** The size the graph asks the window for. */
  private static final Dimension PREFERRED_SIZE = new Dimension(250, 116);

  /** The space around the plot, in pixels. */
  private static final int GAP = 8;

  /** The distance from the middle of a mark to its edge, in pixels. */
  private static final double MARK_RADIUS = 4.0;

  /** The distance from a move's score to the middle of its mark, in pixels. */
  private static final double MARK_OFFSET = 6.0;

  /** The narrowest the tint of the move shown is drawn, in pixels. */
  private static final double LEAST_TINT_WIDTH = 4.0;

  /** The colour around the plot. */
  private static final Color FRAME_COLOR = new Color(0x3A2B22);

  /** The colour of moves with no score. */
  private static final Color EMPTY_COLOR = new Color(0x56443A);

  /** The colour of White's share. */
  private static final Color WHITE_COLOR = new Color(0xF4EEE2);

  /** The colour of Black's share, and of the edge of a mark. */
  private static final Color BLACK_COLOR = new Color(0x2B211B);

  /** The colour of the line across the middle. */
  private static final Color MIDDLE_COLOR = new Color(0xA67D5D);

  /** The tint of the move that led to the position on the board. */
  private static final Color SHOWN_TINT = new Color(232, 196, 70, 170);

  /** The colour of the line at the move the pointer is on. */
  private static final Color HOVER_COLOR = new Color(0x8A7768);

  /** The colours of the marks, by the codes of the glyphs they stand for. */
  private static final Map<Integer, Color> MARK_COLORS = Map.of(
          3, new Color(0x17B3A0), 1, new Color(0x2A5FC4), 6, new Color(0xF0CB3A),
          2, new Color(0xE8782A), 4, new Color(0xC4262E));

  /** A score in a comment. */
  private static final Pattern SCORE = Pattern.compile("\\[%eval ([^\\],]*)[^\\]]*\\]");

  /** The moves of the main line, in order. */
  private List<ScoredMove> moves = List.of();

  /** The place in the main line of the move that led to the position on the board, or -1. */
  private int shownIndex = -1;

  /** The place in the main line of the move the pointer is on, or -1. */
  private int hoverIndex = -1;

  /** Whether the graph is shown while there are scores. */
  private boolean evaluationShown = true;

  /**
   * Creates the graph, hidden.
   *
   * @param listener Told of each move clicked with the left mouse button.
   */
  EvaluationGraph(final Consumer<MoveTree.Node> listener) {
    setPreferredSize(PREFERRED_SIZE);
    setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    setToolTipText("");
    setVisible(false);
    final MouseAdapter mouse = new MouseAdapter() {
      @Override
      public void mousePressed(final MouseEvent event) {
        final int index = indexAt(event.getX());
        if (SwingUtilities.isLeftMouseButton(event) && index >= 0) {
          listener.accept(EvaluationGraph.this.moves.get(index).node());
        }
      }

      @Override
      public void mouseMoved(final MouseEvent event) {
        hover(indexAt(event.getX()));
      }

      @Override
      public void mouseExited(final MouseEvent event) {
        hover(-1);
      }
    };
    addMouseListener(mouse);
    addMouseMotionListener(mouse);
  }

  /**
   * Shows the scores of the main line of the given tree, and hides the graph if there are none.
   *
   * @param tree The moves of the game and its side lines.
   * @param shown The move that led to the position on the board, or the start of the tree. One on
   *              a side line is not tinted.
   */
  void showGame(final MoveTree tree, final MoveTree.Node shown) {
    final List<ScoredMove> line = new ArrayList<>();
    this.shownIndex = -1;
    for (MoveTree.Node node = tree.getStart().getFirstReply(); node != null;
            node = node.getFirstReply()) {
      if (node == shown) {
        this.shownIndex = line.size();
      }
      final int ply = tree.getStartPlyCount() + node.getDepth() - 1;
      line.add(new ScoredMove(node, ply, scoreAfter(node, ply)));
    }
    this.moves = line;
    this.hoverIndex = Math.min(this.hoverIndex, line.size() - 1);
    updateVisibility();
    repaint();
  }

  /**
   * Allows the graph to be shown or keeps it hidden.
   *
   * @param shown Whether it is shown while there are scores.
   */
  void setEvaluationShown(final boolean shown) {
    this.evaluationShown = shown;
    updateVisibility();
  }

  /** Shows the graph if it is allowed to be and there is a score to show, and else hides it. */
  private void updateVisibility() {
    setVisible(this.evaluationShown &&
            this.moves.stream().anyMatch(move -> move.score() != null));
  }

  /**
   * Returns the score after a move: that of a mate if the move mates, and otherwise the last one
   * written in its comments.
   *
   * @param node The move.
   * @param ply The ply count of the position it was played from.
   * @return The score from White's point of view, as {@link AlphaBeta} scores positions, or
   *     {@code null} if there is none.
   */
  private static Integer scoreAfter(final MoveTree.Node node, final int ply) {
    if (node.getNotation().endsWith("#")) {
      return ply % 2 == 0 ? AlphaBeta.MATE_VALUE : -AlphaBeta.MATE_VALUE;
    }
    Integer score = null;
    for (final String comment : node.getComments()) {
      final Matcher written = SCORE.matcher(comment);
      while (written.find()) {
        final Integer read = EnginePanel.readScore(written.group(1).strip());
        score = read == null ? score : read;
      }
    }
    return score;
  }

  /**
   * Returns the move at a distance from the left of the graph, the nearest one if it is beside the
   * plot.
   *
   * @param x The distance, in pixels.
   * @return The move's place in the main line, or -1 if there are no moves.
   */
  private int indexAt(final int x) {
    if (this.moves.isEmpty()) {
      return -1;
    }
    return Math.clamp((long) Math.floor((x - GAP) / moveWidth()), 0, this.moves.size() - 1);
  }

  /**
   * Returns the width each move has.
   *
   * @return The width, in pixels.
   */
  private double moveWidth() {
    return Math.max(1.0, getWidth() - 2.0 * GAP) / this.moves.size();
  }

  /**
   * Puts the line at the pointer on another move.
   *
   * @param index The move's place in the main line, or -1 for no line.
   */
  private void hover(final int index) {
    if (index != this.hoverIndex) {
      this.hoverIndex = index;
      repaint();
    }
  }

  /**
   * Returns the notation of the move the pointer is on, with its number and the symbol of its
   * glyph, and its score, as "23... Nxe5? -1.20".
   *
   * @param event The place of the pointer.
   * @return The text, or {@code null} if there are no moves.
   */
  @Override
  public String getToolTipText(final MouseEvent event) {
    final int index = indexAt(event.getX());
    if (index < 0) {
      return null;
    }
    final ScoredMove move = this.moves.get(index);
    final int glyph = move.glyph();
    final StringBuilder text = new StringBuilder().append(move.ply() / 2 + 1)
            .append(move.ply() % 2 == 0 ? ". " : "... ").append(move.node().getNotation())
            .append(glyph == 0 ? "" : MoveTree.GLYPH_SYMBOLS.get(glyph - 1));
    if (move.score() != null && Math.abs(move.score()) != AlphaBeta.MATE_VALUE) {
      text.append("  ").append(EnginePanel.scoreText(move.score()));
    }
    return text.toString();
  }

  @Override
  protected void paintComponent(final Graphics graphics) {
    final Graphics2D canvas = (Graphics2D) graphics.create();
    try {
      canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      canvas.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
      canvas.setColor(FRAME_COLOR);
      canvas.fillRect(0, 0, getWidth(), getHeight());
      final double height = getHeight() - 2.0 * GAP;
      if (this.moves.isEmpty() || height <= 0 || getWidth() <= 2 * GAP) {
        return;
      }
      canvas.setColor(EMPTY_COLOR);
      canvas.fill(new Rectangle2D.Double(GAP, GAP, getWidth() - 2.0 * GAP, height));
      paintShares(canvas, height);
      canvas.setColor(MIDDLE_COLOR);
      canvas.fill(new Rectangle2D.Double(GAP, GAP + height / 2 - 0.5, getWidth() - 2.0 * GAP, 1));
      if (this.hoverIndex >= 0) {
        canvas.setColor(HOVER_COLOR);
        canvas.fill(new Rectangle2D.Double(middleOf(this.hoverIndex) - 0.5, GAP, 1, height));
      }
      if (this.shownIndex >= 0) {
        final double width = Math.max(LEAST_TINT_WIDTH, moveWidth());
        canvas.setColor(SHOWN_TINT);
        canvas.fill(new Rectangle2D.Double(Math.clamp(middleOf(this.shownIndex) - width / 2, GAP,
                Math.max(GAP, getWidth() - GAP - width)), GAP, width, height));
      }
      paintMarks(canvas, height);
    } finally {
      canvas.dispose();
    }
  }

  /**
   * Paints both players' shares over each run of moves that have scores.
   *
   * @param canvas The graphics context to draw on.
   * @param height The height of the plot.
   */
  private void paintShares(final Graphics2D canvas, final double height) {
    final double bottom = GAP + height;
    int first = 0;
    while (first < this.moves.size()) {
      if (this.moves.get(first).score() == null) {
        first++;
        continue;
      }
      int end = first;
      final double left = GAP + first * moveWidth();
      final Path2D white = new Path2D.Double();
      white.moveTo(left, bottom);
      white.lineTo(left, heightOf(first, height));
      while (end < this.moves.size() && this.moves.get(end).score() != null) {
        white.lineTo(middleOf(end), heightOf(end, height));
        end++;
      }
      final double right = GAP + end * moveWidth();
      white.lineTo(right, heightOf(end - 1, height));
      white.lineTo(right, bottom);
      white.closePath();
      canvas.setColor(BLACK_COLOR);
      canvas.fill(new Rectangle2D.Double(left, GAP, right - left, height));
      canvas.setColor(WHITE_COLOR);
      canvas.fill(white);
      first = end;
    }
  }

  /**
   * Paints the marks of the moves that have both a score and a glyph with a colour.
   *
   * @param canvas The graphics context to draw on.
   * @param height The height of the plot.
   */
  private void paintMarks(final Graphics2D canvas, final double height) {
    canvas.setStroke(new BasicStroke(1.5f));
    for (int index = 0; index < this.moves.size(); index++) {
      final ScoredMove move = this.moves.get(index);
      final Color color = MARK_COLORS.get(move.glyph());
      if (color == null || move.score() == null) {
        continue;
      }
      final double x = middleOf(index);
      final double margin = MARK_OFFSET + MARK_RADIUS;
      final double y = Math.clamp(heightOf(index, height), GAP + margin,
              Math.max(GAP + margin, GAP + height - margin));
      final Shape mark = move.glyph() == 1 || move.glyph() == 3 ? diamond(x, y - MARK_OFFSET) :
              new Ellipse2D.Double(x - MARK_RADIUS, y + MARK_OFFSET - MARK_RADIUS,
                      2 * MARK_RADIUS, 2 * MARK_RADIUS);
      canvas.setColor(color);
      canvas.fill(mark);
      canvas.setColor(BLACK_COLOR);
      canvas.draw(mark);
    }
  }

  /**
   * Returns the outline of a diamond.
   *
   * @param x The distance of its middle from the left of the graph.
   * @param y The distance of its middle from the top of the graph.
   * @return The outline.
   */
  private static Shape diamond(final double x, final double y) {
    final double radius = MARK_RADIUS * 1.25;
    final Path2D outline = new Path2D.Double();
    outline.moveTo(x, y - radius);
    outline.lineTo(x + radius, y);
    outline.lineTo(x, y + radius);
    outline.lineTo(x - radius, y);
    outline.closePath();
    return outline;
  }

  /**
   * Returns where the middle of a move's width is.
   *
   * @param index The move's place in the main line.
   * @return The distance from the left of the graph.
   */
  private double middleOf(final int index) {
    return GAP + (index + 0.5) * moveWidth();
  }

  /**
   * Returns how high the top of White's share after a move is.
   *
   * @param index The place in the main line of the move, which has a score.
   * @param height The height of the plot.
   * @return The distance from the top of the graph.
   */
  private double heightOf(final int index, final double height) {
    return GAP + height * (1.0 - EnginePanel.whiteShare(this.moves.get(index).score()));
  }

  /**
   * A move of the main line.
   *
   * @param node The move.
   * @param ply The ply count of the position it was played from.
   * @param score The score after it, or {@code null} if it has none.
   */
  private record ScoredMove(MoveTree.Node node, int ply, Integer score) {

    /**
     * Returns the code of the move's first glyph that has a symbol.
     *
     * @return The code, or 0 if it has none.
     */
    private int glyph() {
      return this.node.getGlyphs().stream()
              .filter(code -> code >= 1 && code <= MoveTree.GLYPH_SYMBOLS.size())
              .findFirst().orElse(0);
    }
  }
}
