package engine.gui;

import javax.swing.InputMap;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextPane;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultCaret;
import javax.swing.text.DefaultHighlighter;
import javax.swing.text.Highlighter;
import javax.swing.text.NavigationFilter;
import javax.swing.text.Position;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import javax.swing.text.TabSet;
import javax.swing.text.TabStop;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * The move list beside the board: one line of text per move number, with the number first, White's
 * move in a second column and Black's in a third, each move in standard algebraic notation with
 * its check or mate sign. Each side line that leaves the main line is an indented paragraph under
 * the line of the move it replaces, with the side lines that leave it in brackets after the moves
 * they replace. The move that led to the position on the board is highlighted, and a listener is
 * told of clicks on moves.
 *
 * @author Aaron Ho
 */
@SuppressWarnings("serial")
final class GameHistoryPanel extends JPanel {

  /** The size the panel asks the window for. */
  private static final Dimension PREFERRED_SIZE = new Dimension(250, 40);

  /** The width of the move number column, in pixels. */
  private static final int NUMBER_COLUMN_WIDTH = 40;

  /** The width of White's column and of Black's, in pixels. */
  private static final int MOVE_COLUMN_WIDTH = 100;

  /** The colour of the side lines. */
  private static final Color SIDE_LINE_COLOR = new Color(90, 90, 90);

  /** The space between a move number and its move in a side line, where no line is broken. */
  private static final char NO_BREAK_SPACE = '\u00a0';

  /** The text in White's column of a line whose White move was played before the log began. */
  private static final String NO_MOVE = "...";

  /** The text of the moves. */
  private final JTextPane pane = createPane();

  /** The painter of the highlighted move. */
  private final Highlighter.HighlightPainter painter =
          new DefaultHighlighter.DefaultHighlightPainter(this.pane.getSelectionColor());

  /** The moves in the text, in the order they appear. */
  private final List<ListedMove> moves = new ArrayList<>();

  /** The text shown. */
  private String text = "";

  /** The highlighted move, or {@code null} for none. */
  private ListedMove shownMove;

  /**
   * Creates the panel, empty.
   *
   * @param listener The listener told of clicks on moves.
   */
  GameHistoryPanel(final MoveListener listener) {
    super(new BorderLayout());
    this.pane.setInputMap(WHEN_FOCUSED, new InputMap());
    this.pane.addMouseListener(new MouseAdapter() {
      @Override
      public void mousePressed(final MouseEvent event) {
        if (SwingUtilities.isLeftMouseButton(event) && !event.isPopupTrigger()) {
          final MoveTree.Node move = moveAt(event.getPoint());
          if (move != null) {
            listener.moveClicked(move);
          }
        }
        requestMenu(event);
      }

      @Override
      public void mouseReleased(final MouseEvent event) {
        requestMenu(event);
      }

      /**
       * Passes on a click that asks for a menu, if it is on a move.
       *
       * @param event The click.
       */
      private void requestMenu(final MouseEvent event) {
        final MoveTree.Node move = event.isPopupTrigger() ? moveAt(event.getPoint()) : null;
        if (move != null) {
          listener.menuRequested(move, event);
        }
      }
    });
    final JTextPane header = createPane();
    header.setFocusable(false);
    header.setBackground(getBackground());
    setColumnText(header, "\tWhite\tBlack");
    final JScrollPane scrollPane = new JScrollPane(this.pane);
    scrollPane.setColumnHeaderView(header);
    scrollPane.setPreferredSize(PREFERRED_SIZE);
    add(scrollPane, BorderLayout.CENTER);
  }

  /**
   * Creates an empty text pane that cannot be edited, whose text cannot be selected, and that
   * scrolls only when asked to.
   *
   * @return The text pane.
   */
  private static JTextPane createPane() {
    final JTextPane pane = new JTextPane();
    final DefaultCaret caret = new DefaultCaret();
    caret.setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
    pane.setCaret(caret);
    pane.setNavigationFilter(new FixedCaret());
    pane.setEditable(false);
    pane.setCursor(Cursor.getDefaultCursor());
    return pane;
  }

  /**
   * Replaces the text of a text pane, with the tabs in each line set to the starts of White's
   * column and Black's.
   *
   * @param pane The text pane.
   * @param text The text.
   */
  private static void setColumnText(final JTextPane pane, final String text) {
    pane.setText(text);
    final SimpleAttributeSet columns = new SimpleAttributeSet();
    StyleConstants.setTabSet(columns, new TabSet(new TabStop[] {
            new TabStop(NUMBER_COLUMN_WIDTH),
            new TabStop(NUMBER_COLUMN_WIDTH + MOVE_COLUMN_WIDTH) }));
    pane.getStyledDocument().setParagraphAttributes(0, text.length() + 1, columns, false);
  }

  /**
   * Shows the moves of the given tree, highlights the move that led to the position shown, and
   * scrolls that move into view, or to the top when no move is highlighted. Move numbers continue
   * from the move number of the position the game began from. When the game begins with a Black
   * move, its line shows "..." in White's column.
   *
   * @param tree The moves of the game and its side lines.
   * @param shown The move that led to the position shown, or the start of the tree.
   */
  void redo(final MoveTree tree, final MoveTree.Node shown) {
    final StringBuilder lines = new StringBuilder();
    final List<int[]> sideLines = new ArrayList<>();
    this.moves.clear();
    MoveTree.Node lineStart = tree.getStart();
    while (lineStart.getFirstReply() != null) {
      final MoveTree.Node first = lineStart.getFirstReply();
      final int ply = tree.getStartPlyCount() + lineStart.getDepth();
      lines.append(lines.isEmpty() ? "" : "\n").append(ply / 2 + 1).append(".\t");
      if (ply % 2 != 0) {
        lines.append(NO_MOVE).append('\t');
      }
      appendMove(lines, first, true);
      final MoveTree.Node second = ply % 2 == 0 ? first.getFirstReply() : null;
      if (second != null) {
        lines.append('\t');
        appendMove(lines, second, true);
      }
      appendSideLines(lines, tree, lineStart, sideLines);
      if (second != null) {
        appendSideLines(lines, tree, first, sideLines);
      }
      lineStart = second == null ? first : second;
    }
    if (!this.text.contentEquals(lines)) {
      this.text = lines.toString();
      setColumnText(this.pane, this.text);
      indent(sideLines);
    }
    this.shownMove = null;
    for (final ListedMove move : this.moves) {
      if (move.node == shown) {
        this.shownMove = move;
      }
    }
    highlightShownMove();
    SwingUtilities.invokeLater(this::scrollToShownMove);
  }

  /**
   * Appends a move's notation to the text and records where it is.
   *
   * @param lines The text.
   * @param node The move.
   * @param inColumn Whether the move is on the main line, in White's column or Black's.
   */
  private void appendMove(final StringBuilder lines, final MoveTree.Node node,
          final boolean inColumn) {
    final int start = lines.length();
    lines.append(node.getNotation());
    this.moves.add(new ListedMove(node, start, lines.length(), inColumn));
  }

  /**
   * Appends a paragraph for each side line that begins after a move of the main line.
   *
   * @param lines The text.
   * @param tree The moves of the game and its side lines.
   * @param node The move, or the start of the tree.
   * @param sideLines The list each paragraph's start and end in the text are added to.
   */
  private void appendSideLines(final StringBuilder lines, final MoveTree tree,
          final MoveTree.Node node, final List<int[]> sideLines) {
    for (final MoveTree.Node side : node.getSideReplies()) {
      lines.append('\n');
      final int start = lines.length();
      appendSideLine(lines, tree, side);
      sideLines.add(new int[] { start, lines.length() });
    }
  }

  /**
   * Appends the moves of a side line, each side line that leaves it in brackets after the move it
   * replaces. White's moves have their move number before them, and so does a Black move that
   * begins the line or follows a bracket, with "..." after the number.
   *
   * @param lines The text.
   * @param tree The moves of the game and its side lines.
   * @param first The first move of the side line.
   */
  private void appendSideLine(final StringBuilder lines, final MoveTree tree,
          final MoveTree.Node first) {
    boolean numbered = true;
    for (MoveTree.Node node = first; node != null; node = node.getFirstReply()) {
      final int ply = tree.getStartPlyCount() + node.getDepth() - 1;
      lines.append(node == first ? "" : " ");
      if (ply % 2 == 0) {
        lines.append(ply / 2 + 1).append('.').append(NO_BREAK_SPACE);
      } else if (numbered) {
        lines.append(ply / 2 + 1).append("...").append(NO_BREAK_SPACE);
      }
      appendMove(lines, node, false);
      numbered = false;
      if (node != first) {
        for (final MoveTree.Node side : node.getParent().getSideReplies()) {
          lines.append(" (");
          appendSideLine(lines, tree, side);
          lines.append(')');
          numbered = true;
        }
      }
    }
  }

  /**
   * Indents the paragraphs of the side lines to White's column and gives them their colour.
   *
   * @param sideLines The start and end of each paragraph in the text.
   */
  private void indent(final List<int[]> sideLines) {
    final SimpleAttributeSet indented = new SimpleAttributeSet();
    StyleConstants.setLeftIndent(indented, NUMBER_COLUMN_WIDTH);
    final SimpleAttributeSet coloured = new SimpleAttributeSet();
    StyleConstants.setForeground(coloured, SIDE_LINE_COLOR);
    final StyledDocument document = this.pane.getStyledDocument();
    for (final int[] sideLine : sideLines) {
      final int length = sideLine[1] - sideLine[0];
      document.setParagraphAttributes(sideLine[0], length, indented, false);
      document.setCharacterAttributes(sideLine[0], length, coloured, false);
    }
  }

  /** Highlights the move that led to the position shown, if there is one, and no other. */
  private void highlightShownMove() {
    final Highlighter highlighter = this.pane.getHighlighter();
    highlighter.removeAllHighlights();
    if (this.shownMove == null) {
      return;
    }
    try {
      highlighter.addHighlight(this.shownMove.start, this.shownMove.end, this.painter);
    } catch (final BadLocationException exception) {
      throw new IllegalStateException(exception);
    }
  }

  /** Scrolls the highlighted move into view, or the text to its top when none is highlighted. */
  private void scrollToShownMove() {
    this.pane.scrollRectToVisible(this.shownMove == null ? new Rectangle(0, 0, 1, 1) :
            placeOf(this.shownMove.start));
  }

  /**
   * Returns where a character of the text is drawn.
   *
   * @param offset The offset of the character in the text.
   * @return The place of the character's left edge in the text pane, as high as its line.
   */
  private Rectangle placeOf(final int offset) {
    try {
      return this.pane.modelToView2D(offset).getBounds();
    } catch (final BadLocationException exception) {
      throw new IllegalStateException(exception);
    }
  }

  /**
   * Returns the move at the given point: one of the main line whose column, on its line, holds
   * the point, or one of a side line whose text does.
   *
   * @param point The point, in the text pane.
   * @return The move, or {@code null} if there is none there.
   */
  private MoveTree.Node moveAt(final Point point) {
    for (final ListedMove move : this.moves) {
      final Rectangle start = placeOf(move.start);
      final int right = move.inColumn ? start.x + MOVE_COLUMN_WIDTH : placeOf(move.end).x;
      if (point.y >= start.y && point.y < start.y + start.height && point.x >= start.x &&
              point.x < right) {
        return move.node;
      }
    }
    return null;
  }

  /** Receives clicks on the moves in the list. */
  interface MoveListener {

    /**
     * Called when a move is clicked with the left mouse button.
     *
     * @param move The move.
     */
    void moveClicked(MoveTree.Node move);

    /**
     * Called when a move is clicked as the platform asks for a menu, with the right mouse button
     * on Windows.
     *
     * @param move The move.
     * @param event The click.
     */
    void menuRequested(MoveTree.Node move, MouseEvent event);
  }

  /**
   * A move in the text.
   *
   * @param node The move.
   * @param start The offset in the text of the first character of its notation.
   * @param end The offset in the text just past the last character of its notation.
   * @param inColumn Whether it is on the main line, in White's column or Black's.
   */
  private record ListedMove(MoveTree.Node node, int start, int end, boolean inColumn) {
  }

  /** Keeps a text pane's caret where it is, so clicks and drags select nothing. */
  private static final class FixedCaret extends NavigationFilter {

    /** Creates the filter. */
    private FixedCaret() {
    }

    @Override
    public void setDot(final FilterBypass bypass, final int dot, final Position.Bias bias) {
    }

    @Override
    public void moveDot(final FilterBypass bypass, final int dot, final Position.Bias bias) {
    }
  }
}
