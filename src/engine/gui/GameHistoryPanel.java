package engine.gui;

import javax.swing.BorderFactory;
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
import java.awt.Graphics;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The move list beside the board: one line of text per move number, with the number first, White's
 * move in a second column and Black's in a third, each move in standard algebraic notation with
 * its check or mate sign and the symbols of its glyphs. Each side line that leaves the main line is
 * an indented paragraph under the line of the move it replaces, with the side lines that leave it
 * in brackets after the moves they replace. Comments are in italics, without the commands in them
 * such as "[%clk 0:03:00]": those on the main line in an indented paragraph under their move, with
 * Black's reply to a move of White's that has one on a new line, and those in a side line beside
 * their move. The move that led to the position on the board is highlighted, and a listener is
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

  /** The least width of White's column and of Black's, in pixels. */
  private static final int MINIMUM_MOVE_COLUMN_WIDTH = 60;

  /** The space between the edges of the panel and the text, in pixels. */
  private static final int PADDING = 6;

  /** The colour behind the highlighted move. */
  private static final Color SHOWN_MOVE_COLOR = new Color(0xF0D98C);

  /** The colour of the side lines and comments. */
  private static final Color SIDE_LINE_COLOR = new Color(90, 90, 90);

  /** The space between a move number and its move in a side line, where no line is broken. */
  private static final char NO_BREAK_SPACE = '\u00a0';

  /** The text in White's column of a line that begins with a Black move. */
  private static final String NO_MOVE = "...";

  /**
   * The symbols shown for glyphs that judge the position rather than the move, by their codes.
   * The glyphs of {@link MoveTree#GLYPH_SYMBOLS} are shown too, and no others.
   */
  private static final Map<Integer, String> POSITION_SYMBOLS = Map.of(10, "=", 13, "\u221e",
          14, "+/=", 15, "=/+", 16, "\u00b1", 17, "-/+", 18, "+-", 19, "-+", 146, "N");

  /** A command to a program in a comment, such as "[%clk 0:03:00]". */
  private static final Pattern COMMENT_COMMAND = Pattern.compile("\\[%[^\\]]*\\]");

  /** The text of the moves. */
  private final JTextPane pane = createPane();

  /** The names of the columns, above the moves. */
  private final JTextPane header = createPane();

  /** The width of White's column and of Black's, in pixels. */
  private int moveColumnWidth = MINIMUM_MOVE_COLUMN_WIDTH;

  /** The painter of the highlighted move. */
  private final Highlighter.HighlightPainter painter =
          new DefaultHighlighter.DefaultHighlightPainter(SHOWN_MOVE_COLOR);

  /** The moves in the text, in the order they appear. */
  private final List<ListedMove> moves = new ArrayList<>();

  /** The paragraphs of the text that are indented. */
  private final List<Range> paragraphs = new ArrayList<>();

  /** The comments in the text. */
  private List<Range> comments = new ArrayList<>();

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
    this.pane.addComponentListener(new ComponentAdapter() {
      @Override
      public void componentResized(final ComponentEvent event) {
        fitColumns();
      }
    });
    this.header.setFocusable(false);
    this.header.setForeground(Card.FAINT_TEXT);
    setColumnText(this.header, "\tWhite\tBlack");
    setOpaque(false);
    setBorder(BorderFactory.createEmptyBorder(PADDING, PADDING, PADDING, PADDING));
    final JScrollPane scrollPane = new JScrollPane(this.pane);
    scrollPane.setBorder(BorderFactory.createEmptyBorder());
    scrollPane.setBackground(Card.FACE);
    scrollPane.setColumnHeaderView(this.header);
    scrollPane.getViewport().setBackground(Card.FACE);
    scrollPane.getColumnHeader().setBackground(Card.FACE);
    scrollPane.setPreferredSize(PREFERRED_SIZE);
    add(scrollPane, BorderLayout.CENTER);
  }

  @Override
  protected void paintComponent(final Graphics graphics) {
    Card.paint(graphics, getWidth(), getHeight());
  }

  /** Gives White's column and Black's half each of the width the move numbers leave. */
  private void fitColumns() {
    final int width = Math.max(MINIMUM_MOVE_COLUMN_WIDTH,
            (this.pane.getWidth() - NUMBER_COLUMN_WIDTH) / 2);
    if (width != this.moveColumnWidth) {
      this.moveColumnWidth = width;
      for (final JTextPane columns : List.of(this.header, this.pane)) {
        final StyledDocument document = columns.getStyledDocument();
        document.setParagraphAttributes(0, document.getLength() + 1, columnTabs(), false);
      }
    }
  }

  /**
   * Returns the tabs that put text at the starts of White's column and Black's.
   *
   * @return The attributes that set them.
   */
  private SimpleAttributeSet columnTabs() {
    final SimpleAttributeSet columns = new SimpleAttributeSet();
    StyleConstants.setTabSet(columns, new TabSet(new TabStop[] {
            new TabStop(NUMBER_COLUMN_WIDTH),
            new TabStop(NUMBER_COLUMN_WIDTH + this.moveColumnWidth) }));
    return columns;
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
    pane.setBackground(Card.FACE);
    pane.setCursor(Cursor.getDefaultCursor());
    return pane;
  }

  /**
   * Replaces the text of a text pane, with the tabs in each line set to the starts of White's
   * column and Black's and nothing left of the indents and styles of the text before.
   *
   * @param pane The text pane.
   * @param text The text.
   */
  private void setColumnText(final JTextPane pane, final String text) {
    pane.setText(text);
    final SimpleAttributeSet columns = columnTabs();
    StyleConstants.setLeftIndent(columns, 0);
    final StyledDocument document = pane.getStyledDocument();
    document.setParagraphAttributes(0, text.length() + 1, columns, false);
    document.setCharacterAttributes(0, text.length() + 1, SimpleAttributeSet.EMPTY, true);
  }

  /**
   * Shows the moves of the given tree, highlights the move that led to the position shown, and
   * scrolls that move into view, or to the top when no move is highlighted. Move numbers continue
   * from the move number of the position the game began from. A line that begins with a Black
   * move shows "..." in White's column.
   *
   * @param tree The moves of the game and its side lines.
   * @param shown The move that led to the position shown, or the start of the tree.
   */
  void redo(final MoveTree tree, final MoveTree.Node shown) {
    final StringBuilder lines = new StringBuilder();
    final List<Range> shownComments = this.comments;
    this.comments = new ArrayList<>();
    this.paragraphs.clear();
    this.moves.clear();
    appendRemarks(lines, tree.getStart());
    MoveTree.Node node = tree.getStart().getFirstReply();
    while (node != null) {
      final int ply = tree.getStartPlyCount() + node.getDepth() - 1;
      lines.append(lines.isEmpty() ? "" : "\n").append(ply / 2 + 1).append(".\t");
      if (ply % 2 != 0) {
        lines.append(NO_MOVE).append('\t');
      }
      appendMove(lines, node, true);
      final MoveTree.Node reply = ply % 2 == 0 && remarks(node).isEmpty() ?
              node.getFirstReply() : null;
      if (reply != null) {
        lines.append('\t');
        appendMove(lines, reply, true);
      }
      appendRemarks(lines, node);
      appendSideLines(lines, tree, node);
      if (reply != null) {
        appendRemarks(lines, reply);
        appendSideLines(lines, tree, reply);
      }
      node = reply == null ? node.getFirstReply() : reply.getFirstReply();
    }
    if (!this.text.contentEquals(lines) || !this.comments.equals(shownComments)) {
      this.text = lines.toString();
      setColumnText(this.pane, this.text);
      styleText();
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
   * Appends a move's notation and the symbols of its glyphs to the text and records where they
   * are. The symbols for the move follow its notation at once, and those for the position each
   * follow a space.
   *
   * @param lines The text.
   * @param node The move.
   * @param inColumn Whether the move is on the main line, in White's column or Black's.
   */
  private void appendMove(final StringBuilder lines, final MoveTree.Node node,
          final boolean inColumn) {
    final int start = lines.length();
    lines.append(node.getNotation());
    for (final int code : node.getGlyphs()) {
      if (code >= 1 && code <= MoveTree.GLYPH_SYMBOLS.size()) {
        lines.append(MoveTree.GLYPH_SYMBOLS.get(code - 1));
      }
    }
    for (final int code : node.getGlyphs()) {
      if (POSITION_SYMBOLS.containsKey(code)) {
        lines.append(NO_BREAK_SPACE).append(POSITION_SYMBOLS.get(code));
      }
    }
    this.moves.add(new ListedMove(node, start, lines.length(), inColumn));
  }

  /**
   * Returns the text shown for comments: the comments without the commands in them, parted by
   * spaces.
   *
   * @param comments The comments.
   * @return The text, empty if there are no comments or they hold only commands.
   */
  private static String shownText(final List<String> comments) {
    return COMMENT_COMMAND.matcher(String.join(" ", comments)).replaceAll(" ").strip()
            .replaceAll(" +", " ");
  }

  /**
   * Returns the text shown for the comments before and after a move of the main line, or for the
   * comments on the game.
   *
   * @param node The move, or the start of the tree.
   * @return The text, empty if there is none to show.
   */
  private static String remarks(final MoveTree.Node node) {
    return (shownText(node.getCommentsBefore()) + " " + shownText(node.getComments())).strip();
  }

  /**
   * Appends text shown for comments and records where it is.
   *
   * @param lines The text of the list.
   * @param comment The text shown for the comments.
   */
  private void appendComment(final StringBuilder lines, final String comment) {
    final int start = lines.length();
    lines.append(comment);
    this.comments.add(new Range(start, lines.length()));
  }

  /**
   * Appends a paragraph for the comments on a move of the main line, or on the game, if there are
   * any to show.
   *
   * @param lines The text.
   * @param node The move, or the start of the tree.
   */
  private void appendRemarks(final StringBuilder lines, final MoveTree.Node node) {
    final String remarks = remarks(node);
    if (!remarks.isEmpty()) {
      lines.append(lines.isEmpty() ? "" : "\n");
      final int start = lines.length();
      appendComment(lines, remarks);
      this.paragraphs.add(new Range(start, lines.length()));
    }
  }

  /**
   * Appends a paragraph for each side line that replaces a move of the main line.
   *
   * @param lines The text.
   * @param tree The moves of the game and its side lines.
   * @param node The move.
   */
  private void appendSideLines(final StringBuilder lines, final MoveTree tree,
          final MoveTree.Node node) {
    for (final MoveTree.Node side : node.getParent().getSideReplies()) {
      lines.append('\n');
      final int start = lines.length();
      appendSideLine(lines, tree, side);
      this.paragraphs.add(new Range(start, lines.length()));
    }
  }

  /**
   * Appends the moves of a side line, each with the comments to show on it, and each side line
   * that leaves it in brackets after the move it replaces. White's moves have their move number
   * before them, and so does a Black move that begins the line or follows a comment or a bracket,
   * with "..." after the number.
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
      final String before = shownText(node.getCommentsBefore());
      if (!before.isEmpty()) {
        appendComment(lines, before);
        lines.append(' ');
        numbered = true;
      }
      if (ply % 2 == 0) {
        lines.append(ply / 2 + 1).append('.').append(NO_BREAK_SPACE);
      } else if (numbered) {
        lines.append(ply / 2 + 1).append("...").append(NO_BREAK_SPACE);
      }
      appendMove(lines, node, false);
      final String after = shownText(node.getComments());
      numbered = !after.isEmpty();
      if (numbered) {
        lines.append(' ');
        appendComment(lines, after);
      }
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
   * Indents the paragraphs of side lines and comments to White's column, gives them their colour,
   * and puts the comments in italics.
   */
  private void styleText() {
    final SimpleAttributeSet indented = new SimpleAttributeSet();
    StyleConstants.setLeftIndent(indented, NUMBER_COLUMN_WIDTH);
    final SimpleAttributeSet coloured = new SimpleAttributeSet();
    StyleConstants.setForeground(coloured, SIDE_LINE_COLOR);
    final SimpleAttributeSet italic = new SimpleAttributeSet();
    StyleConstants.setItalic(italic, true);
    final StyledDocument document = this.pane.getStyledDocument();
    for (final Range paragraph : this.paragraphs) {
      final int length = paragraph.end - paragraph.start;
      document.setParagraphAttributes(paragraph.start, length, indented, false);
      document.setCharacterAttributes(paragraph.start, length, coloured, false);
    }
    for (final Range comment : this.comments) {
      document.setCharacterAttributes(comment.start, comment.end - comment.start, italic, false);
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
   * the point, or one of a side line whose text does, on either line if it is broken over two.
   *
   * @param point The point, in the text pane.
   * @return The move, or {@code null} if there is none there.
   */
  private MoveTree.Node moveAt(final Point point) {
    for (final ListedMove move : this.moves) {
      final Rectangle start = placeOf(move.start);
      final Rectangle end = placeOf(move.end);
      final boolean broken = !move.inColumn && end.y > start.y;
      final int right = move.inColumn ? start.x + this.moveColumnWidth : end.x;
      if (isOnLine(point, start) && point.x >= start.x && (broken || point.x < right) ||
              broken && isOnLine(point, end) && point.x < right) {
        return move.node;
      }
    }
    return null;
  }

  /**
   * Returns whether a point is on the same line of text as a character.
   *
   * @param point The point, in the text pane.
   * @param place The place of the character, as {@link #placeOf} gives it.
   * @return {@code true} if the point is no higher and no lower than the character's line.
   */
  private static boolean isOnLine(final Point point, final Rectangle place) {
    return point.y >= place.y && point.y < place.y + place.height;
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
   * @param end The offset in the text just past the last character of its notation and symbols.
   * @param inColumn Whether it is on the main line, in White's column or Black's.
   */
  private record ListedMove(MoveTree.Node node, int start, int end, boolean inColumn) {
  }

  /**
   * A stretch of the text.
   *
   * @param start The offset in the text of its first character.
   * @param end The offset in the text just past its last character.
   */
  private record Range(int start, int end) {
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
