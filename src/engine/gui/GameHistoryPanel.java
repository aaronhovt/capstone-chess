package engine.gui;

import engine.board.Board;

import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.List;

/**
 * The move list beside the board: one row per move number, with the number in the first column,
 * White's move in the second and Black's in the third, each move in standard algebraic notation
 * with its check or mate sign.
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

  /** The scroll pane holding the move table. */
  private final JScrollPane scrollPane;

  /** Creates the panel, empty. */
  GameHistoryPanel() {
    super(new BorderLayout());
    final JTable table = new JTable(this.rows);
    table.setRowHeight(ROW_HEIGHT);
    table.getColumnModel().getColumn(0).setMaxWidth(NUMBER_COLUMN_WIDTH);
    this.scrollPane = new JScrollPane(table);
    this.scrollPane.setPreferredSize(PREFERRED_SIZE);
    add(this.scrollPane, BorderLayout.CENTER);
  }

  /**
   * Rebuilds the move table from the given log and scrolls to its end. Move numbers continue from
   * the move number of the position the log began from. When the log begins with a Black move,
   * its row shows "..." in White's column.
   *
   * @param board The board in the position after the last logged move.
   * @param moveLog The moves played and the notation each was played with.
   */
  void redo(final Board board, final Table.MoveLog moveLog) {
    final List<String[]> table = new ArrayList<>();
    final int firstPly = board.getPlyCount() - moveLog.size();
    for (int index = 0; index < moveLog.size(); index++) {
      final int ply = firstPly + index;
      final boolean white = ply % 2 == 0;
      if (white || table.isEmpty()) {
        table.add(new String[] { (ply / 2 + 1) + ".", white ? null : NO_MOVE, null });
      }
      table.getLast()[white ? 1 : 2] = moveLog.getNotation(index);
    }
    this.rows.replace(table);
    final JScrollBar vertical = this.scrollPane.getVerticalScrollBar();
    vertical.setValue(vertical.getMaximum());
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