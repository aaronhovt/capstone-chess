package engine.gui;

import engine.Alliance;
import engine.board.Board;
import engine.board.BoardUtils;
import engine.board.FenParser;
import engine.board.FenWriter;
import engine.board.Move;
import engine.board.MoveCode;
import engine.piece.Piece;
import engine.player.Player;
import engine.search.AlphaBeta;
import engine.search.TimeAllocation;

import javax.swing.ButtonGroup;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.KeyStroke;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;

/**
 * The game window: the board with its evaluation bar, the move list, the engine panel, and the
 * Options and View menus. A
 * human plays a side by clicking squares, and the computer plays the sides the Setup Game dialog
 * gives it, searching on a background thread under the time control that dialog sets. Under a
 * game clock both sides' clocks are shown above the move list, and a side whose clock runs out
 * loses. Options, Move now, or the space bar while the computer is searching, makes it play the
 * best move it has found so far. In analysis mode the human moves for both sides, the clocks stop,
 * and the engine searches the position without limit, showing the lines the View menu asks for
 * and an arrow for the best move. The left and right arrow keys, Home and End, or a click on a
 * move in the move list, go to an earlier or later position of the game. During a game that only
 * changes the position shown, while the game goes on; in analysis mode it changes the position
 * analysed, and the moves stepped back over are kept until a different move is played. Options,
 * Copy FEN copies the position on the board, Save PGN writes the whole line to a file, and Load
 * PGN and Paste PGN, or Ctrl+V, replace the game with a game from a file or the clipboard.
 * Everything else runs on the event dispatch thread.
 *
 * @author Aaron Ho
 * @author dareTo81
 */
public final class Table {

  /**
   * The depth a search limited by time, or not limited, is held to, as UCI holds such searches.
   */
  private static final int TIME_LIMITED_DEPTH = 64;

  /** The numbers of lines the View menu offers for analysis. */
  private static final int[] ANALYSIS_LINE_CHOICES = { 1, 2, 3, 5 };

  /** The number of lines analysis shows until another is chosen. */
  private static final int DEFAULT_ANALYSIS_LINES = 3;

  /** The milliseconds of its remaining clock the computer never plans to spend on a move. */
  private static final long MOVE_OVERHEAD_MILLIS = 50;

  /** The milliseconds between updates of the clocks shown while a clock runs. */
  private static final int CLOCK_TICK_MILLIS = 100;

  /** The form of the Date tag of a saved game. */
  private static final DateTimeFormatter PGN_DATE = DateTimeFormatter.ofPattern("yyyy.MM.dd");

  /** The name a saved game gives a side the computer plays. */
  private static final String COMPUTER_NAME = "Capstone Chess";

  /** The name a saved game gives a side a human plays. */
  private static final String HUMAN_NAME = "Human";

  /** The most games of one file or clipboard text Load PGN and Paste PGN list. */
  private static final int MOST_LISTED_GAMES = 10_000;

  /** The view of the board. */
  private final BoardView boardView;

  /** The move list beside the board. */
  private final GameHistoryPanel historyPanel;

  /** The engine panel below the board, showing the computer's latest finished iteration. */
  private final EnginePanel enginePanel = new EnginePanel(this::moveNow);

  /** The clocks above the move list, shown only under a game clock. */
  private final ClockPanel clockPanel = new ClockPanel();

  /** The timer that updates the clocks shown and ends the game when a clock runs out. */
  private final Timer clockTimer = new Timer(CLOCK_TICK_MILLIS, event -> clockTicked());

  /** The Setup Game dialog, which says who plays each side and how long the computer searches. */
  private final GameSetup setup;

  /** The Move now menu item, enabled only while a search is running. */
  private final JMenuItem moveNowItem = menuItem("Move now", KeyEvent.VK_N, this::moveNow);

  /** The moves of the line being played, from the position the game began from. */
  private final MoveLog moveLog = new MoveLog(Board.createStandardBoard());

  /** The position being played. */
  private Board board = Board.createStandardBoard();

  /** The day the game began, or today for a loaded game that does not give a whole date. */
  private LocalDate gameDate = LocalDate.now();

  /** The tags the game was loaded with, by name, or {@code null} if it was not loaded. */
  private SequencedMap<String, String> loadedTags;

  /** The notations of the moves the game was loaded with, empty if it was not loaded. */
  private List<String> loadedMoves = List.of();

  /**
   * The file dialog of Save PGN and Load PGN, created on first use and reused so it keeps its
   * folder.
   */
  private JFileChooser pgnChooser;

  /** The clocks of the game under a game clock, or {@code null} under any other time control. */
  private GameClock clock;

  /** The square of the piece the human has selected, or -1. */
  private int selectedSquare = -1;

  /**
   * The earlier position shown on the board while the game's moves are browsed, or {@code null}
   * while the board shows the position being played.
   */
  private Board browsedBoard;

  /** The number of moves that lead to the browsed position, while one is shown. */
  private int browsedMoves;

  /** Whether the window is in analysis mode. */
  private boolean analysing;

  /** The number of lines analysis shows. */
  private int analysisLines = DEFAULT_ANALYSIS_LINES;

  /** The search running now, or {@code null}. */
  private EngineSearch activeSearch;

  /**
   * Whether the position changed while a search was running, so the game must be looked at again
   * once that search finishes.
   */
  private boolean restartEngineAfterSearch;

  /**
   * The engine that plays the computer's moves, created on the first search, with the default
   * transposition table size and one search thread per available processor, and reused for the
   * rest of the session.
   */
  private AlphaBeta engine;

  /** Builds and shows the window, starting from the standard position. */
  private Table() {
    final JFrame frame = new JFrame("Capstone Chess");
    frame.setJMenuBar(createMenuBar());
    this.boardView = new BoardView(new BoardView.BoardListener() {
      @Override
      public boolean canPickUp(final int square) {
        return isOwnPieceOnHumanTurn(square);
      }

      @Override
      public void squareClicked(final int square, final MouseEvent event) {
        Table.this.squareClicked(square, event);
      }

      @Override
      public void pieceDropped(final int origin, final int destination) {
        Table.this.pieceDropped(origin, destination);
      }
    });
    this.historyPanel = new GameHistoryPanel(this::goToMove);
    this.setup = new GameSetup(frame, true);
    this.clockPanel.setVisible(false);
    final JPanel sidePanel = new JPanel(new BorderLayout());
    sidePanel.add(this.clockPanel, BorderLayout.NORTH);
    sidePanel.add(this.historyPanel, BorderLayout.CENTER);
    frame.add(this.boardView, BorderLayout.CENTER);
    frame.add(sidePanel, BorderLayout.EAST);
    frame.add(this.enginePanel, BorderLayout.SOUTH);
    JDialog.setDefaultLookAndFeelDecorated(true);
    frame.setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
    frame.setExtendedState(JFrame.MAXIMIZED_BOTH);
    KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(
            event -> isMoveNowKey(event, frame) || isNavigationKey(event, frame) ||
                    isPasteKey(event, frame));
    frame.setVisible(true);
  }

  /** Opens the game window, on the event dispatch thread. May be called from any thread. */
  public static void open() {
    SwingUtilities.invokeLater(() -> new Table().afterPositionChange());
  }

  /**
   * Creates the menu bar and its Options and View menus.
   *
   * @return The menu bar.
   */
  private JMenuBar createMenuBar() {
    final JMenu options = new JMenu("Options");
    options.setMnemonic(KeyEvent.VK_O);
    options.add(menuItem("New Game", KeyEvent.VK_P, () -> startFrom(Board.createStandardBoard())));
    options.add(menuItem("Undo last move", KeyEvent.VK_M, this::undoLastMove));
    this.moveNowItem.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0));
    this.moveNowItem.setEnabled(false);
    options.add(this.moveNowItem);
    options.add(menuItem("Load FEN", KeyEvent.VK_F, this::loadPosition));
    options.add(menuItem("Copy FEN", KeyEvent.VK_C, this::copyPosition));
    options.add(menuItem("Save PGN...", KeyEvent.VK_V, this::saveGame));
    options.add(menuItem("Load PGN...", KeyEvent.VK_L, this::loadGame));
    final JMenuItem pasteItem = menuItem("Paste PGN", KeyEvent.VK_T, this::pasteGame);
    pasteItem.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_V,
            Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()));
    options.add(pasteItem);
    options.add(menuItem("Setup Game", KeyEvent.VK_S, this::changeSetup));
    final JCheckBoxMenuItem analysisMode = new JCheckBoxMenuItem("Analysis mode", false);
    analysisMode.setMnemonic(KeyEvent.VK_A);
    analysisMode.addActionListener(event -> setAnalysing(analysisMode.isSelected()));
    options.add(analysisMode);
    options.add(menuItem("Flip board", KeyEvent.VK_UNDEFINED, () -> {
      this.boardView.flip();
      redrawBoard();
      showClocks();
    }));
    final JMenu view = new JMenu("View");
    view.setMnemonic(KeyEvent.VK_V);
    final JCheckBoxMenuItem showEvaluation = new JCheckBoxMenuItem("Show evaluation", true);
    showEvaluation.setMnemonic(KeyEvent.VK_E);
    showEvaluation.addActionListener(event -> {
      this.boardView.setEvaluationShown(showEvaluation.isSelected());
      this.enginePanel.setEvaluationShown(showEvaluation.isSelected());
    });
    view.add(showEvaluation);
    final JCheckBoxMenuItem showBestMove = new JCheckBoxMenuItem("Show best move arrow", true);
    showBestMove.setMnemonic(KeyEvent.VK_B);
    showBestMove.addActionListener(
        event -> this.boardView.setBestMoveShown(showBestMove.isSelected()));
    view.add(showBestMove);
    final JMenu lines = new JMenu("Analysis lines");
    lines.setMnemonic(KeyEvent.VK_L);
    final ButtonGroup lineChoices = new ButtonGroup();
    for (final int count : ANALYSIS_LINE_CHOICES) {
      final JRadioButtonMenuItem choice = new JRadioButtonMenuItem(Integer.toString(count),
              count == DEFAULT_ANALYSIS_LINES);
      choice.addActionListener(event -> setAnalysisLines(count));
      lineChoices.add(choice);
      lines.add(choice);
    }
    view.add(lines);
    final JMenuBar menuBar = new JMenuBar();
    menuBar.add(options);
    menuBar.add(view);
    return menuBar;
  }

  /**
   * Creates a menu item that runs the given action when chosen.
   *
   * @param text The item's text.
   * @param mnemonic The item's mnemonic key, or {@link KeyEvent#VK_UNDEFINED} for none.
   * @param action The action.
   * @return The menu item.
   */
  private static JMenuItem menuItem(final String text, final int mnemonic, final Runnable action) {
    final JMenuItem item = new JMenuItem(text, mnemonic);
    item.addActionListener(event -> action.run());
    return item;
  }

  /**
   * Shows the Setup Game dialog, with the clocks stopped while it is open, and puts its choices
   * into effect. A search for a side that a human now plays is stopped and its move discarded. A
   * change of time control or of the clock's starting time or increment starts new clocks, each
   * with the full starting time, from the current position.
   */
  private void changeSetup() {
    if (this.clock != null) {
      this.clock.stop();
    }
    this.setup.promptUser();
    if (!isComputerToMove()) {
      stopSearch();
    }
    if (clockSettingsChanged()) {
      newClock();
    }
    afterPositionChange();
  }

  /**
   * Returns whether the clocks of the game no longer match the time control the Setup Game dialog
   * gives: a game clock where there is none or none where there is one, or a different starting
   * time or increment.
   *
   * @return {@code true} if the clocks must be replaced.
   */
  private boolean clockSettingsChanged() {
    if (this.setup.getTimeControl() != GameSetup.TimeControl.CLOCK) {
      return this.clock != null;
    }
    return this.clock == null || this.clock.getStartMillis() != this.setup.getClockMillis() ||
            this.clock.getIncrementMillis() != this.setup.getIncrementMillis();
  }

  /**
   * Replaces the clocks with new ones, stopped, each holding the starting time the Setup Game
   * dialog gives, under a game clock, or removes them under any other time control, and shows or
   * hides the clock panel to match.
   */
  private void newClock() {
    if (this.clock != null) {
      this.clock.stop();
    }
    this.clock = this.setup.getTimeControl() == GameSetup.TimeControl.CLOCK ?
            new GameClock(this.setup.getClockMillis(), this.setup.getIncrementMillis(),
                    this.moveLog.size()) : null;
    this.clockPanel.setVisible(this.clock != null && !this.analysing);
  }

  /**
   * Turns analysis mode on or off. Either way the running search is stopped and the engine panel
   * and the best move arrow are cleared. Turning it on stops the clocks, hides them and gives the
   * engine panel a row for each analysis line; turning it off drops the moves stepped back over,
   * sets the clocks to the times they held at the current position, or at the last position they
   * timed before it, shows them again and brings the engine panel back to one line row. The game
   * is then moved on.
   *
   * @param on Whether analysis mode is on.
   */
  private void setAnalysing(final boolean on) {
    this.analysing = on;
    stopSearch();
    if (!on) {
      this.moveLog.dropKeptMoves();
    }
    if (this.clock != null) {
      if (on) {
        this.clock.stop();
      } else {
        this.clock.restoreTimesAt(this.moveLog.size());
      }
    }
    this.clockPanel.setVisible(this.clock != null && !on);
    this.enginePanel.setLineCount(on ? this.analysisLines : 1);
    this.enginePanel.clear();
    this.boardView.showBestMove(-1, -1);
    this.selectedSquare = -1;
    afterPositionChange();
  }

  /**
   * Sets the number of lines analysis shows. In analysis mode the engine panel is given a row for
   * each and the search is started again to find them.
   *
   * @param count The number of lines, at least one.
   */
  private void setAnalysisLines(final int count) {
    this.analysisLines = count;
    if (this.analysing) {
      this.enginePanel.setLineCount(count);
      stopSearch();
      afterPositionChange();
    }
  }

  /**
   * Returns whether the computer is to move: whether, outside analysis mode, the Setup Game dialog
   * gives the side to move to the computer.
   *
   * @return {@code true} if the computer plays the side to move now.
   */
  private boolean isComputerToMove() {
    return !this.analysing && this.setup.isAIPlayer(this.board.currentPlayer());
  }

  /**
   * Returns whether a search for a move for the computer to play is running, as opposed to no
   * search or an analysis search.
   *
   * @return {@code true} if the computer is searching for a move to play.
   */
  private boolean isGameSearchRunning() {
    return this.activeSearch != null && !this.activeSearch.analysis;
  }

  /**
   * Starts the clock of the side to move if the game goes on, or stops both clocks if it has
   * ended, and runs the clock timer only while a clock runs. In analysis mode the clocks are
   * stopped whether or not the game goes on, and with no game clock the timer is only stopped.
   *
   * @param gameGoesOn Whether the game goes on.
   */
  private void runClock(final boolean gameGoesOn) {
    if (this.clock == null || this.analysing) {
      if (this.clock != null) {
        this.clock.stop();
      }
      this.clockTimer.stop();
      return;
    }
    if (gameGoesOn) {
      this.clock.start(this.board.currentPlayer().getAlliance());
      this.clockTimer.start();
    } else {
      this.clock.stop();
      this.clockTimer.stop();
    }
    showClocks();
  }

  /** Shows the clocks' times on the clock panel, with the side at the top of the board on top. */
  private void showClocks() {
    if (this.clock == null) {
      return;
    }
    this.clockPanel.showTimes(this.clock.remainingMillis(Alliance.WHITE),
            this.clock.remainingMillis(Alliance.BLACK), this.clock.getRunning(),
            this.boardView.isFlipped());
  }

  /**
   * Updates the clocks shown and, when the running clock has run out, stops it. With no search
   * running the game is then moved on, which reports the loss on time; a running search is asked
   * to stop instead, and the loss is reported when its move is refused.
   */
  private void clockTicked() {
    if (this.clock == null) {
      this.clockTimer.stop();
      return;
    }
    final Alliance running = this.clock.getRunning();
    if (running != null && this.clock.remainingMillis(running) <= 0) {
      this.clock.stop();
      this.clockTimer.stop();
      if (this.activeSearch != null) {
        stopSearch();
      } else {
        afterPositionChange();
      }
    }
    showClocks();
  }

  /**
   * Returns whether the side to move has run out of time on its clock.
   *
   * @return {@code true} if there is a game clock, the window is not in analysis mode and the side
   *     to move has no time left.
   */
  private boolean isOutOfTime() {
    return this.clock != null && !this.analysing &&
            this.clock.remainingMillis(this.board.currentPlayer().getAlliance()) <= 0;
  }

  /**
   * Returns whether a key event is a press, release or typing of the space bar, with no modifier,
   * in the game window while the computer is searching for a move to play, and if it is a press,
   * makes the computer move
   * now. The key events this returns {@code true} for go no further, so the component with the
   * keyboard focus does not receive them.
   *
   * @param event The key event.
   * @param frame The game window.
   * @return {@code true} if the event was taken as Move now.
   */
  private boolean isMoveNowKey(final KeyEvent event, final JFrame frame) {
    final boolean space = event.getID() == KeyEvent.KEY_TYPED ? event.getKeyChar() == ' '
            : event.getKeyCode() == KeyEvent.VK_SPACE;
    if (!space || event.getModifiersEx() != 0 || !isGameSearchRunning() ||
            !isInWindow(event, frame)) {
      return false;
    }
    if (event.getID() == KeyEvent.KEY_PRESSED) {
      moveNow();
    }
    return true;
  }

  /**
   * Returns whether a key event is a press or release of the left or right arrow key, Home or
   * End, with no modifier, in the game window while no menu is open, and if it is a press, goes
   * one move back, one move forward, to the start of the game or to the end of the line. The key
   * events this returns {@code true} for go no further, so the component with the keyboard focus
   * does not receive them.
   *
   * @param event The key event.
   * @param frame The game window.
   * @return {@code true} if the event was taken as a move through the game.
   */
  private boolean isNavigationKey(final KeyEvent event, final JFrame frame) {
    final int key = event.getKeyCode();
    final boolean navigation = key == KeyEvent.VK_LEFT || key == KeyEvent.VK_RIGHT ||
            key == KeyEvent.VK_HOME || key == KeyEvent.VK_END;
    if (event.getID() == KeyEvent.KEY_TYPED || !navigation || event.getModifiersEx() != 0 ||
            !isInWindow(event, frame) ||
            MenuSelectionManager.defaultManager().getSelectedPath().length > 0) {
      return false;
    }
    if (event.getID() == KeyEvent.KEY_PRESSED) {
      switch (key) {
        case KeyEvent.VK_LEFT -> goToMove(shownMoves() - 1);
        case KeyEvent.VK_RIGHT -> goToMove(shownMoves() + 1);
        case KeyEvent.VK_HOME -> goToMove(0);
        default -> goToMove(this.moveLog.lineLength());
      }
    }
    return true;
  }

  /**
   * Returns whether a key event is a press or release of V with the menu shortcut key, Ctrl on
   * Windows, and no other modifier, in the game window while no menu is open, and if it is a
   * press, does Paste PGN once the event has been handled. The key events this returns
   * {@code true} for go no further, so the component with the keyboard focus does not receive
   * them.
   *
   * @param event The key event.
   * @param frame The game window.
   * @return {@code true} if the event was taken as Paste PGN.
   */
  private boolean isPasteKey(final KeyEvent event, final JFrame frame) {
    if (event.getID() == KeyEvent.KEY_TYPED || event.getKeyCode() != KeyEvent.VK_V ||
            event.getModifiersEx() != Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx() ||
            !isInWindow(event, frame) ||
            MenuSelectionManager.defaultManager().getSelectedPath().length > 0) {
      return false;
    }
    if (event.getID() == KeyEvent.KEY_PRESSED) {
      SwingUtilities.invokeLater(this::pasteGame);
    }
    return true;
  }

  /**
   * Returns whether a key event comes from the game window itself or a component in it, rather
   * than from a dialog.
   *
   * @param event The key event.
   * @param frame The game window.
   * @return {@code true} if the event's component is the game window or lies in it.
   */
  private static boolean isInWindow(final KeyEvent event, final JFrame frame) {
    final Component source = event.getComponent();
    return source != null && (source == frame || SwingUtilities.getWindowAncestor(source) == frame);
  }

  /**
   * Returns the number of moves of the line that lead to the position on the board.
   *
   * @return The number of moves before the browsed position while one is shown, otherwise the
   *     number of moves played.
   */
  private int shownMoves() {
    return this.browsedBoard == null ? this.moveLog.size() : this.browsedMoves;
  }

  /**
   * Goes to the position after the given number of moves of the line, held between none and the
   * whole line, unless it is already on the board. In analysis mode the moves are taken back or
   * played again on the board and the position is analysed, as after an undo. Otherwise the
   * position is only shown: the selection and the promotion choice are cleared, and no piece can
   * be picked up until the board shows the position being played again, which it does once the
   * end of the line is reached or the game moves on.
   *
   * @param count The number of moves.
   */
  private void goToMove(final int count) {
    final int target = Math.clamp(count, 0, this.moveLog.lineLength());
    if (target == shownMoves()) {
      return;
    }
    if (this.analysing) {
      while (this.moveLog.size() > target) {
        this.board.unmakeMove();
        this.moveLog.stepBack();
      }
      while (this.moveLog.size() < target) {
        this.board.makeMove(this.moveLog.stepForward());
      }
      positionReplaced();
      return;
    }
    this.boardView.cancelPromotionChoice();
    this.selectedSquare = -1;
    this.browsedBoard = target == this.moveLog.size() ? null : this.moveLog.positionAfter(target);
    this.browsedMoves = target;
    this.historyPanel.redo(this.moveLog, target);
    redrawBoard();
  }

  /**
   * Makes the computer play the best move it has found so far, if it is searching for a move to
   * play. A search that has not finished its first iteration plays its move once that iteration
   * finishes.
   */
  private void moveNow() {
    if (isGameSearchRunning()) {
      stopSearch();
    }
  }

  /** Asks the running search, if there is one, to stop. */
  private void stopSearch() {
    if (this.activeSearch != null) {
      this.engine.requestStop();
    }
  }

  /**
   * Hides the promotion choice and the best move arrow if they are shown, returns the board to the
   * position being played if an earlier one is shown, brings every panel up to date with the
   * position, runs the clock of the side to move if the game goes on and stops the clocks if it
   * has ended, and moves the game on. Outside analysis mode that reports the end of the game if it
   * has ended, or starts a search if the computer is to move. In analysis mode it starts an
   * analysis search unless the game has ended, in which case the engine panel is cleared and
   * nothing is reported. While a search is still running, the game is moved on only once that
   * search finishes, so one search runs at a time; in analysis mode that search is asked to stop.
   * Starting a search for the computer's move prints a line to {@link System#out}.
   */
  private void afterPositionChange() {
    this.boardView.cancelPromotionChoice();
    this.boardView.showBestMove(-1, -1);
    this.browsedBoard = null;
    this.historyPanel.redo(this.moveLog, this.moveLog.size());
    redrawBoard();
    final Player toMove = this.board.currentPlayer();
    final String ending = endOfGameMessage(toMove);
    runClock(ending == null);
    if (this.activeSearch != null) {
      if (this.analysing) {
        stopSearch();
      }
      this.restartEngineAfterSearch = true;
      return;
    }
    if (this.analysing) {
      if (ending == null) {
        startSearch(true);
      } else {
        this.enginePanel.clear();
      }
    } else if (ending != null) {
      JOptionPane.showMessageDialog(this.boardView, ending, "Game Over",
              JOptionPane.INFORMATION_MESSAGE);
    } else if (isComputerToMove()) {
      System.out.println(toMove + " is thinking....");
      startSearch(false);
    }
  }

  /**
   * Starts a search of the current position, with Move now enabled only for a search for a move
   * to play.
   *
   * @param analysis Whether the search is an analysis search, which runs until it is stopped and
   *                 whose move is never played.
   */
  private void startSearch(final boolean analysis) {
    this.activeSearch = new EngineSearch(analysis);
    setMoveNowEnabled(!analysis);
    this.activeSearch.execute();
  }

  /**
   * Returns the message announcing the end of the game, if it has ended by the side to move
   * running out of time, checkmate, stalemate, threefold repetition, the fifty-move rule or
   * insufficient material.
   *
   * @param toMove The player to move.
   * @return The message, or {@code null} if the game goes on.
   */
  private String endOfGameMessage(final Player toMove) {
    if (isOutOfTime()) {
      return "Game Over: Player " + toMove + " has run out of time!";
    }
    if (toMove.isInCheckMate()) {
      return "Game Over: Player " + toMove + " is in checkmate!";
    }
    if (toMove.isInStaleMate()) {
      return "Game Over: Player " + toMove + " is in stalemate!";
    }
    if (this.board.isThreefoldRepetition()) {
      return "Game Over: Draw by threefold repetition.";
    }
    if (this.board.isFiftyMoveRule()) {
      return "Game Over: Draw by the fifty-move rule.";
    }
    if (this.board.isInsufficientMaterial()) {
      return "Game Over: Draw by insufficient material.";
    }
    return null;
  }

  /** Looks at the game again if the position changed while the search that just ended ran. */
  private void restartEngineIfRequested() {
    if (this.restartEngineAfterSearch) {
      this.restartEngineAfterSearch = false;
      afterPositionChange();
    }
  }

  /**
   * Shows the position on the board view, with the selected piece and the move that led to the
   * position marked, or the browsed position with the move that led to it marked.
   */
  private void redrawBoard() {
    final int shown = shownMoves();
    final Move lastMove = shown == 0 ? null : this.moveLog.getMove(shown - 1);
    if (this.browsedBoard != null) {
      this.boardView.drawBoard(this.browsedBoard, -1, lastMove);
    } else {
      this.boardView.drawBoard(this.board, this.selectedSquare, lastMove);
    }
  }

  /**
   * Enables or disables Move now, in the Options menu and on the engine panel together.
   *
   * @param enabled Whether Move now is enabled.
   */
  private void setMoveNowEnabled(final boolean enabled) {
    this.moveNowItem.setEnabled(enabled);
    this.enginePanel.setMoveNowEnabled(enabled);
  }

  /**
   * Returns the engine, creating it on first use.
   *
   * @return The engine that plays the computer's moves.
   */
  private AlphaBeta engine() {
    if (this.engine == null) {
      this.engine = new AlphaBeta();
    }
    return this.engine;
  }

  /**
   * Returns a line of moves in move list notation, each White move and a first Black move led by
   * its move number, as "23. Nf3 Nc6 24. Bb5" or "23... Nc6 24. Bb5". The line ends early at the
   * first move that is not a legal move of the position it is played from.
   *
   * @param position The position the line starts from, which is changed: the line's moves are
   *                 played on it.
   * @param variation The packed moves of the line.
   * @return The line, empty if its first move is not legal.
   */
  private static String lineText(final Board position, final int[] variation) {
    final StringBuilder text = new StringBuilder();
    for (final int code : variation) {
      final Alliance side = position.currentPlayer().getAlliance();
      final Move move = legalMove(position, code);
      if (move == null) {
        break;
      }
      final int moveNumber = position.getPlyCount() / 2 + 1;
      if (side.isWhite()) {
        text.append(moveNumber).append(". ");
      } else if (text.isEmpty()) {
        text.append(moveNumber).append("... ");
      }
      text.append(move.toNotation(position)).append(' ');
      position.makeMove(move);
    }
    return text.toString().trim();
  }

  /**
   * Returns the legal move of the side to move that a packed move describes on the given board.
   *
   * @param position The board, which is left as it is.
   * @param code The packed move.
   * @return The move, or {@code null} if the packed move is not a legal move of the side to move.
   */
  private static Move legalMove(final Board position, final int code) {
    final Move move = Move.find(position, MoveCode.origin(code), MoveCode.destination(code),
            MoveCode.promotionType(code));
    if (move == Move.nullMove() ||
            move.getMovedPiece().getPieceAllegiance() != position.currentPlayer().getAlliance() ||
            !position.isLegal(move)) {
      return null;
    }
    return move;
  }

  /**
   * Replaces the game with one starting from the given position, with no moves played, begun
   * today.
   *
   * @param position The position to start from.
   */
  private void startFrom(final Board position) {
    startFrom(position, List.of(), null);
  }

  /**
   * Replaces the game with one starting from the given position, plays the given moves and
   * records them, and starts new clocks at the position they reach.
   *
   * @param position The position to start from, which the moves are played on.
   * @param moves The moves, each a legal move of the position the moves before it reach.
   * @param tags The tags the game was loaded with, by name, or {@code null} for a game begun
   *             today.
   */
  private void startFrom(final Board position, final List<Move> moves,
          final SequencedMap<String, String> tags) {
    this.board = position;
    this.loadedTags = tags;
    this.gameDate = gameDate(tags == null ? null : tags.get("Date"));
    this.moveLog.restart(position);
    for (final Move move : moves) {
      makeAndRecord(move);
    }
    this.loadedMoves = this.moveLog.getNotations();
    newClock();
    positionReplaced();
  }

  /**
   * Stops the running search, whose move belongs to the position just left, clears the selection,
   * the engine panel and the evaluation bar, which belong to that position too, and moves the game
   * on.
   */
  private void positionReplaced() {
    stopSearch();
    this.selectedSquare = -1;
    this.enginePanel.clear();
    this.boardView.showEvaluation(0.5);
    afterPositionChange();
  }

  /**
   * Asks for a Forsyth-Edwards Notation string and starts a game from the position it describes.
   * A malformed string is reported and leaves the game as it was.
   */
  private void loadPosition() {
    final String fen = JOptionPane.showInputDialog(null, "Enter a FEN string:",
            "Load FEN", JOptionPane.PLAIN_MESSAGE);
    if (fen == null || fen.isBlank()) {
      return;
    }
    final Board loaded;
    try {
      loaded = FenParser.parse(fen);
    } catch (final IllegalArgumentException exception) {
      JOptionPane.showMessageDialog(null, exception.getMessage(), "Invalid FEN",
              JOptionPane.ERROR_MESSAGE);
      return;
    }
    startFrom(loaded);
  }

  /**
   * Copies the Forsyth-Edwards Notation string of the position on the board, the browsed position
   * if one is shown, to the system clipboard. A clipboard that cannot be reached is reported.
   */
  private void copyPosition() {
    final Board shown = this.browsedBoard == null ? this.board : this.browsedBoard;
    try {
      Toolkit.getDefaultToolkit().getSystemClipboard()
          .setContents(new StringSelection(FenWriter.write(shown)), null);
    } catch (final IllegalStateException exception) {
      JOptionPane.showMessageDialog(this.boardView, "The clipboard is not available.",
              "Copy FEN", JOptionPane.ERROR_MESSAGE);
    }
  }

  /**
   * Asks for a file and writes the game to it in Portable Game Notation, as {@link #gameText}
   * gives it. A name with no extension is given ".pgn", replacing a file that exists is confirmed
   * first, and a file that cannot be written is reported.
   */
  private void saveGame() {
    final JFileChooser chooser = pgnChooser();
    chooser.setSelectedFile(new File("game-" + this.gameDate + ".pgn"));
    if (chooser.showSaveDialog(this.boardView) != JFileChooser.APPROVE_OPTION) {
      return;
    }
    File file = chooser.getSelectedFile();
    if (!file.getName().contains(".")) {
      file = new File(file.getParentFile(), file.getName() + ".pgn");
    }
    if (file.exists() && JOptionPane.showConfirmDialog(this.boardView,
            file.getName() + " already exists. Replace it?", "Save PGN",
            JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
      return;
    }
    try {
      Files.writeString(file.toPath(), gameText(), StandardCharsets.UTF_8);
    } catch (final IOException exception) {
      JOptionPane.showMessageDialog(this.boardView,
              "Could not save " + file.getName() + ": " + exception.getMessage(), "Save PGN",
              JOptionPane.ERROR_MESSAGE);
    }
  }

  /**
   * Asks for a file and replaces the game with a game in it, as {@link #chooseGame} does. A file
   * that cannot be read is reported and leaves the game as it was.
   */
  private void loadGame() {
    final JFileChooser chooser = pgnChooser();
    chooser.setSelectedFile(null);
    if (chooser.showOpenDialog(this.boardView) != JFileChooser.APPROVE_OPTION) {
      return;
    }
    final File file = chooser.getSelectedFile();
    final PgnReader.Listing listing;
    try {
      listing = listGames(file.toPath());
    } catch (final IOException exception) {
      JOptionPane.showMessageDialog(this.boardView,
              "Could not read " + file.getName() + ": " + exception.getMessage(), "Load PGN",
              JOptionPane.ERROR_MESSAGE);
      return;
    }
    if (listing != null) {
      chooseGame(listing, "Load PGN: " + file.getName());
    }
  }

  /**
   * Replaces the game with a game in the text on the clipboard, as {@link #chooseGame} does. A
   * clipboard that cannot be read or holds no text is reported and leaves the game as it was.
   */
  private void pasteGame() {
    final PgnReader.Listing listing;
    try {
      final Object text = Toolkit.getDefaultToolkit().getSystemClipboard()
              .getData(DataFlavor.stringFlavor);
      listing = listGames(new StringReader((String) text));
    } catch (final IllegalStateException exception) {
      showPasteError("The clipboard is not available.");
      return;
    } catch (final UnsupportedFlavorException exception) {
      showPasteError("The clipboard holds no text.");
      return;
    } catch (final IOException exception) {
      showPasteError("Could not read the clipboard: " + exception.getMessage());
      return;
    }
    if (listing != null) {
      chooseGame(listing, "Paste PGN");
    }
  }

  /**
   * Reports a clipboard that Paste PGN cannot read.
   *
   * @param message What went wrong.
   */
  private void showPasteError(final String message) {
    JOptionPane.showMessageDialog(this.boardView, message, "Paste PGN", JOptionPane.ERROR_MESSAGE);
  }

  /**
   * Lists the games of a file, as {@link #listGames(Reader)} does, reading it as UTF-8, or as
   * Latin-1 if it is not valid UTF-8.
   *
   * @param file The file.
   * @return The games, or {@code null} if the file holds none.
   * @throws IOException If the file cannot be read.
   */
  private PgnReader.Listing listGames(final Path file) throws IOException {
    try (Reader reader = Files.newBufferedReader(file)) {
      return listGames(reader);
    } catch (final CharacterCodingException exception) {
      try (Reader reader = Files.newBufferedReader(file, StandardCharsets.ISO_8859_1)) {
        return listGames(reader);
      }
    }
  }

  /**
   * Lists the games of a text in Portable Game Notation, the first {@link #MOST_LISTED_GAMES} of
   * them, as {@link PgnReader} reads them, or reports that the text holds no game.
   *
   * @param text The text.
   * @return The games, or {@code null} if the text holds none.
   * @throws IOException If the text cannot be read.
   */
  private PgnReader.Listing listGames(final Reader text) throws IOException {
    try {
      return PgnReader.readAll(text, MOST_LISTED_GAMES);
    } catch (final IllegalArgumentException exception) {
      JOptionPane.showMessageDialog(this.boardView, exception.getMessage(), "Invalid PGN",
              JOptionPane.ERROR_MESSAGE);
      return null;
    }
  }

  /**
   * Replaces the game with one of the given games, with the board at the end of the game and new
   * clocks started there. The only game loads at once; of several, the one chosen in a
   * {@link GamePicker} loads. The game's tags are kept for Save PGN. A game that cannot be loaded
   * is reported, and it, or a picker closed with no game loaded, leaves the game as it was.
   *
   * @param listing The games.
   * @param source What the games were read from, which starts the picker's title.
   */
  private void chooseGame(final PgnReader.Listing listing, final String source) {
    final PgnReader.Game game;
    if (listing.games().size() == 1) {
      try {
        game = PgnReader.replay(listing.games().getFirst());
      } catch (final IllegalArgumentException exception) {
        JOptionPane.showMessageDialog(this.boardView, exception.getMessage(), "Invalid PGN",
                JOptionPane.ERROR_MESSAGE);
        return;
      }
    } else {
      game = new GamePicker(SwingUtilities.getWindowAncestor(this.boardView), source, listing)
              .choose();
      if (game == null) {
        return;
      }
    }
    startFrom(game.start(), game.moves(), game.tags());
  }

  /**
   * Returns the day a Date tag gives, or today if it gives no whole date.
   *
   * @param tag The tag's value, as "2026.12.20", or {@code null}.
   * @return The day.
   */
  private static LocalDate gameDate(final String tag) {
    if (tag == null) {
      return LocalDate.now();
    }
    try {
      return LocalDate.parse(tag, PGN_DATE);
    } catch (final DateTimeParseException exception) {
      return LocalDate.now();
    }
  }

  /**
   * Returns the file dialog of Save PGN and Load PGN, creating it on first use, showing PGN
   * files.
   *
   * @return The file dialog.
   */
  private JFileChooser pgnChooser() {
    if (this.pgnChooser == null) {
      this.pgnChooser = new JFileChooser();
      this.pgnChooser.setFileFilter(new FileNameExtensionFilter("PGN files (*.pgn)", "pgn"));
    }
    return this.pgnChooser;
  }

  /**
   * Returns the game in Portable Game Notation: every move of the line, counting moves stepped
   * back over in analysis mode, with the seven standard tags, SetUp and FEN tags when the game
   * did not start from the standard position, and a TimeControl tag under a game clock. White and
   * Black are named for who the Setup Game dialog says plays them, the date is the day the game
   * began, and the result is that of the position at the end of the line. A game that was loaded
   * has the tags {@link PgnWriter#loadedTags} gives instead, and while its moves are those loaded,
   * no TimeControl tag but its own.
   *
   * @return The game.
   */
  private String gameText() {
    final Board end = this.moveLog.positionAfter(this.moveLog.lineLength());
    final List<String> moves = this.moveLog.getNotations();
    final boolean asLoaded = this.loadedTags != null && moves.equals(this.loadedMoves);
    final SequencedMap<String, String> tags;
    if (this.loadedTags == null) {
      tags = new LinkedHashMap<>();
      tags.put("Event", "Casual game");
      tags.put("Site", "?");
      tags.put("Date", this.gameDate.format(PGN_DATE));
      tags.put("Round", "-");
      tags.put("White", this.setup.isAIPlayer(end.whitePlayer()) ? COMPUTER_NAME : HUMAN_NAME);
      tags.put("Black", this.setup.isAIPlayer(end.blackPlayer()) ? COMPUTER_NAME : HUMAN_NAME);
      tags.put("Result", result(end));
    } else {
      tags = PgnWriter.loadedTags(this.loadedTags, asLoaded, result(end));
    }
    final String startFen = FenWriter.write(this.moveLog.positionAfter(0));
    if (!startFen.equals(FenWriter.write(Board.createStandardBoard()))) {
      tags.put("SetUp", "1");
      tags.put("FEN", startFen);
    }
    if (this.clock != null && !asLoaded) {
      tags.put("TimeControl",
              PgnWriter.timeControl(this.clock.getStartMillis(), this.clock.getIncrementMillis()));
    }
    return PgnWriter.write(tags, this.moveLog.getStartPlyCount(), moves);
  }

  /**
   * Returns the result of the game in the given position: a win for the side not to move if the
   * side to move is mated or, outside analysis mode, has run out of time, a draw by stalemate,
   * threefold repetition, the fifty-move rule or insufficient material, and otherwise a game
   * still in progress.
   *
   * @param end The position at the end of the line.
   * @return "1-0", "0-1", "1/2-1/2" or "*".
   */
  private String result(final Board end) {
    final Player toMove = end.currentPlayer();
    if (toMove.isInCheckMate() || isOutOfTime()) {
      return toMove.getAlliance().isWhite() ? "0-1" : "1-0";
    }
    if (toMove.isInStaleMate() || end.isThreefoldRepetition() || end.isFiftyMoveRule() ||
            end.isInsufficientMaterial()) {
      return "1/2-1/2";
    }
    return "*";
  }

  /**
   * Takes back moves to the last position a human is to move from, or one move when the computer
   * plays both sides or in analysis mode, and puts the clocks back to the times they held at that
   * position.
   */
  private void undoLastMove() {
    if (this.moveLog.size() == 0) {
      return;
    }
    final boolean computerPlaysBoth = this.setup.isAIPlayer(this.board.whitePlayer()) &&
            this.setup.isAIPlayer(this.board.blackPlayer());
    takeBackOneMove();
    while (!computerPlaysBoth && this.moveLog.size() > 0 && isComputerToMove()) {
      takeBackOneMove();
    }
    if (this.clock != null) {
      this.clock.restoreTimesAt(this.moveLog.size());
    }
    positionReplaced();
  }

  /**
   * Takes the last move off the board and the move log together, dropping any moves stepped back
   * over.
   */
  private void takeBackOneMove() {
    this.moveLog.removeLast();
    this.board.unmakeMove();
  }

  /**
   * Returns whether a human is to move in a game that has not ended, with the position being
   * played on the board.
   *
   * @return {@code true} if the human to move may play a move now.
   */
  private boolean isHumanTurn() {
    return this.browsedBoard == null && !isComputerToMove() && !isOutOfTime() &&
            !BoardUtils.isEndOfGame(this.board) && !BoardUtils.isDrawnPosition(this.board);
  }

  /**
   * Returns whether it is a human's turn and the given square holds a piece of the side to move.
   *
   * @param square The square.
   * @return {@code true} if the piece on the square may be moved now.
   */
  private boolean isOwnPieceOnHumanTurn(final int square) {
    if (!isHumanTurn()) {
      return false;
    }
    final Piece piece = this.board.getPiece(square);
    return piece != null && piece.getPieceAllegiance() == this.board.currentPlayer().getAlliance();
  }

  /**
   * Handles a click on a square of the board. A left click on a piece of the side to move selects
   * it, or clears the selection if that piece is already selected; with a piece selected, a left
   * click on any other square tries the move from the selected square to it and clears the
   * selection. A right click clears the selection. Clicks are ignored while the computer is to
   * move or the game is over.
   *
   * @param square The square clicked.
   * @param event The click.
   */
  private void squareClicked(final int square, final MouseEvent event) {
    if (!isHumanTurn()) {
      return;
    }
    if (SwingUtilities.isRightMouseButton(event)) {
      this.selectedSquare = -1;
      redrawBoard();
      return;
    }
    if (!SwingUtilities.isLeftMouseButton(event)) {
      return;
    }
    if (square == this.selectedSquare) {
      this.selectedSquare = -1;
      redrawBoard();
      return;
    }
    if (isOwnPieceOnHumanTurn(square)) {
      this.selectedSquare = square;
      redrawBoard();
      return;
    }
    if (this.selectedSquare < 0) {
      return;
    }
    final int origin = this.selectedSquare;
    this.selectedSquare = -1;
    tryMove(origin, square);
  }

  /**
   * Handles a piece dragged from one square and dropped on another: clears the selection and
   * tries the move between them. Ignored unless a human is to move.
   *
   * @param origin The square the piece was picked up from.
   * @param destination The square it was dropped on.
   */
  private void pieceDropped(final int origin, final int destination) {
    if (!isHumanTurn()) {
      return;
    }
    this.selectedSquare = -1;
    tryMove(origin, destination);
  }

  /**
   * Plays the legal move of the side to move between the given squares, if there is one. For a
   * promotion it first shows the promotion choice on the board, and plays the move with the
   * chosen piece once the player chooses, unless the choice is dismissed or the position has
   * changed by then. Without such a move the board is redrawn and nothing else happens.
   *
   * @param origin The square the move leaves.
   * @param destination The square it arrives on.
   */
  private void tryMove(final int origin, final int destination) {
    final Move move = Move.find(this.board, origin, destination);
    if (move == Move.nullMove() ||
            move.getMovedPiece().getPieceAllegiance() != this.board.currentPlayer().getAlliance() ||
            !this.board.isLegal(move)) {
      redrawBoard();
      return;
    }
    if (move.getPromotionPiece() == null) {
      play(move);
      return;
    }
    redrawBoard();
    final Board position = this.board;
    final int plyCount = position.getPlyCount();
    final long zobristHash = position.getZobristHash();
    this.boardView.choosePromotion(destination, position.currentPlayer().getAlliance(),
            promotion -> {
              if (promotion == null || this.board != position ||
                      position.getPlyCount() != plyCount ||
                      position.getZobristHash() != zobristHash) {
                redrawBoard();
                return;
              }
              play(Move.find(position, origin, destination, promotion));
            });
  }

  /**
   * Plays a legal move of the side to move, records it with its check or mate sign and moves the
   * game on. Under a game clock, outside analysis mode, the move is first recorded on the clock;
   * if the side to move has run out of time the move is not played, and moving the game on
   * reports the loss on time.
   *
   * @param move The move.
   */
  private void play(final Move move) {
    if (this.clock != null && !this.analysing &&
            !this.clock.moveMade(this.board.currentPlayer().getAlliance())) {
      afterPositionChange();
      return;
    }
    makeAndRecord(move);
    afterPositionChange();
  }

  /**
   * Makes a legal move of the side to move on the board and records it in the move log with its
   * notation and check or mate sign.
   *
   * @param move The move.
   */
  private void makeAndRecord(final Move move) {
    final String notation = move.toNotation(this.board);
    this.board.makeMove(move);
    this.moveLog.add(move, notation + checkSign(this.board.currentPlayer()));
  }

  /**
   * Returns the sign that marks a move after which the given player is mated or in check.
   *
   * @param toMove The player to move after the move.
   * @return "#" for mate, "+" for check, or an empty string.
   */
  private static String checkSign(final Player toMove) {
    if (toMove.isInCheckMate()) {
      return "#";
    }
    return toMove.isInCheck() ? "+" : "";
  }

  /**
   * A search run on a background thread against a private copy of the position: either a search
   * for the computer's move, finding one line, or an analysis search, which finds the number of
   * lines analysis shows and runs until it is stopped. Each finished iteration is shown on the
   * engine panel, its first line on the evaluation bar and, for an analysis search, the first
   * line's first move as the best move arrow. The move a search for the computer's move finds is
   * played when it finishes, unless the game has moved on in the meantime or the computer no
   * longer plays the side to move; an analysis search's move is never played.
   */
  private final class EngineSearch extends SwingWorker<Move, AlphaBeta.Iteration> {

    /** Whether this is an analysis search. */
    private final boolean analysis;

    /**
     * The latest record passed for each line, by line number less one, or {@code null} for a line
     * not yet passed.
     */
    private final AlphaBeta.Iteration[] latestLines;

    /** The node count of the latest record passed. */
    private long latestNodes;

    /** The milliseconds of the latest record passed. */
    private long latestMillis;

    /**
     * The position the search runs against, copied from the game board when this search is
     * created, so that the background thread never touches the game board.
     */
    private final Board searchBoard;

    /** The search depth, read from the Setup Game dialog when this search is created. */
    private final int searchDepth;

    /**
     * The milliseconds after which no further iteration is started, or
     * {@link AlphaBeta#UNLIMITED_TIME}, worked out when this search is created.
     */
    private final long softTimeLimitMillis;

    /**
     * The milliseconds to search for, or {@link AlphaBeta#UNLIMITED_TIME} for a search to a fixed
     * depth, worked out when this search is created.
     */
    private final long timeLimitMillis;

    /** The engine this search runs on. */
    private final AlphaBeta searchEngine;

    /**
     * The game board this search was started against, held for identity comparison and never read
     * from the background thread.
     */
    private final Board gameBoard;

    /** The game board's ply count when this search started. */
    private final int plyCountAtStart;

    /** The game board's Zobrist hash when this search started. */
    private final long zobristHashAtStart;

    /**
     * Creates the search on the event dispatch thread, reading there everything the search needs
     * from the game and the Setup Game dialog, withdraws any stop requested of the engine before,
     * sets the number of lines the engine finds, and makes this search the receiver of the
     * engine's iterations. An analysis search has no node or time limit. Otherwise, under a game
     * clock the search's two time limits are those {@link TimeAllocation} gives for the time left
     * on the computer's clock now, holding back {@link #MOVE_OVERHEAD_MILLIS}.
     *
     * @param analysis Whether this is an analysis search.
     */
    private EngineSearch(final boolean analysis) {
      this.analysis = analysis;
      this.latestLines = new AlphaBeta.Iteration[analysis ? Table.this.analysisLines : 1];
      this.gameBoard = Table.this.board;
      this.plyCountAtStart = this.gameBoard.getPlyCount();
      this.zobristHashAtStart = this.gameBoard.getZobristHash();
      this.searchBoard = this.gameBoard.copy();
      final GameClock gameClock = Table.this.clock;
      final GameSetup choices = Table.this.setup;
      if (analysis) {
        this.searchDepth = TIME_LIMITED_DEPTH;
        this.softTimeLimitMillis = AlphaBeta.UNLIMITED_TIME;
        this.timeLimitMillis = AlphaBeta.UNLIMITED_TIME;
      } else if (gameClock != null) {
        final long remainingMillis =
                gameClock.remainingMillis(this.gameBoard.currentPlayer().getAlliance());
        this.searchDepth = TIME_LIMITED_DEPTH;
        this.softTimeLimitMillis = TimeAllocation.clockAllocation(remainingMillis,
                gameClock.getIncrementMillis(), TimeAllocation.DEFAULT_MOVES_TO_GO,
                MOVE_OVERHEAD_MILLIS);
        this.timeLimitMillis = TimeAllocation.clockMaximum(remainingMillis,
                this.softTimeLimitMillis, MOVE_OVERHEAD_MILLIS);
      } else if (choices.getTimeControl() == GameSetup.TimeControl.DEPTH) {
        this.searchDepth = choices.getSearchDepth();
        this.softTimeLimitMillis = AlphaBeta.UNLIMITED_TIME;
        this.timeLimitMillis = AlphaBeta.UNLIMITED_TIME;
      } else {
        this.searchDepth = TIME_LIMITED_DEPTH;
        this.softTimeLimitMillis = choices.getMoveTimeMillis();
        this.timeLimitMillis = choices.getMoveTimeMillis();
      }
      this.searchEngine = engine();
      this.searchEngine.clearStopRequest();
      this.searchEngine.setMultiPv(this.latestLines.length);
      this.searchEngine.setIterationListener(iteration -> publish(iteration));
    }

    /**
     * Searches this search's copy of the position, on a background thread.
     *
     * @return The move found, or the null move if the side to move has no legal move.
     */
    @Override
    protected Move doInBackground() {
      return this.searchEngine.execute(this.searchBoard, this.searchDepth,
              AlphaBeta.UNLIMITED_NODES, this.softTimeLimitMillis, this.timeLimitMillis);
    }

    /**
     * Records the given iterations as the latest of their lines and shows the latest of every
     * line on the engine panel, each score turned to White's point of view, with the depth of the
     * first line and the node count and time of the latest record. The first line's score is
     * shown on the evaluation bar and, for an analysis search, its first move as the best move
     * arrow. Nothing is shown before the first line has been passed, or once the game has moved
     * on from the position this search was run against. Runs on the event dispatch thread.
     *
     * @param iterations The iterations passed since this was last called, oldest first.
     */
    @Override
    protected void process(final List<AlphaBeta.Iteration> iterations) {
      if (positionHasMovedOn(Table.this.board)) {
        return;
      }
      for (final AlphaBeta.Iteration iteration : iterations) {
        if (iteration.line() >= 1 && iteration.line() <= this.latestLines.length) {
          this.latestLines[iteration.line() - 1] = iteration;
        }
        this.latestNodes = iteration.nodes();
        this.latestMillis = iteration.millis();
      }
      final AlphaBeta.Iteration best = this.latestLines[0];
      if (best == null) {
        return;
      }
      final boolean whiteToMove = Table.this.board.currentPlayer().getAlliance().isWhite();
      final List<EnginePanel.Line> lines = new ArrayList<>();
      for (final AlphaBeta.Iteration line : this.latestLines) {
        if (line != null) {
          lines.add(new EnginePanel.Line(whiteToMove ? line.score() : -line.score(),
                  lineText(Table.this.board.copy(), line.principalVariation())));
        }
      }
      Table.this.enginePanel.showIteration(best.depth(), this.latestNodes, this.latestMillis,
              lines);
      Table.this.boardView.showEvaluation(EnginePanel.whiteShare(lines.getFirst().whiteScore()));
      if (this.analysis) {
        final int[] variation = best.principalVariation();
        final Move first = variation.length == 0 ? null :
                legalMove(Table.this.board, variation[0]);
        Table.this.boardView.showBestMove(first == null ? -1 : first.getCurrentCoordinate(),
                first == null ? -1 : first.getDestinationCoordinate());
      }
    }

    /**
     * Returns whether the game has moved on from the position this search was run against, in
     * which case the move it found belongs to a position that no longer exists and must not be
     * played.
     *
     * @param current The game board as it stands now.
     * @return {@code true} if the position changed and the search result must be discarded.
     */
    private boolean positionHasMovedOn(final Board current) {
      return current != this.gameBoard
          || current.getPlyCount() != this.plyCountAtStart
          || current.getZobristHash() != this.zobristHashAtStart;
    }

    /**
     * Plays the move a search for the computer's move found, as {@link #play} does, unless the
     * position the search was run against has since changed, the computer no longer plays the
     * side to move or the search found no move, any of which it reports on {@link System#out}. An
     * analysis search's move is not played. Runs on the event dispatch thread.
     */
    @Override
    protected void done() {
      Table.this.activeSearch = null;
      setMoveNowEnabled(false);
      try {
        final Move bestMove = get();
        assert this.searchBoard.getZobristHash() == this.zobristHashAtStart :
            "The search left its own board somewhere other than the position it was handed.";
        if (this.analysis) {
          return;
        }
        if (positionHasMovedOn(Table.this.board)) {
          System.out.println("Discarding the computer's move: the position changed while it " +
                  "was thinking.");
          return;
        }
        if (!isComputerToMove()) {
          System.out.println("Discarding the computer's move: the computer no longer plays " +
                  "that side.");
          return;
        }
        if (bestMove == Move.nullMove()) {
          System.out.println("The search returned no move, so there is nothing to play.");
          return;
        }
        play(bestMove);
      } catch (final Exception failure) {
        System.out.println("Exception in AI move handling!");
        failure.printStackTrace();
      } finally {
        restartEngineIfRequested();
      }
    }
  }

  /**
   * The moves of a line, in order, each with its standard algebraic notation and check or mate
   * sign, and the position the line starts from. The first {@link #size()} moves are on the board;
   * the moves after them, only ever present in analysis mode, are moves stepped back over, kept so
   * that they can be played again.
   */
  public static final class MoveLog {

    /** The moves. */
    private final List<Move> moves = new ArrayList<>();

    /**
     * The notation of each move, rendered against the position it was played from and followed
     * by its check or mate sign, at the same index as the move.
     */
    private final List<String> notations = new ArrayList<>();

    /** A copy of the position the line starts from, never changed. */
    private Board start;

    /** The number of moves on the board. */
    private int played;

    /**
     * Creates an empty log of a line starting from the given position.
     *
     * @param start The position, which is copied.
     */
    MoveLog(final Board start) {
      restart(start);
    }

    /**
     * Returns the move at the given index of the line.
     *
     * @param index The index of the move.
     * @return The move.
     */
    public Move getMove(final int index) {
      return this.moves.get(index);
    }

    /**
     * Returns the notation of the move at the given index of the line.
     *
     * @param index The index of the move.
     * @return The move's notation.
     */
    public String getNotation(final int index) {
      return this.notations.get(index);
    }

    /**
     * Returns the notations of the moves in the line, counting moves stepped back over.
     *
     * @return The notations, in the order of the moves, not changed as the line changes.
     */
    List<String> getNotations() {
      return List.copyOf(this.notations);
    }

    /**
     * Returns the number of moves on the board, not counting moves stepped back over.
     *
     * @return The number of moves on the board.
     */
    public int size() {
      return this.played;
    }

    /**
     * Returns the number of moves in the line, counting moves stepped back over.
     *
     * @return The number of moves in the line.
     */
    public int lineLength() {
      return this.moves.size();
    }

    /**
     * Returns the ply count of the position the line starts from.
     *
     * @return The ply count.
     */
    public int getStartPlyCount() {
      return this.start.getPlyCount();
    }

    /**
     * Returns a new board in the position after the given number of moves of the line.
     *
     * @param count The number of moves, between none and the length of the line.
     * @return The board.
     */
    public Board positionAfter(final int count) {
      final Board position = this.start.copy();
      for (int index = 0; index < count; index++) {
        position.makeMove(this.moves.get(index));
      }
      return position;
    }

    /**
     * Records a move played on the board. If it is the next move stepped back over, that move is
     * on the board again; otherwise every move stepped back over is dropped and the move is
     * appended.
     *
     * @param move The move.
     * @param notation Its notation, rendered against the position it was played from and
     *                 followed by its check or mate sign.
     */
    void add(final Move move, final String notation) {
      if (this.played < this.moves.size() &&
              MoveCode.of(this.moves.get(this.played)) == MoveCode.of(move)) {
        this.played++;
        return;
      }
      dropKeptMoves();
      this.moves.add(move);
      this.notations.add(notation);
      this.played++;
    }

    /** Counts the last move on the board as stepped back over. The caller unmakes it. */
    void stepBack() {
      this.played--;
    }

    /**
     * Returns the next move stepped back over and counts it as on the board. The caller makes it.
     *
     * @return The move.
     */
    Move stepForward() {
      return this.moves.get(this.played++);
    }

    /** Removes the last move on the board and every move stepped back over. */
    void removeLast() {
      dropKeptMoves();
      this.moves.removeLast();
      this.notations.removeLast();
      this.played--;
    }

    /** Removes every move stepped back over. */
    void dropKeptMoves() {
      this.moves.subList(this.played, this.moves.size()).clear();
      this.notations.subList(this.played, this.notations.size()).clear();
    }

    /**
     * Removes every move and makes the given position the start of the line.
     *
     * @param position The position, which is copied.
     */
    void restart(final Board position) {
      this.start = position.copy();
      this.moves.clear();
      this.notations.clear();
      this.played = 0;
    }
  }
}