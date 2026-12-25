package engine.gui;

import engine.Alliance;
import engine.board.Board;
import engine.board.BoardUtils;
import engine.board.FenParser;
import engine.board.FenWriter;
import engine.board.Move;
import engine.board.MoveCode;
import engine.board.MoveGenerator;
import engine.piece.Piece;
import engine.player.Player;
import engine.search.AlphaBeta;
import engine.search.SkillLevel;
import engine.search.TimeAllocation;

import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JProgressBar;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.KeyStroke;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;
import javax.swing.WindowConstants;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.plaf.FontUIResource;
import javax.swing.plaf.basic.BasicFileChooserUI;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

/**
 * The game window: the board with its evaluation bar, the move list, the graph of the game's scores
 * while it has any, the engine panel, and the Options, View and Help menus. A human plays a side by
 * clicking squares, and the computer plays the sides the dialog of New Game and Setup Game gives
 * it, from the opening book while the position is in it and otherwise searching on a background
 * thread at the strength and under the time control that dialog sets.
 * The window opens on a new game with the choices last made in that dialog, or at first with a
 * human as White and the computer as Black, and with the View menu as it was left. Under a game
 * clock both sides' clocks are shown above the move list, and a side whose clock runs out loses; in
 * the game the window opens on, the human's clock first runs once the human has played a move.
 * Options, Move now, or the space bar while the computer is searching, makes it play from what it
 * has found so far, and Options, Resign ends the game as lost for the human. In analysis mode the
 * human moves for both sides, the clocks stop, and the engine searches the position without limit,
 * showing the lines the View menu asks for and an arrow for the best move.
 * The left and right arrow keys, Home and End, or a click on a move in the move list or on the
 * graph, go to an earlier or later position of the game. During a game that only changes the
 * position shown, while the game goes on; in analysis mode it changes the position analysed, and
 * playing a different move there begins a side line. Right clicking a move in the move list in
 * analysis mode offers to make its line the main line or to delete it. Options, Review game marks
 * the brilliant, great and weak moves of the game and adds better ones for the weak ones as side
 * lines. Options, Copy FEN copies the position on the board, Save PGN writes the game and its side
 * lines to a file, and Load PGN and Paste PGN or FEN, or Ctrl+V, replace the game with a game from
 * a file or the clipboard, or with a new one from a position on the clipboard. Everything else runs
 * on the event dispatch thread.
 *
 * @author Aaron Ho
 * @author dareTo81
 */
public final class Table {

  /**
   * The depth a search limited by time, or not limited, is held to, as UCI holds such searches.
   */
  static final int TIME_LIMITED_DEPTH = 64;

  /** The numbers of lines the View menu offers for analysis. */
  private static final int[] ANALYSIS_LINE_CHOICES = { 1, 2, 3, 5 };

  /** The number of lines analysis shows until another is chosen. */
  private static final int DEFAULT_ANALYSIS_LINES = 3;

  /** The width of each side's column in the counts of a review, in pixels. */
  private static final int SUMMARY_COLUMN_WIDTH = 96;

  /** The modifiers of a key event that are keys, rather than mouse buttons held down. */
  private static final int MODIFIER_KEYS = InputEvent.SHIFT_DOWN_MASK |
          InputEvent.CTRL_DOWN_MASK | InputEvent.META_DOWN_MASK | InputEvent.ALT_DOWN_MASK |
          InputEvent.ALT_GRAPH_DOWN_MASK;

  /** The settings key of whether the evaluation is shown. */
  private static final String EVALUATION_KEY = "show-evaluation";

  /** The settings key of whether the best move arrow is shown. */
  private static final String BEST_MOVE_KEY = "show-best-move";

  /** The settings key of the number of lines analysis shows. */
  private static final String ANALYSIS_LINES_KEY = "analysis-lines";

  /** The settings key of the folder a game was last saved to or loaded from. */
  private static final String PGN_FOLDER_KEY = "pgn-folder";

  /** The milliseconds of its remaining clock the computer never plans to spend on a move. */
  private static final long MOVE_OVERHEAD_MILLIS = 50;

  /** The transposition table size of the engine that plays below full strength, in megabytes. */
  private static final int LIMITED_TABLE_SIZE_MB = 16;

  /**
   * The fewest milliseconds the computer takes over a move from the opening book or below full
   * strength, unless the time control gives the move less.
   */
  private static final long SHORTEST_REPLY_MILLIS = 500;

  /** The milliseconds between updates of the clocks shown while a clock runs. */
  private static final int CLOCK_TICK_MILLIS = 100;

  /** The form of the Date tag of a saved game. */
  private static final DateTimeFormatter PGN_DATE = DateTimeFormatter.ofPattern("yyyy.MM.dd");

  /** The name a saved game gives a side the computer plays. */
  private static final String COMPUTER_NAME = "Capstone Chess";

  /** The name a saved game gives a side a human plays. */
  private static final String HUMAN_NAME = "Human";

  /** The values of a Result tag that give a game that has ended. */
  private static final Set<String> DECIDED_RESULTS = Set.of("1-0", "0-1", "1/2-1/2");

  /**
   * What a text that starts with the piece placement of a Forsyth-Edwards Notation string matches,
   * including a placement with one or two ranks too few or with ranks too many.
   */
  private static final Pattern FEN_START =
          Pattern.compile("[1-8BKNPQRbknpqr]+(/[1-8BKNPQRbknpqr]+){5,}(\\s|$)");

  /** The most games of one file or clipboard text that are listed. */
  private static final int MOST_LISTED_GAMES = 10_000;

  /** The most milliseconds a game review first searches each position for. */
  private static final long REVIEW_MILLIS = 3000;

  /** The choices kept from one run to the next. */
  private final Settings settings = new Settings();

  /** The opening book the computer plays from, read on a background thread. */
  private final CompletableFuture<OpeningMoves> openingMoves =
          CompletableFuture.supplyAsync(OpeningMoves::read);

  /** The view of the board. */
  private final BoardView boardView;

  /** The move list beside the board. */
  private final GameHistoryPanel historyPanel;

  /** The graph of the game's scores, under the move list while the game has any. */
  private final EvaluationGraph evaluationGraph = new EvaluationGraph(this::goToClickedMove);

  /** The engine panel below the board, showing the computer's latest finished iteration. */
  private final EnginePanel enginePanel = new EnginePanel(this::moveNow);

  /** The clocks above the move list, shown only under a game clock. */
  private final ClockPanel clockPanel = new ClockPanel();

  /** The timer that updates the clocks shown and ends the game when a clock runs out. */
  private final Timer clockTimer = new Timer(CLOCK_TICK_MILLIS, event -> clockTicked());

  /**
   * The dialog of New Game and Setup Game, which says who plays each side and how long the computer
   * searches.
   */
  private final GameSetup setup;

  /** The Move now menu item, enabled only while a search is running. */
  private final JMenuItem moveNowItem = menuItem("Move now", KeyEvent.VK_N, this::moveNow);

  /** The Resign menu item, enabled only while a human can resign. */
  private final JMenuItem resignItem = menuItem("Resign...", KeyEvent.VK_G, this::resign);

  /** The Analysis mode menu item, checked while the window is in analysis mode. */
  private final JCheckBoxMenuItem analysisModeItem = new JCheckBoxMenuItem("Analysis mode", false);

  /** The moves of the game and its side lines, from the position the game began from. */
  private MoveTree moveTree = new MoveTree(Board.createStandardBoard());

  /** The position being played. */
  private Board board = Board.createStandardBoard();

  /** The day the game began, or today for a loaded game that does not give a whole date. */
  private LocalDate gameDate = LocalDate.now();

  /** The tags the game was loaded with, by name, or {@code null} if it was not loaded. */
  private SequencedMap<String, String> loadedTags;

  /** The notations of the moves the game was loaded with, empty if it was not loaded. */
  private List<String> loadedMoves = List.of();

  /**
   * Whether the game was loaded with its result decided and neither a move has been played outside
   * analysis mode nor the Setup Game dialog confirmed since. Meanwhile the computer does not move
   * and the clocks do not run.
   */
  private boolean loadedGameOver;

  /**
   * The latest resignation or loss on time of the game, or {@code null} if there is none. It ends
   * the game only as {@link #isLost} describes.
   */
  private Loss loss;

  /**
   * The file dialog of Save PGN and Load PGN, created on first use and reused so it keeps its
   * folder.
   */
  private JFileChooser pgnChooser;

  /** The clocks of the game under a game clock, or {@code null} under any other time control. */
  private GameClock clock;

  /**
   * Whether the clock of a human to move does not run, which holds in the game the window opens on
   * until a human plays a move.
   */
  private boolean clockAwaitsHuman = true;

  /** The square of the piece the human has selected, or -1. */
  private int selectedSquare = -1;

  /**
   * The other position shown on the board while the game's moves are browsed, or {@code null}
   * while the board shows the position being played.
   */
  private Board browsedBoard;

  /** The move that led to the browsed position, while one is shown. */
  private MoveTree.Node browsedMove;

  /** Whether the window is in analysis mode. */
  private boolean analysing;

  /** Whether the dialog of New Game and Setup Game is open, during which the clocks do not run. */
  private boolean setupOpen;

  /** Whether a game review is running, during which no other search is started. */
  private boolean reviewing;

  /** The number of lines analysis shows. */
  private int analysisLines = keptAnalysisLines();

  /** The search running now, or {@code null}. */
  private EngineSearch activeSearch;

  /**
   * Whether the position changed while a search was running, so the game must be looked at again
   * once that search finishes, unless it has been since.
   */
  private boolean restartEngineAfterSearch;

  /**
   * The engine that analyses and plays the computer's moves at full strength, created on the first
   * search, with the default transposition table size and one search thread per available
   * processor, and reused until a search fails.
   */
  private AlphaBeta engine;

  /**
   * The engine that plays the computer's moves below full strength, created on the first search
   * for one and reused until a search fails.
   */
  private AlphaBeta limitedEngine;

  /**
   * Builds and shows the window, placed as {@link WindowPlacement} describes, starting from the
   * standard position with the choices the settings hold.
   */
  private Table() {
    final JFrame frame = new GameWindow("Capstone Chess");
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
    this.historyPanel = new GameHistoryPanel(new GameHistoryPanel.MoveListener() {
      @Override
      public void moveClicked(final MoveTree.Node move) {
        goToClickedMove(move);
      }

      @Override
      public void menuRequested(final MoveTree.Node move, final MouseEvent event) {
        if (Table.this.analysing) {
          moveMenu(move).show(event.getComponent(), event.getX(), event.getY());
        }
      }
    });
    this.setup = new GameSetup(frame, true, this.settings);
    newClock();
    turnBoardToHuman();
    showEvaluation(this.settings.getBoolean(EVALUATION_KEY, true));
    this.boardView.setBestMoveShown(this.settings.getBoolean(BEST_MOVE_KEY, true));
    final JPanel game = new JPanel(new GameLayout(this.boardView, this.clockPanel,
            this.historyPanel, this.evaluationGraph, this.enginePanel));
    game.setBackground(Card.BACKGROUND);
    game.add(this.boardView);
    game.add(this.clockPanel);
    game.add(this.historyPanel);
    game.add(this.evaluationGraph);
    game.add(this.enginePanel);
    frame.setContentPane(game);
    frame.setIconImages(BoardView.icon());
    frame.setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
    new WindowPlacement(frame, this.settings);
    KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(
            event -> isMoveNowKey(event, frame) || isNavigationKey(event, frame) ||
                    isPasteKey(event, frame));
    frame.setVisible(true);
  }

  /**
   * Opens the game window, on the event dispatch thread, with the look of Windows if it runs there,
   * and shows a message for every error from now on that nothing handles. If the window cannot be
   * opened, that is reported and the program ends with status 1. May be called from any thread.
   */
  public static void open() {
    ErrorMessage.showUnhandledErrors();
    SwingUtilities.invokeLater(() -> {
      final Table table;
      try {
        useWindowsLook();
        table = new Table();
      } catch (final RuntimeException | Error failure) {
        ErrorMessage.show(null, "Capstone Chess could not start.", failure);
        System.exit(1);
        return;
      }
      table.afterPositionChange();
    });
  }

  /**
   * Gives the windows created from now on the look of Windows, with the menus {@link MenuLook}
   * describes and the font Windows shows its messages in. On another system, or if that look cannot
   * be used, which is reported on {@link System#out}, they keep Java's own look.
   */
  private static void useWindowsLook() {
    if (!System.getProperty("os.name").startsWith("Windows")) {
      return;
    }
    try {
      UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
    } catch (final ReflectiveOperationException | UnsupportedLookAndFeelException exception) {
      System.out.println("Could not use the look of Windows: " + exception.getMessage());
      return;
    }
    MenuLook.closeUp();
    if (Toolkit.getDefaultToolkit().getDesktopProperty("win.messagebox.font")
            instanceof final Font font) {
      final FontUIResource messageFont = new FontUIResource(font);
      for (final Object key : List.copyOf(UIManager.getLookAndFeelDefaults().keySet())) {
        if (key.toString().endsWith(".font")) {
          UIManager.put(key, messageFont);
        }
      }
    }
  }

  /**
   * Creates the menu bar and its Options, View and Help menus.
   *
   * @return The menu bar.
   */
  private JMenuBar createMenuBar() {
    final JMenu options = new JMenu("Options");
    options.setMnemonic(KeyEvent.VK_O);
    options.add(menuItem("New Game...", KeyEvent.VK_P, this::newGame));
    options.add(menuItem("Undo last move", KeyEvent.VK_M, this::undoLastMove));
    this.moveNowItem.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0));
    this.moveNowItem.setEnabled(false);
    options.add(this.moveNowItem);
    this.resignItem.setEnabled(false);
    options.add(this.resignItem);
    options.add(MenuLook.divider());
    options.add(menuItem("Load FEN", KeyEvent.VK_F, this::loadPosition));
    options.add(menuItem("Copy FEN", KeyEvent.VK_C, this::copyPosition));
    options.add(MenuLook.divider());
    options.add(menuItem("Save PGN...", KeyEvent.VK_V, this::saveGame));
    options.add(menuItem("Load PGN...", KeyEvent.VK_L, this::loadGame));
    final JMenuItem pasteItem = menuItem("Paste PGN or FEN", KeyEvent.VK_T, this::pasteGame);
    pasteItem.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_V,
            Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()));
    options.add(pasteItem);
    options.add(MenuLook.divider());
    options.add(menuItem("Setup Game", KeyEvent.VK_S, this::changeSetup));
    options.add(menuItem("Review game...", KeyEvent.VK_R, this::reviewGame));
    options.add(menuItem("Flip board", KeyEvent.VK_UNDEFINED, () -> {
      this.boardView.flip();
      redrawBoard();
      showClocks();
    }));
    final JMenu view = new JMenu("View");
    view.setMnemonic(KeyEvent.VK_V);
    this.analysisModeItem.setMnemonic(KeyEvent.VK_A);
    this.analysisModeItem.addActionListener(
            event -> setAnalysing(this.analysisModeItem.isSelected()));
    view.add(this.analysisModeItem);
    final JMenu lines = new JMenu("Analysis lines");
    lines.setMnemonic(KeyEvent.VK_L);
    final ButtonGroup lineChoices = new ButtonGroup();
    for (final int count : ANALYSIS_LINE_CHOICES) {
      final JRadioButtonMenuItem choice = new JRadioButtonMenuItem(Integer.toString(count),
              count == this.analysisLines);
      choice.addActionListener(event -> {
        setAnalysisLines(count);
        this.settings.put(ANALYSIS_LINES_KEY, count);
      });
      lineChoices.add(choice);
      lines.add(choice);
    }
    view.add(lines);
    view.add(MenuLook.divider());
    final JCheckBoxMenuItem showEvaluation = new JCheckBoxMenuItem("Show evaluation",
            this.settings.getBoolean(EVALUATION_KEY, true));
    showEvaluation.setMnemonic(KeyEvent.VK_E);
    showEvaluation.addActionListener(event -> {
      showEvaluation(showEvaluation.isSelected());
      this.settings.put(EVALUATION_KEY, showEvaluation.isSelected());
    });
    view.add(showEvaluation);
    final JCheckBoxMenuItem showBestMove = new JCheckBoxMenuItem("Show best move arrow",
            this.settings.getBoolean(BEST_MOVE_KEY, true));
    showBestMove.setMnemonic(KeyEvent.VK_B);
    showBestMove.addActionListener(event -> {
      this.boardView.setBestMoveShown(showBestMove.isSelected());
      this.settings.put(BEST_MOVE_KEY, showBestMove.isSelected());
    });
    view.add(showBestMove);
    final JMenu help = new JMenu("Help");
    help.setMnemonic(KeyEvent.VK_H);
    help.add(menuItem("About Capstone Chess...", KeyEvent.VK_A,
            () -> AboutMessage.show(this.boardView)));
    final JMenuBar menuBar = new JMenuBar();
    menuBar.add(options);
    menuBar.add(view);
    menuBar.add(help);
    return menuBar;
  }

  /**
   * Shows or hides the evaluation bar, the scores on the engine panel and the graph of the game's
   * scores.
   *
   * @param shown Whether they are shown.
   */
  private void showEvaluation(final boolean shown) {
    this.boardView.setEvaluationShown(shown);
    this.enginePanel.setEvaluationShown(shown);
    this.evaluationGraph.setEvaluationShown(shown);
  }

  /**
   * Returns the number of analysis lines the settings hold, or {@link #DEFAULT_ANALYSIS_LINES} if
   * they hold none the View menu offers.
   *
   * @return The number of lines.
   */
  private int keptAnalysisLines() {
    final int kept = this.settings.getInt(ANALYSIS_LINES_KEY, DEFAULT_ANALYSIS_LINES, 1,
            Integer.MAX_VALUE);
    return Arrays.stream(ANALYSIS_LINE_CHOICES).anyMatch(count -> count == kept) ? kept :
            DEFAULT_ANALYSIS_LINES;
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
   * Shows the setup dialog, with the clocks stopped while it is open, and once it is confirmed
   * leaves analysis mode and starts a game from the standard position with its choices, the board
   * turned as {@link #turnBoardToHuman} describes. Cancelling it lets the game go on.
   */
  private void newGame() {
    if (!promptSetup("New Game")) {
      runClock(endOfGameMessage(this.board.currentPlayer()) == null);
      return;
    }
    if (this.analysing) {
      this.analysing = false;
      this.analysisModeItem.setSelected(false);
      this.enginePanel.setLineCount(1);
    }
    turnBoardToHuman();
    startFrom(new MoveTree(Board.createStandardBoard()), null);
  }

  /**
   * Stops the clocks and shows the setup dialog, as {@link GameSetup#promptUser} describes. A move
   * the computer plays while it is open does not start them, and they are still stopped when this
   * returns.
   *
   * @param title The dialog's title.
   * @return {@code true} if the dialog was confirmed.
   */
  private boolean promptSetup(final String title) {
    if (this.clock != null) {
      this.clock.stop();
    }
    this.setupOpen = true;
    try {
      return this.setup.promptUser(title);
    } finally {
      this.setupOpen = false;
    }
  }

  /**
   * Turns the board so that the human's side is at the bottom, if a human plays one side and the
   * computer the other. The change shows once the board is next drawn.
   */
  private void turnBoardToHuman() {
    final boolean whiteIsComputer = this.setup.isAIPlayer(this.board.whitePlayer());
    final boolean blackIsComputer = this.setup.isAIPlayer(this.board.blackPlayer());
    if (whiteIsComputer != blackIsComputer && this.boardView.isFlipped() != whiteIsComputer) {
      this.boardView.flip();
    }
  }

  /**
   * Shows the Setup Game dialog, with the clocks stopped while it is open, and puts its choices
   * into effect. Confirming it also takes back a resignation, so that the game goes on, and a loss
   * on time, except outside analysis mode when the clock that ran out is kept. A search for a side
   * that a human now plays is stopped and its move discarded, and so is one for a side the computer
   * still plays if its strength or limits have changed, in which case the computer searches again
   * under the new ones. A change of who plays a side turns the board as {@link #turnBoardToHuman}
   * describes. A change of time control or of the clock's starting time or increment starts new
   * clocks, each with the full starting time, from the current position. Cancelling it moves the
   * game on, unless the game has ended and its end has been reported.
   */
  private void changeSetup() {
    final boolean whiteWasComputer = this.setup.isAIPlayer(this.board.whitePlayer());
    final boolean blackWasComputer = this.setup.isAIPlayer(this.board.blackPlayer());
    if (!promptSetup("Setup Game")) {
      if (endOfGameMessage(this.board.currentPlayer()) == null || isOutOfTime() && !isLost()) {
        afterPositionChange();
      }
      return;
    }
    this.loadedGameOver = false;
    this.loss = null;
    if (this.setup.isAIPlayer(this.board.whitePlayer()) != whiteWasComputer ||
            this.setup.isAIPlayer(this.board.blackPlayer()) != blackWasComputer) {
      turnBoardToHuman();
    }
    if (clockSettingsChanged()) {
      newClock();
    }
    if (!isComputerToMove()) {
      stopSearch();
    } else if (isGameSearchRunning() && !this.activeSearch.matchesSetup()) {
      this.activeSearch.outdated = true;
      stopSearch();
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
                    this.moveTree.getPlayed().getDepth()) : null;
    this.clockPanel.setVisible(this.clock != null && !this.analysing);
  }

  /**
   * Turns analysis mode on or off. Either way the running search is stopped and the engine panel
   * and the best move arrow are cleared. Turning it on stops the clocks, hides them and gives the
   * engine panel a row for each analysis line; turning it off makes the line that leads to the
   * current position the main line, sets the clocks to the times they held at that position, or
   * at the last position they timed before it, shows them again and brings the engine panel back
   * to one line row. If the current position is the one a side lost on time in, the clocks stay as
   * they were when it did. The game is then moved on.
   *
   * @param on Whether analysis mode is on.
   */
  private void setAnalysing(final boolean on) {
    recordLossOnTime();
    this.analysing = on;
    stopSearch();
    if (!on) {
      this.moveTree.makeMainLine(this.moveTree.getPlayed());
    }
    if (this.clock != null) {
      if (on) {
        this.clock.stop();
      } else if (!isLost() || !isOutOfTime()) {
        this.clock.restoreTimesAt(this.moveTree.getPlayed().getDepth());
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
   * Turns analysis mode on and reviews the main line of the game, with a window over this one
   * that shows how far the review has come and offers to cancel it. A finished review is put into
   * the move list, as {@link GameReview#apply} describes, and its counts for each side are shown.
   * A cancelled one, or one that fails, which is reported, leaves the moves as they were. Either
   * way the position is then analysed. A game with no moves is reported instead.
   */
  private void reviewGame() {
    if (this.moveTree.getMainLineEnd() == this.moveTree.getStart()) {
      JOptionPane.showMessageDialog(this.boardView, "The game has no moves to review.",
              "Review game", JOptionPane.INFORMATION_MESSAGE);
      return;
    }
    final GameReview review = new GameReview(this.moveTree);
    final JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(this.boardView),
            "Review game", Dialog.ModalityType.APPLICATION_MODAL);
    final JProgressBar progress = new JProgressBar(0, review.getPositionCount());
    final JButton cancel = new JButton("Cancel");
    final Runnable cancelReview = () -> {
      cancel.setEnabled(false);
      review.cancel();
      engine().requestStop();
    };
    cancel.addActionListener(event -> cancelReview.run());
    dialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
    dialog.addWindowListener(new WindowAdapter() {
      @Override
      public void windowClosing(final WindowEvent event) {
        cancelReview.run();
      }
    });
    dialog.getRootPane().registerKeyboardAction(event -> cancelReview.run(),
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
    dialog.setContentPane(progressPane(progress, cancel));
    dialog.pack();
    dialog.setLocationRelativeTo(this.boardView);
    final ReviewSearch search = startReview(review, progress, dialog::dispose);
    dialog.setVisible(true);
    final Throwable failure = finishReview(review, search);
    if (failure != null) {
      ErrorMessage.show(this.boardView, "The review could not be finished.", failure);
    } else if (!review.isCancelled()) {
      JOptionPane.showMessageDialog(this.boardView, summaryPane(review), "Review game",
              JOptionPane.PLAIN_MESSAGE);
    }
  }

  /**
   * Creates the contents of the window shown while a game is reviewed.
   *
   * @param progress The bar that shows how far the review has come.
   * @param cancel The button that cancels it.
   * @return The contents.
   */
  private static JPanel progressPane(final JProgressBar progress, final JButton cancel) {
    progress.setPreferredSize(new Dimension(320, 22));
    progress.setStringPainted(true);
    progress.setString("0 of " + progress.getMaximum());
    final JPanel buttons = new JPanel();
    buttons.add(cancel);
    final JPanel pane = new JPanel(new BorderLayout(0, 10));
    pane.setBorder(BorderFactory.createEmptyBorder(14, 16, 8, 16));
    pane.add(new JLabel("Looking at each position of the game..."), BorderLayout.NORTH);
    pane.add(progress, BorderLayout.CENTER);
    pane.add(buttons, BorderLayout.SOUTH);
    return pane;
  }

  /**
   * Creates the table of what a finished review found, with White's figures to the left of what they
   * count and Black's to the right, in columns of the same width.
   *
   * @param review The review.
   * @return The table.
   */
  private static JPanel summaryPane(final GameReview review) {
    final GameReview.Summary white = review.summary(Alliance.WHITE);
    final GameReview.Summary black = review.summary(Alliance.BLACK);
    final Object[][] cells = {
        { "White", "", "Black" },
        { white.brilliants(), "Brilliant moves !!", black.brilliants() },
        { white.greats(), "Great moves !", black.greats() },
        { white.inaccuracies(), "Inaccuracies ?!", black.inaccuracies() },
        { white.mistakes(), "Mistakes ?", black.mistakes() },
        { white.blunders(), "Blunders ??", black.blunders() },
        { white.firstChoices() + " of " + white.moves(), "Engine's first choice",
            black.firstChoices() + " of " + black.moves() }
    };
    final JPanel pane = new JPanel(new BorderLayout(16, 0));
    final String[] places = { BorderLayout.WEST, BorderLayout.CENTER, BorderLayout.EAST };
    for (int column = 0; column < places.length; column++) {
      final JPanel labels = new JPanel(new GridLayout(0, 1, 0, 6));
      for (final Object[] row : cells) {
        labels.add(new JLabel(row[column].toString(), SwingConstants.CENTER));
      }
      if (column != 1) {
        labels.setPreferredSize(new Dimension(SUMMARY_COLUMN_WIDTH,
                labels.getPreferredSize().height));
      }
      pane.add(labels, places[column]);
    }
    return pane;
  }

  /**
   * Turns analysis mode on, stops the running search and starts a review on a background thread,
   * which begins once that search has finished. No other search is started until
   * {@link #finishReview} is called.
   *
   * @param review The review.
   * @param progress The bar that shows how far the review has come.
   * @param finished Run on the event dispatch thread once the review has finished, been cancelled
   *                 or failed.
   * @return The review's search.
   */
  private ReviewSearch startReview(final GameReview review, final JProgressBar progress,
                                   final Runnable finished) {
    final ReviewSearch search =
            new ReviewSearch(review, this.activeSearch, progress, finished);
    this.reviewing = true;
    this.analysisModeItem.setSelected(true);
    setAnalysing(true);
    search.execute();
    return search;
  }

  /**
   * Puts a review into the move list, unless it was cancelled or failed, and analyses the
   * position again, with a new engine if it failed.
   *
   * @param review The review.
   * @param search The review's search, which has ended.
   * @return What went wrong if the review failed, otherwise {@code null}.
   */
  private Throwable finishReview(final GameReview review, final ReviewSearch search) {
    this.reviewing = false;
    Throwable failure = null;
    try {
      search.get();
      if (!review.isCancelled()) {
        review.apply();
      }
    } catch (final InterruptedException | ExecutionException | RuntimeException exception) {
      discardEngines();
      failure = exception;
    }
    afterPositionChange();
    return failure;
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
   * gives the side to move to the computer, and the game is not one loaded with its result decided
   * that has not been played on, nor one a side has resigned or lost on time.
   *
   * @return {@code true} if the computer plays the side to move now.
   */
  private boolean isComputerToMove() {
    return !this.analysing && !this.loadedGameOver && !isLost() &&
            this.setup.isAIPlayer(this.board.currentPlayer());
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
   * ended, and runs the clock timer only while a clock runs. In analysis mode, while the dialog of
   * New Game and Setup Game is open, in a game loaded with its result decided that has not been
   * played on, and with a human to move in the game the window opened on before a human has played a
   * move, the clocks are stopped whether or not the game goes on, and with no game clock the timer
   * is only stopped.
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
    if (gameGoesOn && !this.loadedGameOver && !this.setupOpen &&
            (!this.clockAwaitsHuman || isComputerToMove())) {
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
   * Records that the side to move has lost on time, if it has run out of time and the game has not
   * already ended by a resignation or a loss on time.
   */
  private void recordLossOnTime() {
    if (isOutOfTime() && !isLost()) {
      this.loss = new Loss(this.board.currentPlayer().getAlliance(), this.moveTree.getPlayed(),
              true);
    }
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
   * End, with no modifier key, in the game window while no menu is open, and if it is a press,
   * goes one move back, one move forward along the line being followed, to the start of the game,
   * or, for End, to the end of that line in analysis mode and to the position being played during a
   * game. A mouse button may be held down, as it is while a piece is dragged. The key events this
   * returns {@code true} for go no further, so the component with the keyboard focus does not
   * receive them.
   *
   * @param event The key event.
   * @param frame The game window.
   * @return {@code true} if the event was taken as a move through the game.
   */
  private boolean isNavigationKey(final KeyEvent event, final JFrame frame) {
    final int key = event.getKeyCode();
    final boolean navigation = key == KeyEvent.VK_LEFT || key == KeyEvent.VK_RIGHT ||
            key == KeyEvent.VK_HOME || key == KeyEvent.VK_END;
    if (event.getID() == KeyEvent.KEY_TYPED || !navigation ||
            (event.getModifiersEx() & MODIFIER_KEYS) != 0 || !isInWindow(event, frame) ||
            MenuSelectionManager.defaultManager().getSelectedPath().length > 0) {
      return false;
    }
    if (event.getID() == KeyEvent.KEY_PRESSED) {
      final MoveTree.Node target = switch (key) {
        case KeyEvent.VK_LEFT -> shownMove().getParent();
        case KeyEvent.VK_RIGHT -> this.moveTree.next(shownMove());
        case KeyEvent.VK_HOME -> this.moveTree.getStart();
        default -> this.analysing ? this.moveTree.getLineEnd() : this.moveTree.getPlayed();
      };
      if (target != null) {
        goToMove(target);
      }
    }
    return true;
  }

  /**
   * Returns whether a key event is a press or release of V with the menu shortcut key, Ctrl on
   * Windows, and no other modifier, in the game window while no menu is open, and if it is a
   * press, does Paste PGN or FEN once the event has been handled. The key events this returns
   * {@code true} for go no further, so the component with the keyboard focus does not receive
   * them.
   *
   * @param event The key event.
   * @param frame The game window.
   * @return {@code true} if the event was taken as Paste PGN or FEN.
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
   * Returns the move that led to the position on the board.
   *
   * @return The move that led to the browsed position while one is shown, otherwise to the
   *     position being played, or the start of the move tree if no move did.
   */
  private MoveTree.Node shownMove() {
    return this.browsedBoard == null ? this.moveTree.getPlayed() : this.browsedMove;
  }

  /**
   * Goes to the position after a move clicked in the move list or on the graph, as
   * {@link #goToMove} does, and makes the line followed the one that leads to it and goes on with
   * the first reply to each move from there.
   *
   * @param move The move.
   */
  private void goToClickedMove(final MoveTree.Node move) {
    this.moveTree.chooseLine(move);
    goToMove(move);
  }

  /**
   * Shows the moves of the game in the move list and their scores on the graph.
   *
   * @param shown The move that led to the position on the board, or the start of the move tree.
   */
  private void showMoves(final MoveTree.Node shown) {
    this.evaluationGraph.showGame(this.moveTree, shown);
    this.historyPanel.redo(this.moveTree, shown);
  }

  /**
   * Goes to the position after the given move, unless it is already on the board. In analysis
   * mode moves are taken back and played on the board to reach it and the position is analysed,
   * as after an undo. Otherwise the position is only shown: the selection and the promotion choice
   * are cleared, a piece being dragged is put back, and no piece can be picked up until the board
   * shows the position being played again, which it does once that position is gone to or the game
   * moves on.
   *
   * @param move The move, or the start of the move tree.
   */
  private void goToMove(final MoveTree.Node move) {
    if (move == shownMove()) {
      return;
    }
    if (this.analysing) {
      this.moveTree.goTo(move, this.board);
      positionReplaced();
      return;
    }
    this.boardView.cancelPromotionChoice();
    this.boardView.cancelDrag();
    this.selectedSquare = -1;
    this.moveTree.follow(move);
    this.browsedBoard = move == this.moveTree.getPlayed() ? null :
            this.moveTree.positionAfter(move);
    this.browsedMove = move;
    showMoves(move);
    redrawBoard();
  }

  /**
   * Creates the menu a right click on a move in the move list opens in analysis mode, with Make
   * main line enabled only for a move that is not on the main line.
   *
   * @param move The move.
   * @return The menu.
   */
  private JPopupMenu moveMenu(final MoveTree.Node move) {
    final JPopupMenu menu = new JPopupMenu();
    final JMenuItem mainLineItem = menuItem("Make main line", KeyEvent.VK_M, () -> {
      this.moveTree.makeMainLine(move);
      showMoves(shownMove());
    });
    mainLineItem.setEnabled(!this.moveTree.isOnMainLine(move));
    menu.add(mainLineItem);
    menu.add(menuItem("Delete from this move", KeyEvent.VK_D, () -> deleteFrom(move)));
    return menu;
  }

  /**
   * Deletes a move and every move after it, side lines included, in analysis mode. If the
   * position being analysed is after the move, the position before the move is gone to first.
   *
   * @param move The move.
   */
  private void deleteFrom(final MoveTree.Node move) {
    final boolean played = MoveTree.isOnLineTo(move, this.moveTree.getPlayed());
    if (played) {
      this.moveTree.goTo(move.getParent(), this.board);
    }
    this.moveTree.remove(move);
    if (played) {
      positionReplaced();
    } else {
      showMoves(shownMove());
    }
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
      this.activeSearch.searchEngine.requestStop();
    }
  }

  /**
   * Hides the promotion choice and the best move arrow if they are shown, returns the board to the
   * position being played if another is shown, records a loss on time if the side to move has run
   * out of time, brings every panel up to date with the position, shows a checkmate or draw on the
   * evaluation bar as {@link #showBoardResult} describes, runs the clock of the side to move if
   * the game goes on and stops the clocks if it has ended, and moves the game on. Outside
   * analysis mode that reports the end of the game if it has ended, or starts a search if the
   * computer is to move. In analysis mode it starts an analysis search unless the game has ended,
   * in which case the engine panel is cleared and nothing is reported. While a search is still
   * running, the game is moved on only once that search finishes, so one search runs at a time; in
   * analysis mode that search is asked to stop. During a game review no analysis search is
   * started. Starting a search for the computer's move prints a line to {@link System#out}.
   */
  private void afterPositionChange() {
    this.boardView.cancelPromotionChoice();
    this.boardView.showBestMove(-1, -1);
    this.browsedBoard = null;
    this.moveTree.follow(this.moveTree.getPlayed());
    showMoves(this.moveTree.getPlayed());
    redrawBoard();
    showBoardResult();
    recordLossOnTime();
    final Player toMove = this.board.currentPlayer();
    final String ending = endOfGameMessage(toMove);
    runClock(ending == null);
    this.resignItem.setEnabled(canResign());
    if (this.activeSearch != null) {
      if (this.analysing) {
        stopSearch();
      }
      this.restartEngineAfterSearch = true;
      return;
    }
    this.restartEngineAfterSearch = false;
    if (this.analysing) {
      if (ending != null) {
        this.enginePanel.clear();
      } else if (!this.reviewing) {
        startSearch(true);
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
   * Sets the evaluation bar to the result if the position has ended the game: all of it for the
   * side that has given checkmate, or half for each side in a draw. In any other position, one a
   * side has resigned or lost on time in included, the bar is left as it is.
   */
  private void showBoardResult() {
    final Player toMove = this.board.currentPlayer();
    if (toMove.isInCheckMate()) {
      this.boardView.showEvaluation(toMove.getAlliance().isWhite() ? 0.0 : 1.0);
    } else if (toMove.isInStaleMate() || BoardUtils.isDrawnPosition(this.board)) {
      this.boardView.showEvaluation(0.5);
    }
  }

  /**
   * Starts a search of the current position, with Move now enabled only for a search for a move
   * to play. A search that cannot be started is reported as {@link #searchFailed} describes.
   *
   * @param analysis Whether the search is an analysis search, which runs until it is stopped and
   *                 whose move is never played.
   */
  private void startSearch(final boolean analysis) {
    try {
      this.activeSearch = new EngineSearch(analysis);
      setMoveNowEnabled(!analysis);
      this.activeSearch.execute();
    } catch (final RuntimeException | Error failure) {
      this.activeSearch = null;
      setMoveNowEnabled(false);
      searchFailed(analysis, failure);
    }
  }

  /**
   * Reports a search that failed, with the clocks stopped, and offers to try again, which moves the
   * game on as {@link #afterPositionChange} does. If the offer is declined the game stays as it is,
   * with the clocks stopped, until it is next moved on. The engines are replaced by new ones for
   * the next search. A failure is only printed, to {@link System#err}, if the position has changed
   * since, in which case the game is moved on, or during a game review, which reports it.
   *
   * @param analysis Whether the search was an analysis search.
   * @param failure The error.
   */
  private void searchFailed(final boolean analysis, final Throwable failure) {
    discardEngines();
    if (this.restartEngineAfterSearch || this.reviewing) {
      failure.printStackTrace();
      restartEngineIfRequested();
      return;
    }
    this.clockTimer.stop();
    if (this.clock != null) {
      this.clock.stop();
      showClocks();
    }
    if (ErrorMessage.offerRetry(this.boardView, analysis ? "The analysis stopped." :
            "The computer could not finish its move.", failure)) {
      afterPositionChange();
    }
  }

  /** Shuts down the engines, for the next search to create new ones. */
  private void discardEngines() {
    if (this.engine != null) {
      this.engine.shutdown();
      this.engine = null;
    }
    if (this.limitedEngine != null) {
      this.limitedEngine.shutdown();
      this.limitedEngine = null;
    }
  }

  /**
   * Returns the message announcing the end of the game, if it has ended by a resignation, the side
   * to move running out of time, checkmate, stalemate, threefold repetition, the fifty-move rule or
   * insufficient material.
   *
   * @param toMove The player to move.
   * @return The message, or {@code null} if the game goes on.
   */
  private String endOfGameMessage(final Player toMove) {
    if (isLost() && !this.loss.onTime()) {
      return "Game Over: Player " + this.loss.side() + " has resigned!";
    }
    if (isLost() || isOutOfTime()) {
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

  /**
   * Looks at the game again if the position changed while the search that just ended ran and it has
   * not been looked at since that search ended.
   */
  private void restartEngineIfRequested() {
    if (this.restartEngineAfterSearch) {
      afterPositionChange();
    }
  }

  /**
   * Shows the position on the board view, with the selected piece and the move that led to the
   * position marked, or the browsed position with the move that led to it marked.
   */
  private void redrawBoard() {
    final Move lastMove = shownMove().getMove();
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
   * Returns the engine that analyses and plays at full strength, creating it on first use.
   *
   * @return The engine.
   */
  private AlphaBeta engine() {
    if (this.engine == null) {
      this.engine = new AlphaBeta();
    }
    return this.engine;
  }

  /**
   * Returns the engine that plays below full strength, creating it on first use. It searches on one
   * thread and shares nothing with {@link #engine()}, so what analysis has found does not make it
   * play more strongly.
   *
   * @return The engine that plays the computer's moves below full strength.
   */
  private AlphaBeta limitedEngine() {
    if (this.limitedEngine == null) {
      this.limitedEngine = new AlphaBeta(LIMITED_TABLE_SIZE_MB, 1);
    }
    return this.limitedEngine;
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
  static Move legalMove(final Board position, final int code) {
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
   * Replaces the game with the given one, with new clocks at the position being played in it.
   *
   * @param tree The moves of the game and its side lines, which this window goes on to change.
   * @param tags The tags the game was loaded with, by name, or {@code null} for a game begun
   *             today.
   */
  private void startFrom(final MoveTree tree, final SequencedMap<String, String> tags) {
    this.moveTree = tree;
    this.board = tree.positionAfter(tree.getPlayed());
    this.loadedTags = tags;
    this.loadedGameOver = tags != null &&
            DECIDED_RESULTS.contains(tags.getOrDefault("Result", "*"));
    this.gameDate = gameDate(tags == null ? null : tags.get("Date"));
    this.loadedMoves = tree.getMainLineNotations();
    this.loss = null;
    this.clockAwaitsHuman = false;
    newClock();
    positionReplaced();
  }

  /**
   * Stops the running search, whose move belongs to the position just left, clears the selection,
   * the engine panel and the evaluation bar, which belong to that position too, puts back a piece
   * being dragged and moves the game on.
   */
  private void positionReplaced() {
    stopSearch();
    this.boardView.cancelDrag();
    this.selectedSquare = -1;
    this.enginePanel.clear();
    this.boardView.showEvaluation(0.5);
    afterPositionChange();
  }

  /**
   * Asks for a Forsyth-Edwards Notation string and starts a game from the position it describes,
   * as {@link #startFromFen} does.
   */
  private void loadPosition() {
    final String fen = JOptionPane.showInputDialog(this.boardView, "Enter a FEN string:",
            "Load FEN", JOptionPane.PLAIN_MESSAGE);
    if (fen != null && !fen.isBlank()) {
      startFromFen(fen, "Load FEN");
    }
  }

  /**
   * Starts a game from the position a Forsyth-Edwards Notation string describes. Replacing an
   * unfinished game is confirmed first, as {@link #confirmReplacement} does. A malformed string is
   * reported, and it or a replacement not confirmed leaves the game as it was.
   *
   * @param fen The string.
   * @param title The title of the question.
   */
  private void startFromFen(final String fen, final String title) {
    final Board loaded;
    try {
      loaded = FenParser.parse(fen);
    } catch (final IllegalArgumentException exception) {
      JOptionPane.showMessageDialog(this.boardView, exception.getMessage(), "Invalid FEN",
              JOptionPane.ERROR_MESSAGE);
      return;
    }
    if (confirmReplacement(title)) {
      startFrom(new MoveTree(loaded), null);
    }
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
   * gives it. A name that does not end in ".pgn" is given that ending, replacing a file that exists
   * is confirmed first, and a name that is not allowed or a file that cannot be written is
   * reported.
   */
  private void saveGame() {
    final JFileChooser chooser = pgnChooser();
    chooser.setSelectedFile(new File("game-" + this.gameDate + ".pgn"));
    if (chooser.showSaveDialog(this.boardView) != JFileChooser.APPROVE_OPTION) {
      return;
    }
    final File file = withPgnEnding(chooser.getSelectedFile());
    this.settings.put(PGN_FOLDER_KEY, file.getAbsoluteFile().getParent());
    if (file.exists() && JOptionPane.showConfirmDialog(this.boardView,
            file.getName() + " already exists. Replace it?", "Save PGN",
            JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
      return;
    }
    try {
      Files.writeString(file.toPath(), gameText(), StandardCharsets.UTF_8);
    } catch (final InvalidPathException | IOException exception) {
      showFileError("Could not save " + file.getName(), exception, "Save PGN");
    }
  }

  /**
   * Asks for a file, with no name filled in, and replaces the game with a game in it, as
   * {@link #chooseGame} does. A name with no file of its own stands for the file with ".pgn" added,
   * if there is one. A name that is not allowed or a file that cannot be read is reported and
   * leaves the game as it was.
   */
  private void loadGame() {
    final JFileChooser chooser = pgnChooser();
    chooser.setSelectedFile(null);
    if (chooser.getUI() instanceof final BasicFileChooserUI dialog) {
      dialog.setFileName("");
    }
    if (chooser.showOpenDialog(this.boardView) != JFileChooser.APPROVE_OPTION) {
      return;
    }
    final File chosen = chooser.getSelectedFile();
    final File withEnding = withPgnEnding(chosen);
    final File file = !chosen.exists() && withEnding.exists() ? withEnding : chosen;
    this.settings.put(PGN_FOLDER_KEY, file.getAbsoluteFile().getParent());
    final PgnReader.Listing listing;
    try {
      listing = listGames(file.toPath());
    } catch (final InvalidPathException | IOException exception) {
      showFileError("Could not read " + file.getName(), exception, "Load PGN");
      return;
    }
    if (listing != null) {
      chooseGame(listing, "Load PGN: " + file.getName());
    }
  }

  /**
   * Returns a file with ".pgn" added to its name, or the file itself if its name ends in that, in
   * upper or lower case.
   *
   * @param file The file.
   * @return The file whose name ends in ".pgn".
   */
  private static File withPgnEnding(final File file) {
    return file.getName().toLowerCase().endsWith(".pgn") ? file :
            new File(file.getParentFile(), file.getName() + ".pgn");
  }

  /**
   * Reports a file that could not be written or read, and why.
   *
   * @param what What could not be done, without a full stop.
   * @param failure The error.
   * @param title The title of the message.
   */
  private void showFileError(final String what, final Exception failure, final String title) {
    JOptionPane.showMessageDialog(this.boardView, what + ".\n" + fileErrorReason(failure), title,
            JOptionPane.ERROR_MESSAGE);
  }

  /**
   * Returns why a file could not be written or read.
   *
   * @param failure The error.
   * @return The reason, in the system's words where it gives one.
   */
  private static String fileErrorReason(final Exception failure) {
    return switch (failure) {
      case InvalidPathException _ -> "A file or folder name cannot end with a space or contain " +
              "any of < > : \" | ? *";
      case AccessDeniedException _ -> "Access to the file or its folder was denied.";
      case NoSuchFileException _ -> "The file or its folder was not found.";
      case FileSystemException error when error.getReason() != null -> error.getReason();
      default -> failure.getMessage() == null ? failure.toString() : failure.getMessage();
    };
  }

  /**
   * Replaces the game with what the text on the clipboard holds, as {@link #startFromText} does. A
   * clipboard that cannot be read or holds no text is reported and leaves the game as it was.
   */
  private void pasteGame() {
    final String text;
    try {
      text = (String) Toolkit.getDefaultToolkit().getSystemClipboard()
              .getData(DataFlavor.stringFlavor);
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
    startFromText(text);
  }

  /**
   * Replaces the game with what a text holds. A text that starts with the piece placement of a
   * Forsyth-Edwards Notation string starts a game from the position its first line describes, as
   * {@link #startFromFen} does, and any other is read as Portable Game Notation, of which
   * {@link #chooseGame} loads a game.
   *
   * @param text The text.
   */
  private void startFromText(final String text) {
    final String content = text.strip();
    if (FEN_START.matcher(content).lookingAt()) {
      startFromFen(content.lines().findFirst().orElseThrow(), "Paste FEN");
      return;
    }
    final PgnReader.Listing listing;
    try {
      listing = listGames(new StringReader(text));
    } catch (final IOException exception) {
      throw new UncheckedIOException(exception);
    }
    if (listing != null) {
      chooseGame(listing, "Paste PGN");
    }
  }

  /**
   * Reports a clipboard that Paste PGN or FEN cannot read.
   *
   * @param message What went wrong.
   */
  private void showPasteError(final String message) {
    JOptionPane.showMessageDialog(this.boardView, message, "Paste PGN or FEN",
            JOptionPane.ERROR_MESSAGE);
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
   * clocks there, which run at once unless the game's result is decided. The only game loads at
   * once; of several, the one chosen in a {@link GamePicker} loads. Replacing an unfinished game
   * is confirmed first, as {@link #confirmReplacement} does. The game's tags are kept for Save PGN,
   * and side lines that could not be loaded in full are reported. A game that cannot be loaded is
   * reported, and it, a picker closed with no game loaded or a replacement not confirmed leaves the
   * game as it was.
   *
   * @param listing The games.
   * @param source What the games were read from, which starts the titles of the picker and of the
   *               question.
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
    if (!confirmReplacement(source)) {
      return;
    }
    if (!game.problems().isEmpty()) {
      JOptionPane.showMessageDialog(this.boardView, problemMessage(game.problems()),
              "Side lines cut short", JOptionPane.INFORMATION_MESSAGE);
    }
    startFrom(game.tree(), game.tags());
  }

  /**
   * Asks whether to replace the game on the board if it is unfinished, as {@link #isGameUnfinished}
   * describes.
   *
   * @param title The title of the question.
   * @return {@code true} if the game is not unfinished or the answer was yes.
   */
  private boolean confirmReplacement(final String title) {
    return !isGameUnfinished() || JOptionPane.showConfirmDialog(this.boardView,
            "The game on the board is not finished. Replace it?", title,
            JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION;
  }

  /**
   * Returns whether the game has moves on its main line, has no result yet and, if it was loaded,
   * has had its main line changed since.
   *
   * @return {@code true} if the game is unfinished.
   */
  private boolean isGameUnfinished() {
    final List<String> moves = this.moveTree.getMainLineNotations();
    return !moves.isEmpty() && !moves.equals(this.loadedMoves) &&
            result(this.moveTree.positionAfter(this.moveTree.getMainLineEnd())).equals("*");
  }

  /**
   * Returns the message that reports the side lines of a game that were not loaded in full.
   *
   * @param problems Why each was cut short, at least one.
   * @return The message, which counts them and gives the first reason.
   */
  private static String problemMessage(final List<String> problems) {
    final String first = problems.getFirst();
    return problems.size() == 1 ? "A side line was cut short. " + first :
            problems.size() + " side lines were cut short. The first: " + first;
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
   * files in the folder a game was last saved to or loaded from, in this run or an earlier one.
   *
   * @return The file dialog.
   */
  private JFileChooser pgnChooser() {
    if (this.pgnChooser == null) {
      this.pgnChooser = new JFileChooser(this.settings.getText(PGN_FOLDER_KEY, null));
      this.pgnChooser.setFileFilter(new FileNameExtensionFilter("PGN files (*.pgn)", "pgn"));
    }
    return this.pgnChooser;
  }

  /**
   * Returns the game in Portable Game Notation: every move of the game and its side lines, with
   * their comments and glyphs, the seven standard tags, SetUp and FEN tags when the game did not
   * start from the standard position, and a TimeControl tag under a game clock. White and Black
   * are named for who the Setup Game dialog says plays them, the date is the day the game began,
   * and the result is that of the position at the end of the main line. A game that was loaded has
   * the tags {@link PgnWriter#loadedTags} gives instead, and while its main line is the moves
   * loaded, no TimeControl tag but its own.
   *
   * @return The game.
   */
  private String gameText() {
    final Board end = this.moveTree.positionAfter(this.moveTree.getMainLineEnd());
    final boolean asLoaded = this.loadedTags != null &&
            this.moveTree.getMainLineNotations().equals(this.loadedMoves);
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
    final String startFen = FenWriter.write(
            this.moveTree.positionAfter(this.moveTree.getStart()));
    if (!startFen.equals(FenWriter.write(Board.createStandardBoard()))) {
      tags.put("SetUp", "1");
      tags.put("FEN", startFen);
    }
    if (this.clock != null && !asLoaded) {
      tags.put("TimeControl",
              PgnWriter.timeControl(this.clock.getStartMillis(), this.clock.getIncrementMillis()));
    }
    return PgnWriter.write(tags, this.moveTree);
  }

  /**
   * Returns the result of the game in the given position: a win for the other side if a side has
   * resigned or lost on time in a position of the main line, a win for the side not to move if the
   * side to move is mated or, outside analysis mode and if it is the position being played, has
   * run out of time, a draw by stalemate, threefold repetition, the fifty-move rule or
   * insufficient material, and otherwise a game still in progress.
   *
   * @param end The position at the end of the main line.
   * @return "1-0", "0-1", "1/2-1/2" or "*".
   */
  private String result(final Board end) {
    final Player toMove = end.currentPlayer();
    if (this.loss != null && this.moveTree.isOnMainLine(this.loss.move())) {
      return this.loss.side().isWhite() ? "0-1" : "1-0";
    }
    final boolean beingPlayed = this.moveTree.getPlayed() == this.moveTree.getMainLineEnd();
    if (toMove.isInCheckMate() || beingPlayed && isOutOfTime()) {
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
   * position. The moves taken back are deleted with every move after them, side lines included.
   */
  private void undoLastMove() {
    if (this.moveTree.getPlayed() == this.moveTree.getStart()) {
      return;
    }
    final boolean computerPlaysBoth = this.setup.isAIPlayer(this.board.whitePlayer()) &&
            this.setup.isAIPlayer(this.board.blackPlayer());
    takeBackOneMove();
    while (!computerPlaysBoth && this.moveTree.getPlayed() != this.moveTree.getStart() &&
            isComputerToMove()) {
      takeBackOneMove();
    }
    if (this.clock != null) {
      this.clock.restoreTimesAt(this.moveTree.getPlayed().getDepth());
    }
    positionReplaced();
  }

  /** Takes the last move back on the board and deletes it and every move after it. */
  private void takeBackOneMove() {
    final MoveTree.Node last = this.moveTree.getPlayed();
    this.moveTree.goTo(last.getParent(), this.board);
    this.moveTree.remove(last);
  }

  /**
   * Returns whether a human is to move in a game that has not ended, with the position being
   * played on the board.
   *
   * @return {@code true} if the human to move may play a move now.
   */
  private boolean isHumanTurn() {
    return this.browsedBoard == null && !isComputerToMove() && !isLost() &&
            !isOutOfTime() && !BoardUtils.isEndOfGame(this.board) &&
            !BoardUtils.isDrawnPosition(this.board);
  }

  /**
   * Returns whether the game has ended by a recorded resignation or loss on time: outside analysis
   * mode, one in the position being played. Taking back a move therefore takes it back too.
   *
   * @return {@code true} if a side has resigned or lost on time.
   */
  private boolean isLost() {
    return !this.analysing && this.loss != null &&
            this.loss.move() == this.moveTree.getPlayed();
  }

  /**
   * Returns whether a human can resign: outside analysis mode, in a game that has not ended, was
   * not loaded with its result decided, unless played on since, and has a human on a side.
   *
   * @return {@code true} if a human can resign now.
   */
  private boolean canResign() {
    return !this.analysing && !this.loadedGameOver &&
            endOfGameMessage(this.board.currentPlayer()) == null &&
            !(this.setup.isAIPlayer(this.board.whitePlayer()) &&
                    this.setup.isAIPlayer(this.board.blackPlayer()));
  }

  /**
   * Returns the side a resignation is made for: the human's against the computer, and the side to
   * move between two humans.
   *
   * @return The side.
   */
  private Alliance resigningSide() {
    if (this.setup.isAIPlayer(this.board.whitePlayer())) {
      return Alliance.BLACK;
    }
    return this.setup.isAIPlayer(this.board.blackPlayer()) ? Alliance.WHITE :
            this.board.currentPlayer().getAlliance();
  }

  /**
   * Asks whether to resign and, if so, ends the game, which is reported once a running search has
   * stopped. The clocks run while the question is open. Does nothing if the game has ended.
   */
  private void resign() {
    if (!canResign() || JOptionPane.showConfirmDialog(this.boardView,
            "Resign the game as " + resigningSide() + "?", "Resign", JOptionPane.YES_NO_OPTION,
            JOptionPane.QUESTION_MESSAGE) != JOptionPane.YES_OPTION || !canResign()) {
      return;
    }
    this.loss = new Loss(resigningSide(), this.moveTree.getPlayed(), false);
    this.selectedSquare = -1;
    stopSearch();
    afterPositionChange();
  }

  /**
   * A resignation or a loss on time.
   *
   * @param side The side that lost.
   * @param move The last move played before it, or the start of the tree.
   * @param onTime Whether the side ran out of time, as opposed to resigning.
   */
  private record Loss(Alliance side, MoveTree.Node move, boolean onTime) {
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
   * reports the loss on time. In analysis mode a move that differs from those already recorded
   * there begins a side line; otherwise the move goes on the main line, one that was in its place
   * begins a side line, and a resignation or loss on time recorded earlier is forgotten.
   *
   * @param move The move.
   */
  private void play(final Move move) {
    if (this.clock != null && !this.analysing &&
            !this.clock.moveMade(this.board.currentPlayer().getAlliance())) {
      afterPositionChange();
      return;
    }
    if (!isComputerToMove()) {
      this.clockAwaitsHuman = false;
    }
    this.moveTree.play(move, this.board, !this.analysing);
    if (!this.analysing) {
      this.loadedGameOver = false;
      this.loss = null;
    }
    afterPositionChange();
  }

  /**
   * A search run on a background thread against a private copy of the position: either a search
   * for the computer's move, finding one line, or an analysis search, which finds the number of
   * lines analysis shows and runs until it is stopped. Each finished iteration is shown on the
   * engine panel, its first line on the evaluation bar and, for an analysis search, the first
   * line's first move as the best move arrow. The move a search for the computer's move finds is
   * played when it finishes, unless the game has moved on in the meantime, the computer no longer
   * plays the side to move or the search is outdated; an analysis search's move is never played.
   * <p>
   * A search for the computer's move that starts in a position of the opening book searches nothing
   * and returns a move {@link OpeningMoves#choose} picks, whatever the computer's strength.
   * <p>
   * When the Setup Game dialog gives the computer less than full strength, a search for its move
   * runs on {@link #limitedEngine()}, finds a line for every legal move, no deeper than the
   * {@link SkillLevel} searches, and returns the move the level chooses from them. In a position
   * where {@link SkillLevel#choosesLine} is {@code false} it returns the best move found to that
   * depth.
   */
  private final class EngineSearch extends SwingWorker<Move, AlphaBeta.Iteration> {

    /** Whether this is an analysis search. */
    private final boolean analysis;

    /**
     * The latest record passed for each line, by line number less one, or {@code null} for a line
     * not yet passed.
     */
    private final AlphaBeta.Iteration[] latestLines;

    /** The strength this search plays at, always full strength for an analysis search. */
    private final SkillLevel level;

    /** Whether the strength this search plays at chooses the move from a line for every one. */
    private final boolean choosesLine;

    /** The depth the strength this search plays at allows in this position. */
    private final int levelDepth;

    /**
     * The records of every line of the latest finished iteration, best first, kept only when the
     * level chooses the move from them and used only on the background thread.
     */
    private final List<AlphaBeta.Iteration> finishedLines = new ArrayList<>();

    /**
     * Whether the move returned came from the opening book, set on the background thread before it
     * returns the move.
     */
    private boolean fromBook;

    /** The node count of the latest record passed. */
    private long latestNodes;

    /** The milliseconds of the latest record passed. */
    private long latestMillis;

    /**
     * The position the search runs against, copied from the game board when this search is
     * created, so that the background thread never touches the game board.
     */
    private final Board searchBoard;

    /** The game clock when this search was created, or {@code null} if there was none. */
    private final GameClock gameClock;

    /**
     * Whether the Setup Game dialog has changed the strength or limits of the computer's moves
     * since this search was created, so that its move must not be played.
     */
    private boolean outdated;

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
     * on the computer's clock now, holding back {@link #MOVE_OVERHEAD_MILLIS}. The depth is never
     * more than the strength this search plays at allows.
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
      this.gameClock = Table.this.clock;
      final GameSetup choices = Table.this.setup;
      this.level = analysis ? SkillLevel.FULL_STRENGTH : choices.getSkillLevel();
      this.choosesLine = this.level.choosesLine(this.searchBoard);
      this.levelDepth = this.level.getDepth(this.searchBoard);
      if (analysis) {
        this.searchDepth = TIME_LIMITED_DEPTH;
        this.softTimeLimitMillis = AlphaBeta.UNLIMITED_TIME;
        this.timeLimitMillis = AlphaBeta.UNLIMITED_TIME;
      } else if (this.gameClock != null) {
        final long remainingMillis =
                this.gameClock.remainingMillis(this.gameBoard.currentPlayer().getAlliance());
        this.searchDepth = Math.min(TIME_LIMITED_DEPTH, this.levelDepth);
        this.softTimeLimitMillis = TimeAllocation.clockAllocation(remainingMillis,
                this.gameClock.getIncrementMillis(), TimeAllocation.DEFAULT_MOVES_TO_GO,
                MOVE_OVERHEAD_MILLIS);
        this.timeLimitMillis = TimeAllocation.clockMaximum(remainingMillis,
                this.softTimeLimitMillis, MOVE_OVERHEAD_MILLIS);
      } else if (choices.getTimeControl() == GameSetup.TimeControl.DEPTH) {
        this.searchDepth = Math.min(choices.getSearchDepth(), this.levelDepth);
        this.softTimeLimitMillis = AlphaBeta.UNLIMITED_TIME;
        this.timeLimitMillis = AlphaBeta.UNLIMITED_TIME;
      } else {
        this.searchDepth = Math.min(TIME_LIMITED_DEPTH, this.levelDepth);
        this.softTimeLimitMillis = choices.getMoveTimeMillis();
        this.timeLimitMillis = choices.getMoveTimeMillis();
      }
      this.searchEngine = this.level.isLimited() ? limitedEngine() : engine();
      this.searchEngine.clearStopRequest();
      this.searchEngine.setMultiPv(
              this.choosesLine ? MoveGenerator.MAX_MOVES : this.latestLines.length);
      this.searchEngine.setIterationListener(iteration -> iterationFinished(iteration));
    }

    /**
     * Passes a record of a finished iteration on to {@link #process} and, when the level chooses
     * the move from the lines, keeps it with the others of its iteration. Runs on the background
     * thread.
     *
     * @param iteration The record of one line of the iteration.
     */
    private void iterationFinished(final AlphaBeta.Iteration iteration) {
      if (this.choosesLine) {
        if (iteration.line() == 1) {
          this.finishedLines.clear();
        }
        this.finishedLines.add(iteration);
      }
      publish(iteration);
    }

    /**
     * Searches this search's copy of the position, or picks a move for it from the opening book, on
     * a background thread. A move from the book, and any move below full strength, is returned no
     * sooner than {@link #SHORTEST_REPLY_MILLIS} after this started, or than the time planned for it
     * if that is shorter.
     *
     * @return The move to play, or the null move if the side to move has no legal move.
     * @throws InterruptedException If the thread is interrupted while it holds a move back.
     */
    @Override
    protected Move doInBackground() throws InterruptedException {
      final long startNanos = System.nanoTime();
      final Move bookMove = this.analysis ? null : Table.this.openingMoves.join()
              .choose(this.searchBoard, ThreadLocalRandom.current());
      if (bookMove != null) {
        this.fromBook = true;
        holdBack(startNanos);
        return bookMove;
      }
      final Move best = this.searchEngine.execute(this.searchBoard, this.searchDepth,
              AlphaBeta.UNLIMITED_NODES, this.softTimeLimitMillis, this.timeLimitMillis);
      final Move chosen = this.finishedLines.isEmpty() ? null : legalMove(this.searchBoard,
              this.level.chooseLine(this.finishedLines, ThreadLocalRandom.current())
                      .principalVariation()[0]);
      if (this.level.isLimited()) {
        holdBack(startNanos);
      }
      return chosen == null ? best : chosen;
    }

    /**
     * Waits until {@link #SHORTEST_REPLY_MILLIS}, or the time planned for the move if that is
     * shorter, has passed since the given time.
     *
     * @param startNanos The {@link System#nanoTime()} at which work on the move started.
     * @throws InterruptedException If the thread is interrupted while it waits.
     */
    private void holdBack(final long startNanos) throws InterruptedException {
      final long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000;
      Thread.sleep(Math.max(0,
              Math.min(SHORTEST_REPLY_MILLIS, this.softTimeLimitMillis) - elapsedMillis));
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
     * Returns whether this search, one for the computer's move, plays at the strength and under
     * the clock, depth or time per move that a search created now would.
     *
     * @return {@code true} if the strength and the limits are still those now in effect.
     */
    private boolean matchesSetup() {
      final GameSetup choices = Table.this.setup;
      if (this.level != choices.getSkillLevel() || this.gameClock != Table.this.clock) {
        return false;
      }
      if (this.gameClock != null) {
        return true;
      }
      if (choices.getTimeControl() == GameSetup.TimeControl.DEPTH) {
        return this.timeLimitMillis == AlphaBeta.UNLIMITED_TIME &&
                this.searchDepth == Math.min(choices.getSearchDepth(), this.levelDepth);
      }
      return this.timeLimitMillis == choices.getMoveTimeMillis();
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
     * Plays the move found, as {@link #playFound} describes, and moves the game on if the position
     * changed during the search, or reports the search as {@link #searchFailed} describes if it
     * failed. Runs on the event dispatch thread.
     */
    @Override
    protected void done() {
      Table.this.activeSearch = null;
      setMoveNowEnabled(false);
      final Move bestMove;
      try {
        bestMove = get();
      } catch (final InterruptedException | ExecutionException failure) {
        searchFailed(this.analysis, failure);
        return;
      }
      try {
        playFound(bestMove);
      } finally {
        restartEngineIfRequested();
      }
    }

    /**
     * Plays the move a search for the computer's move found, as {@link #play} does, unless the
     * position the search was run against has since changed, the computer no longer plays the
     * side to move, the search is outdated or it found no move, any of which it reports on
     * {@link System#out}. A move played from the opening book is named as one on the engine panel.
     * An analysis search's move is not played.
     *
     * @param bestMove The move the search returned.
     */
    private void playFound(final Move bestMove) {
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
      if (this.outdated) {
        System.out.println("Discarding the computer's move: its strength or time control " +
                "changed while it was thinking.");
        return;
      }
      if (bestMove == Move.nullMove()) {
        System.out.println("The search returned no move, so there is nothing to play.");
        return;
      }
      if (this.fromBook) {
        Table.this.enginePanel.showBookMove();
      }
      play(bestMove);
    }
  }

  /** A game review's searches, run one after another on a background thread. */
  private final class ReviewSearch extends SwingWorker<Void, Integer> {

    /** The review. */
    private final GameReview review;

    /** The search that was running when the review was asked for, or {@code null}. */
    private final EngineSearch previous;

    /** The bar that shows how far the review has come. */
    private final JProgressBar progress;

    /** Run once the review has ended. */
    private final Runnable finished;

    /** The engine the review runs on. */
    private final AlphaBeta reviewEngine = engine();

    /**
     * Creates the search.
     *
     * @param review The review.
     * @param previous The search that was running when the review was asked for, which has been
     *                 asked to stop, or {@code null}.
     * @param progress The bar that shows how far the review has come.
     * @param finished Run on the event dispatch thread once the review has ended.
     */
    private ReviewSearch(final GameReview review, final EngineSearch previous,
                         final JProgressBar progress, final Runnable finished) {
      this.review = review;
      this.previous = previous;
      this.progress = progress;
      this.finished = finished;
    }

    /**
     * Waits for the search that was running to finish, then scores the positions of the game, on
     * a background thread.
     *
     * @return {@code null}.
     * @throws InterruptedException If the thread is interrupted while it waits.
     * @throws ExecutionException If the search that was running failed.
     */
    @Override
    protected Void doInBackground() throws InterruptedException, ExecutionException {
      if (this.previous != null) {
        this.previous.get();
      }
      this.review.evaluate(this.reviewEngine, REVIEW_MILLIS, scored -> publish(scored));
      return null;
    }

    /**
     * Shows how far the review has come. Runs on the event dispatch thread.
     *
     * @param scored The numbers of positions scored since this was last called, oldest first.
     */
    @Override
    protected void process(final List<Integer> scored) {
      this.progress.setValue(scored.getLast());
      this.progress.setString(scored.getLast() + " of " + this.progress.getMaximum());
    }

    /** Reports that the review has ended. Runs on the event dispatch thread. */
    @Override
    protected void done() {
      this.finished.run();
    }
  }
}
