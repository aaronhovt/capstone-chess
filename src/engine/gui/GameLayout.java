package engine.gui;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.LayoutManager;

/**
 * Lays out the game window as one group in its middle: the board, a column beside it that is as
 * tall as the board, and the engine panel below both, as wide as the two together. The column holds
 * the clocks, the move list and the graph from top to bottom; the clocks and the graph take no room
 * while they are hidden, and the move list takes all the room they leave. The board is as large as
 * the window allows, and the column widens with it to half its width.
 *
 * @author Aaron Ho
 */
final class GameLayout implements LayoutManager {

  /** The least space between the group and the edges of the window, in pixels. */
  private static final int MARGIN = 12;

  /** The space between the parts of the group, in pixels. */
  private static final int GAP = 12;

  /** The least width of the column beside the board, in pixels. */
  private static final int MINIMUM_COLUMN_WIDTH = 250;

  /** The board. */
  private final BoardView board;

  /** The clocks. */
  private final Component clocks;

  /** The move list. */
  private final Component moves;

  /** The graph. */
  private final Component graph;

  /** The engine panel. */
  private final Component engine;

  /**
   * Creates the layout of a container that holds the given components.
   *
   * @param board The board.
   * @param clocks The clocks.
   * @param moves The move list.
   * @param graph The graph.
   * @param engine The engine panel.
   */
  GameLayout(final BoardView board, final Component clocks, final Component moves,
             final Component graph, final Component engine) {
    this.board = board;
    this.clocks = clocks;
    this.moves = moves;
    this.graph = graph;
    this.engine = engine;
  }

  @Override
  public void layoutContainer(final Container parent) {
    final int width = parent.getWidth() - 2 * MARGIN;
    final int height = parent.getHeight() - 2 * MARGIN;
    final int engineHeight = this.engine.getPreferredSize().height;
    final Dimension boardSize = this.board.sizeWithin(width - GAP - MINIMUM_COLUMN_WIDTH,
            height - GAP - engineHeight);
    final int columnWidth = Math.clamp(width - GAP - boardSize.width, MINIMUM_COLUMN_WIDTH,
            Math.max(MINIMUM_COLUMN_WIDTH, boardSize.height / 2));
    final int groupWidth = boardSize.width + GAP + columnWidth;
    final int left = MARGIN + Math.max(0, (width - groupWidth) / 2);
    final int top = MARGIN + Math.max(0, (height - boardSize.height - GAP - engineHeight) / 2);
    this.board.setBounds(left, top, boardSize.width, boardSize.height);
    this.engine.setBounds(left, top + boardSize.height + GAP, groupWidth, engineHeight);
    layoutColumn(left + boardSize.width + GAP, top, columnWidth, boardSize.height);
  }

  /**
   * Places the clocks, the move list and the graph.
   *
   * @param left The left edge of the column.
   * @param top The top edge of the column.
   * @param width The width of the column.
   * @param height The height of the column.
   */
  private void layoutColumn(final int left, final int top, final int width, final int height) {
    int movesTop = top;
    int movesBottom = top + height;
    if (this.clocks.isVisible()) {
      final int clocksHeight = this.clocks.getPreferredSize().height;
      this.clocks.setBounds(left, top, width, clocksHeight);
      movesTop += clocksHeight + GAP;
    }
    if (this.graph.isVisible()) {
      final int graphHeight = this.graph.getPreferredSize().height;
      this.graph.setBounds(left, movesBottom - graphHeight, width, graphHeight);
      movesBottom -= graphHeight + GAP;
    }
    this.moves.setBounds(left, movesTop, width, Math.max(0, movesBottom - movesTop));
  }

  @Override
  public Dimension preferredLayoutSize(final Container parent) {
    final Dimension boardSize = this.board.getPreferredSize();
    return new Dimension(2 * MARGIN + boardSize.width + GAP + MINIMUM_COLUMN_WIDTH,
            2 * MARGIN + boardSize.height + GAP + this.engine.getPreferredSize().height);
  }

  @Override
  public Dimension minimumLayoutSize(final Container parent) {
    return new Dimension();
  }

  @Override
  public void addLayoutComponent(final String name, final Component component) {
  }

  @Override
  public void removeLayoutComponent(final Component component) {
  }
}
