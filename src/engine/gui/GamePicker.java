package engine.gui;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.RowFilter;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableRowSorter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Locale;

/**
 * The dialog that chooses one of the games in a file or on the clipboard. It lists the games in a
 * table, which a click on a column's header sorts by that column, and shows only the games whose
 * players, result, date or event hold the text typed into its filter, ignoring case. A double
 * click on a game, or OK or Enter with a game selected, loads that game; a game that cannot be
 * loaded is reported and the dialog stays open. Up and Down in the filter move the selection.
 * Cancel, Escape or closing the dialog loads nothing.
 *
 * @author Aaron Ho
 */
@SuppressWarnings("serial")
final class GamePicker extends JDialog {

  /** The names of the table's columns, those from White to Event being the tags they show. */
  private static final String[] COLUMNS =
          { "#", "White", "Black", "Result", "Date", "Event", "Moves" };

  /** The preferred widths of the table's columns, in pixels. */
  private static final int[] COLUMN_WIDTHS = { 50, 160, 160, 60, 90, 180, 60 };

  /** The index of the column of game numbers. */
  private static final int NUMBER_COLUMN = 0;

  /** The index of the column of move counts. */
  private static final int MOVES_COLUMN = 6;

  /** The games. */
  private final List<PgnReader.GameText> games;

  /** The height of a row of the table, in pixels. */
  private static final int ROW_HEIGHT = 22;

  /** The colour of the lines between the cells of the table. */
  private static final Color GRID_COLOR = new Color(0xE4E4E4);

  /** The table of games. */
  private final JTable table;

  /** The sorter and filter of the table's rows. */
  private final TableRowSorter<GameTableModel> sorter;

  /** The filter's text field. */
  private final JTextField filter = new JTextField(24);

  /** The game loaded, or {@code null} until one is. */
  private PgnReader.Game chosen;

  /**
   * Creates the dialog, hidden, with the first game selected.
   *
   * @param owner The window the dialog belongs to.
   * @param source What the games were read from, which starts the title, as "Load PGN:
   *               games.pgn".
   * @param listing The games.
   */
  GamePicker(final Window owner, final String source, final PgnReader.Listing listing) {
    super(owner, title(source, listing), ModalityType.APPLICATION_MODAL);
    this.games = listing.games();
    final GameTableModel model = new GameTableModel(this.games);
    this.table = new JTable(model);
    this.sorter = new TableRowSorter<>(model);
    this.table.setRowSorter(this.sorter);
    this.table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    this.table.setFillsViewportHeight(true);
    this.table.setGridColor(GRID_COLOR);
    this.table.setRowHeight(ROW_HEIGHT);
    for (int column = 0; column < COLUMN_WIDTHS.length; column++) {
      this.table.getColumnModel().getColumn(column).setPreferredWidth(COLUMN_WIDTHS[column]);
    }
    this.table.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
            .put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "none");
    this.table.addMouseListener(new MouseAdapter() {
      @Override
      public void mouseClicked(final MouseEvent event) {
        if (event.getClickCount() == 2 &&
                GamePicker.this.table.rowAtPoint(event.getPoint()) >= 0) {
          load();
        }
      }
    });
    this.filter.getDocument().addDocumentListener(new DocumentListener() {
      @Override
      public void insertUpdate(final DocumentEvent event) {
        applyFilter();
      }

      @Override
      public void removeUpdate(final DocumentEvent event) {
        applyFilter();
      }

      @Override
      public void changedUpdate(final DocumentEvent event) {
        applyFilter();
      }
    });
    this.filter.addKeyListener(new KeyAdapter() {
      @Override
      public void keyPressed(final KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.VK_DOWN) {
          moveSelection(1);
          event.consume();
        } else if (event.getKeyCode() == KeyEvent.VK_UP) {
          moveSelection(-1);
          event.consume();
        }
      }
    });

    final JPanel filterRow = new JPanel(new BorderLayout(8, 0));
    filterRow.add(new JLabel("Filter"), BorderLayout.WEST);
    filterRow.add(this.filter, BorderLayout.CENTER);

    final JScrollPane scroller = new JScrollPane(this.table);
    scroller.setPreferredSize(new Dimension(780, 400));

    final JButton confirm = new JButton("OK");
    confirm.addActionListener(event -> load());
    final JButton cancel = new JButton("Cancel");
    cancel.addActionListener(event -> setVisible(false));
    final JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
    buttons.add(confirm);
    buttons.add(cancel);

    final JPanel content = new JPanel(new BorderLayout(0, 8));
    content.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
    content.add(filterRow, BorderLayout.NORTH);
    content.add(scroller, BorderLayout.CENTER);
    content.add(buttons, BorderLayout.SOUTH);
    setContentPane(content);
    getRootPane().setDefaultButton(confirm);
    getRootPane().registerKeyboardAction(event -> setVisible(false),
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
    pack();
    setLocationRelativeTo(owner);
    selectRow(0);
  }

  /**
   * Returns the dialog's title, which names what the games were read from and the number listed.
   *
   * @param source What the games were read from.
   * @param listing The games.
   * @return The title.
   */
  private static String title(final String source, final PgnReader.Listing listing) {
    final String count = String.format("%,d games", listing.games().size());
    return source + " (" + (listing.more() ? "first " + count : count) + ")";
  }

  /**
   * Shows the dialog and returns once it is closed.
   *
   * @return The game loaded, or {@code null} if none was.
   */
  PgnReader.Game choose() {
    setVisible(true);
    dispose();
    return this.chosen;
  }

  /** Shows only the games the filter's text matches, and selects the first of them. */
  private void applyFilter() {
    final String text = this.filter.getText().strip().toLowerCase(Locale.ROOT);
    this.sorter.setRowFilter(text.isEmpty() ? null : new RowFilter<GameTableModel, Integer>() {
      @Override
      public boolean include(final Entry<? extends GameTableModel, ? extends Integer> entry) {
        for (int column = NUMBER_COLUMN + 1; column < MOVES_COLUMN; column++) {
          if (entry.getStringValue(column).toLowerCase(Locale.ROOT).contains(text)) {
            return true;
          }
        }
        return false;
      }
    });
    selectRow(0);
  }

  /**
   * Moves the selection up or down the rows shown, stopping at the first and last.
   *
   * @param rows The rows to move by, down if positive.
   */
  private void moveSelection(final int rows) {
    final int last = this.table.getRowCount() - 1;
    selectRow(Math.clamp(this.table.getSelectedRow() + rows, 0, Math.max(0, last)));
  }

  /**
   * Selects a row shown and scrolls it into view, or clears the selection if there is no such row.
   *
   * @param row The row, counted among the rows shown in their order.
   */
  private void selectRow(final int row) {
    if (row >= this.table.getRowCount()) {
      this.table.clearSelection();
      return;
    }
    this.table.setRowSelectionInterval(row, row);
    this.table.scrollRectToVisible(this.table.getCellRect(row, 0, true));
  }

  /**
   * Loads the selected game and hides the dialog, or reports why the game cannot be loaded and
   * leaves the dialog open. Does nothing if no game is selected.
   */
  private void load() {
    final int row = this.table.getSelectedRow();
    if (row < 0) {
      return;
    }
    final int index = this.table.convertRowIndexToModel(row);
    try {
      this.chosen = PgnReader.replay(this.games.get(index));
    } catch (final IllegalArgumentException exception) {
      JOptionPane.showMessageDialog(this, "Game " + (index + 1) + ": " + exception.getMessage(),
              "Invalid PGN", JOptionPane.ERROR_MESSAGE);
      return;
    }
    setVisible(false);
  }

  /**
   * The games as table rows: the game's number in the file, its White, Black, Result, Date and
   * Event tags, empty where it has none, and its number of moves, half the moves of its main
   * line rounded up.
   */
  @SuppressWarnings("serial")
  private static final class GameTableModel extends AbstractTableModel {

    /** The games. */
    private final List<PgnReader.GameText> games;

    /**
     * Creates the rows of the given games.
     *
     * @param games The games.
     */
    GameTableModel(final List<PgnReader.GameText> games) {
      this.games = games;
    }

    @Override
    public int getRowCount() {
      return this.games.size();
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
      return column == NUMBER_COLUMN || column == MOVES_COLUMN ? Integer.class : String.class;
    }

    @Override
    public Object getValueAt(final int row, final int column) {
      final PgnReader.GameText game = this.games.get(row);
      return switch (column) {
        case NUMBER_COLUMN -> row + 1;
        case MOVES_COLUMN -> (game.mainLineLength() + 1) / 2;
        default -> game.tag(COLUMNS[column]);
      };
    }
  }
}
