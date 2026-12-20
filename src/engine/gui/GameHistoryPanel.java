package engine.gui;

import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/**
 * The move list beside the board: one row per move number, with the number in the first column,
 * White's move in the second and Black's in the third, each move in standard algebraic notation
 * with its check or mate sign. The move that led to the position on the board is highlighted, and
 * clicking a move asks for the position after it.
 *
 * @author Aaron Ho
 */
@SuppressWarnings("serial")
final class GameHistoryPanel extends JPanel {

  /** The size the panel asks the window for. */
  private static final Dimension PREFERRED_SIZE = new Dimension(250, 40);

  /** The height of a row of the move table, in pixels. */
  private static final int ROW_HEIGHT = 15;

  /** The width of the move number column, in pixels. */
  private static final int NUMBER_COLUMN_WIDTH = 40;

  /** The text in White's column of a row whose White move was played before the log began. */
  private static final String NO_MOVE = "...";

  /** The rows of the move table. */
  private final MoveRows rows = new MoveRows();

  /** The move table. */
  private final JTable table;

  /** The ply count of the position the log began from. */
  private int firstPly;

  /** The number of moves in the log. */
  private int moveCount;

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
    this.table = new JTable(this.rows);
    this.table.setRowHeight(ROW_HEIGHT);
    this.table.setRowSelectionAllowed(false);
    this.table.setColumnSelectionAllowed(false);
    this.table.getTableHeader().setReorderingAllowed(false);
    this.table.getColumnModel().getColumn(0).setMaxWidth(NUMBER_COLUMN_WIDTH);
    this.table.setDefaultRenderer(String.class, new MoveCellRenderer());
    this.table.addMouseListener(new MouseAdapter() {
      @Override
      public void mousePressed(final MouseEvent event) {
        if (!SwingUtilities.isLeftMouseButton(event)) {
          return;
        }
        final int move = moveAt(GameHistoryPanel.this.table.rowAtPoint(event.getPoint()),
                GameHistoryPanel.this.table.columnAtPoint(event.getPoint()));
        if (move >= 0) {
          moveChosen.accept(move + 1);
        }
      }
    });
    final JScrollPane scrollPane = new JScrollPane(this.table);
    scrollPane.setPreferredSize(PREFERRED_SIZE);
    add(scrollPane, BorderLayout.CENTER);
  }

  /**
   * Rebuilds the move table from the given log, highlights the move that led to the position
   * shown, and scrolls that move into view, or to the top when no move is highlighted. Move
   * numbers continue from the move number of the position the log began from. When the log begins
   * with a Black move, its row shows "..." in White's column.
   *
   * @param moveLog Every move of the line and the notation each was played with.
   * @param shownMoves The number of moves of the line that lead to the position shown.
   */
  void redo(final Table.MoveLog moveLog, final int shownMoves) {
    final List<String[]> cells = new ArrayList<>();
    this.firstPly = moveLog.getStartPlyCount();
    this.moveCount = moveLog.lineLength();
    this.shownMove = shownMoves - 1;
    for (int index = 0; index < this.moveCount; index++) {
      final int ply = this.firstPly + index;
      final boolean white = ply % 2 == 0;
      if (white || cells.isEmpty()) {
        cells.add(new String[] { (ply / 2 + 1) + ".", white ? null : NO_MOVE, null });
      }
      cells.getLast()[white ? 1 : 2] = moveLog.getNotation(index);
    }
    this.rows.replace(cells);
    SwingUtilities.invokeLater(this::scrollToShownMove);
  }

  /** Scrolls the highlighted move into view, or the table to its top when none is highlighted. */
  private void scrollToShownMove() {
    final Rectangle cell = this.shownMove < 0 ? this.table.getCellRect(0, 0, true) :
            this.table.getCellRect(rowOf(this.shownMove), columnOf(this.shownMove), true);
    this.table.scrollRectToVisible(cell);
  }

  /**
   * Returns the row of the move table that holds the move at the given index.
   *
   * @param move The index of the move in the log.
   * @return The row.
   */
  private int rowOf(final int move) {
    return (this.firstPly + move) / 2 - this.firstPly / 2;
  }

  /**
   * Returns the column of the move table that holds the move at the given index.
   *
   * @param move The index of the move in the log.
   * @return 1 for a White move, 2 for a Black move.
   */
  private int columnOf(final int move) {
    return (this.firstPly + move) % 2 + 1;
  }

  /**
   * Returns the index of the move in the given cell of the move table.
   *
   * @param row The row, or -1.
   * @param column The column, or -1.
   * @return The index of the move in the log, or -1 if the cell holds no move.
   */
  private int moveAt(final int row, final int column) {
    if (row < 0 || column < 1) {
      return -1;
    }
    final int move = (this.firstPly / 2 + row) * 2 + column - 1 - this.firstPly;
    return move >= 0 && move < this.moveCount ? move : -1;
  }

  /** Draws each cell of the move table, with the highlighted move in the selection colours. */
  private final class MoveCellRenderer extends DefaultTableCellRenderer {

    /** Creates the renderer. */
    private MoveCellRenderer() {
    }

    @Override
    public Component getTableCellRendererComponent(final JTable table, final Object value,
            final boolean selected, final boolean focused, final int row, final int column) {
      super.getTableCellRendererComponent(table, value, false, false, row, column);
      final boolean shown = GameHistoryPanel.this.shownMove >= 0 &&
              row == rowOf(GameHistoryPanel.this.shownMove) &&
              column == columnOf(GameHistoryPanel.this.shownMove);
      setBackground(shown ? table.getSelectionBackground() : table.getBackground());
      setForeground(shown ? table.getSelectionForeground() : table.getForeground());
      return this;
    }
  }

  /** The table model of the move table, a list of rows of three cells each. */
  private static final class MoveRows extends AbstractTableModel {

    /** The column headings. */
    private static final String[] COLUMNS = { "", "White", "Black" };

    /**
     * The rows, each holding the move number and White's and Black's move text, {@code null}
     * where there is no move.
     */
    private List<String[]> rows = List.of();

    /** Creates the model with no rows. */
    private MoveRows() {
    }

    /**
     * Replaces every row of the table.
     *
     * @param rows The new rows.
     */
    void replace(final List<String[]> rows) {
      this.rows = rows;
      fireTableDataChanged();
    }

    @Override
    public int getRowCount() {
      return this.rows.size();
    }

    @Override
    public int getColumnCount() {
      return COLUMNS.length;
    }

    @Override
    public String getColumnName(final int column) {
      return COLUMNS[column];
    }

    @Override
    public Class<?> getColumnClass(final int column) {
      return String.class;
    }

    @Override
    public Object getValueAt(final int row, final int column) {
      return this.rows.get(row)[column];
    }
  }
}
