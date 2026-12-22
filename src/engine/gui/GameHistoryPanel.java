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
import javax.swing.text.TabSet;
import javax.swing.text.TabStop;
import java.awt.BorderLayout;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/**
 * The move list beside the board: one line of text per move number, with the number first, White's
 * move in a second column and Black's in a third, each move in standard algebraic notation with
 * its check or mate sign. The move that led to the position on the board is highlighted, and
 * clicking a move asks for the position after it.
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

  /** The text in White's column of a line whose White move was played before the log began. */
  private static final String NO_MOVE = "...";

  /** The text of the moves. */
  private final JTextPane pane = createPane();

  /** The painter of the highlighted move. */
  private final Highlighter.HighlightPainter painter =
          new DefaultHighlighter.DefaultHighlightPainter(this.pane.getSelectionColor());

  /** The offset in the text of the first character of each move in the log. */
  private final List<Integer> moveStarts = new ArrayList<>();

  /** The offset in the text just past the last character of each move in the log. */
  private final List<Integer> moveEnds = new ArrayList<>();

  /** The text shown. */
  private String text = "";

  /** The index of the highlighted move, or -1 for none. */
  private int shownMove = -1;

  /**
   * Creates the panel, empty.
   *
   * @param moveChosen Called with the number of moves up to and including a move when that move
   *                   is clicked.
   */
  GameHistoryPanel(final IntConsumer moveChosen) {
    super(new BorderLayout());
    this.pane.setInputMap(WHEN_FOCUSED, new InputMap());
    this.pane.addMouseListener(new MouseAdapter() {
      @Override
      public void mousePressed(final MouseEvent event) {
        if (!SwingUtilities.isLeftMouseButton(event)) {
          return;
        }
        final int move = moveAt(event.getPoint());
        if (move >= 0) {
          moveChosen.accept(move + 1);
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
   * Shows the moves of the given log, highlights the move that led to the position shown, and
   * scrolls that move into view, or to the top when no move is highlighted. Move numbers continue
   * from the move number of the position the log began from. When the log begins with a Black
   * move, its line shows "..." in White's column.
   *
   * @param moveLog Every move of the line and the notation each was played with.
   * @param shownMoves The number of moves of the line that lead to the position shown.
   */
  void redo(final Table.MoveLog moveLog, final int shownMoves) {
    final StringBuilder lines = new StringBuilder();
    this.moveStarts.clear();
    this.moveEnds.clear();
    for (int index = 0; index < moveLog.lineLength(); index++) {
      final int ply = moveLog.getStartPlyCount() + index;
      final boolean white = ply % 2 == 0;
      if (white || index == 0) {
        lines.append(index == 0 ? "" : "\n").append(ply / 2 + 1).append('.');
      }
      if (!white && index == 0) {
        lines.append('\t').append(NO_MOVE);
      }
      lines.append('\t');
      this.moveStarts.add(lines.length());
      lines.append(moveLog.getNotation(index));
      this.moveEnds.add(lines.length());
    }
    if (!this.text.contentEquals(lines)) {
      this.text = lines.toString();
      setColumnText(this.pane, this.text);
    }
    this.shownMove = shownMoves - 1;
    highlightShownMove();
    SwingUtilities.invokeLater(this::scrollToShownMove);
  }

  /** Highlights the move that led to the position shown, if there is one, and no other. */
  private void highlightShownMove() {
    final Highlighter highlighter = this.pane.getHighlighter();
    highlighter.removeAllHighlights();
    if (this.shownMove < 0) {
      return;
    }
    try {
      highlighter.addHighlight(this.moveStarts.get(this.shownMove),
              this.moveEnds.get(this.shownMove), this.painter);
    } catch (final BadLocationException exception) {
      throw new IllegalStateException(exception);
    }
  }

  /** Scrolls the highlighted move into view, or the text to its top when none is highlighted. */
  private void scrollToShownMove() {
    this.pane.scrollRectToVisible(this.shownMove < 0 ? new Rectangle(0, 0, 1, 1) :
            startOf(this.shownMove));
  }

  /**
   * Returns where the first character of a move is drawn.
   *
   * @param move The index of the move in the log.
   * @return The place of the character's left edge in the text pane, as high as its line.
   */
  private Rectangle startOf(final int move) {
    try {
      return this.pane.modelToView2D(this.moveStarts.get(move)).getBounds();
    } catch (final BadLocationException exception) {
      throw new IllegalStateException(exception);
    }
  }

  /**
   * Returns the index of the move whose column, on its line, holds the given point.
   *
   * @param point The point, in the text pane.
   * @return The index of the move in the log, or -1 if there is no move there.
   */
  private int moveAt(final Point point) {
    for (int move = 0; move < this.moveStarts.size(); move++) {
      final Rectangle start = startOf(move);
      if (point.y >= start.y && point.y < start.y + start.height && point.x >= start.x &&
              point.x < start.x + MOVE_COLUMN_WIDTH) {
        return move;
      }
    }
    return -1;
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
