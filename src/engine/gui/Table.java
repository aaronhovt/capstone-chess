package engine.gui;

import engine.Alliance;
import engine.board.Board;
import engine.board.BoardUtils;
import engine.board.FenParser;
import engine.board.Move;
import engine.board.MoveCode;
import engine.piece.Piece;
import engine.player.Player;
import engine.search.AlphaBeta;
import engine.search.TimeAllocation;

import javax.swing.JCheckBoxMenuItem;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * The game window: the board with its evaluation bar, the move list, the engine panel, and the
 * Options and View menus. A
 * human plays a side by clicking squares, and the computer plays the sides the Setup Game dialog
 * gives it, searching on a background thread under the time control that dialog sets. Under a
 * game clock both sides' clocks are shown above the move list, and a side whose clock runs out
 * loses. Options, Move now, or the space bar while the computer is searching, makes it play the
 * best move it has found so far. Everything else runs on the event dispatch thread.
 *
 * @author Aaron Ho
 * @author dareTo81
 */
public final class Table {

  /** The depth a search for a time per move is limited to, as UCI limits a search by time. */
  private static final int TIME_LIMITED_DEPTH = 64;

  /** The milliseconds of its remaining clock the computer never plans to spend on a move. */
  private static final long MOVE_OVERHEAD_MILLIS = 50;

  /** The milliseconds between updates of the clocks shown while a clock runs. */
  private static final int CLOCK_TICK_MILLIS = 100;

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

  /** The moves played since the game or the loaded position began. */
  private final MoveLog moveLog = new MoveLog();

  /** The position being played. */
  private Board board = Board.createStandardBoard();

  /** The clocks of the game under a game clock, or {@code null} under any other time control. */
  private GameClock clock;

  /** The square of the piece the human has selected, or -1. */
  private int selectedSquare = -1;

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
    this.historyPanel = new GameHistoryPanel();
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
            event -> isMoveNowKey(event, frame));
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
    options.add(menuItem("Setup Game", KeyEvent.VK_S, this::changeSetup));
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
    if (!this.setup.isAIPlayer(this.board.currentPlayer())) {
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
    this.clockPanel.setVisible(this.clock != null);
  }

  /**
   * Starts the clock of the side to move if the game goes on, or stops both clocks if it has
   * ended, and runs the clock timer only while a clock runs. Does nothing but stop the timer when
   * there is no game clock.
   *
   * @param gameGoesOn Whether the game goes on.
   */
  private void runClock(final boolean gameGoesOn) {
    if (this.clock == null) {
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
   * @return {@code true} if there is a game clock and the side to move has no time left.
   */
  private boolean isOutOfTime() {
    return this.clock != null &&
            this.clock.remainingMillis(this.board.currentPlayer().getAlliance()) <= 0;
  }

  /**
   * Returns whether a key event is a press, release or typing of the space bar, with no modifier,
   * in the game window while a search is running, and if it is a press, makes the computer move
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
    final Component source = event.getComponent();
    if (!space || event.getModifiersEx() != 0 || this.activeSearch == null || source == null ||
            source != frame && SwingUtilities.getWindowAncestor(source) != frame) {
      return false;
    }
    if (event.getID() == KeyEvent.KEY_PRESSED) {
      moveNow();
    }
    return true;
  }

  /**
   * Makes the computer play the best move it has found so far, if it is searching. A search that
   * has not finished its first iteration plays its move once that iteration finishes.
   */
  private void moveNow() {
    stopSearch();
  }

  /** Asks the running search, if there is one, to stop. */
  private void stopSearch() {
    if (this.activeSearch != null) {
      this.engine.requestStop();
    }
  }

  /**
   * Hides the promotion choice if it is shown, brings every panel up to date with the position,
   * runs the clock of the side to move if the game goes on and stops the clocks if it has ended,
   * and moves the game on: reports the end of the game if it has ended, or starts a search if the
   * computer is to move. While a search is still running, the game is moved on only once that
   * search finishes, so one search runs at a time. Starting a search prints a line to
   * {@link System#out}.
   */
  private void afterPositionChange() {
    this.boardView.cancelPromotionChoice();
    this.historyPanel.redo(this.board, this.moveLog);
    redrawBoard();
    final Player toMove = this.board.currentPlayer();
    final String ending = endOfGameMessage(toMove);
    runClock(ending == null);
    if (this.activeSearch != null) {
      this.restartEngineAfterSearch = true;
      return;
    }
    if (ending != null) {
      JOptionPane.showMessageDialog(this.boardView, ending, "Game Over",
              JOptionPane.INFORMATION_MESSAGE);
    } else if (this.setup.isAIPlayer(toMove)) {
      System.out.println(toMove + " is thinking....");
      this.activeSearch = new EngineSearch();
      setMoveNowEnabled(true);
      this.activeSearch.execute();
    }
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
   * Shows the position on the board view, with the selected piece and the last move played
   * marked.
   */
  private void redrawBoard() {
    final Move lastMove = this.moveLog.size() == 0 ? null : this.moveLog.getMoves().getLast();
    this.boardView.drawBoard(this.board, this.selectedSquare, lastMove);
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
      final Move move = Move.find(position, MoveCode.origin(code), MoveCode.destination(code),
              MoveCode.promotionType(code));
      if (move == Move.nullMove() || move.getMovedPiece().getPieceAllegiance() != side ||
              !position.isLegal(move)) {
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
   * Replaces the game with one starting from the given position, with no moves played.
   *
   * @param position The position to start from.
   */
  private void startFrom(final Board position) {
    this.board = position;
    this.moveLog.clear();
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
   * Takes back moves to the last position a human is to move from, or one move when the computer
   * plays both sides, and puts the clocks back to the times they held at that position.
   */
  private void undoLastMove() {
    if (this.moveLog.size() == 0) {
      return;
    }
    final boolean computerPlaysBoth = this.setup.isAIPlayer(this.board.whitePlayer()) &&
            this.setup.isAIPlayer(this.board.blackPlayer());
    takeBackOneMove();
    while (!computerPlaysBoth && this.moveLog.size() > 0 &&
            this.setup.isAIPlayer(this.board.currentPlayer())) {
      takeBackOneMove();
    }
    if (this.clock != null) {
      this.clock.takeBackTo(this.moveLog.size());
    }
    positionReplaced();
  }

  /** Takes the last move off the board and the move log together. */
  private void takeBackOneMove() {
    this.moveLog.removeLast();
    this.board.unmakeMove();
  }

  /**
   * Returns whether a human is to move in a game that has not ended.
   *
   * @return {@code true} if the human to move may play a move now.
   */
  private boolean isHumanTurn() {
    return !this.setup.isAIPlayer(this.board.currentPlayer()) && !isOutOfTime() &&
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
   * Plays a legal move of the side to move, records it and moves the game on. Under a game clock
   * the move is first recorded on the clock; if the side to move has run out of time the move is
   * not played, and moving the game on reports the loss on time.
   *
   * @param move The move.
   */
  private void play(final Move move) {
    if (this.clock != null && !this.clock.moveMade(this.board.currentPlayer().getAlliance())) {
      afterPositionChange();
      return;
    }
    final String notation = move.toNotation(this.board);
    this.board.makeMove(move);
    this.moveLog.add(move, notation);
    afterPositionChange();
  }

  /**
   * A search for the computer's move, run on a background thread against a private copy of the
   * position. Each finished iteration of its first line is shown on the engine panel and the
   * evaluation bar. The move it finds is played when it finishes, unless the game has moved on in
   * the meantime or a human now plays the side to move.
   */
  private final class EngineSearch extends SwingWorker<Move, AlphaBeta.Iteration> {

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
     * from the game and the Setup Game dialog, and withdraws any stop requested of the engine
     * before, and makes this search the receiver of the engine's iterations. Under a game clock
     * the search's two time limits are those
     * {@link TimeAllocation} gives for the time left on the computer's clock now, holding back
     * {@link #MOVE_OVERHEAD_MILLIS}.
     */
    private EngineSearch() {
      this.gameBoard = Table.this.board;
      this.plyCountAtStart = this.gameBoard.getPlyCount();
      this.zobristHashAtStart = this.gameBoard.getZobristHash();
      this.searchBoard = this.gameBoard.copy();
      final GameClock gameClock = Table.this.clock;
      final GameSetup choices = Table.this.setup;
      if (gameClock != null) {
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
     * Shows the last of the given iterations that reports the first line on the engine panel and
     * the evaluation bar, with its score turned to White's point of view, unless the game has
     * moved on from the position this search was run against. Runs on the event dispatch thread.
     *
     * @param iterations The iterations passed since this was last called, oldest first.
     */
    @Override
    protected void process(final List<AlphaBeta.Iteration> iterations) {
      if (positionHasMovedOn(Table.this.board)) {
        return;
      }
      AlphaBeta.Iteration latest = null;
      for (final AlphaBeta.Iteration iteration : iterations) {
        if (iteration.line() == 1) {
          latest = iteration;
        }
      }
      if (latest == null) {
        return;
      }
      final int whiteScore = Table.this.board.currentPlayer().getAlliance().isWhite() ?
              latest.score() : -latest.score();
      Table.this.enginePanel.showIteration(latest.depth(), whiteScore, latest.nodes(),
              latest.millis(), lineText(Table.this.board.copy(), latest.principalVariation()));
      Table.this.boardView.showEvaluation(EnginePanel.whiteShare(whiteScore));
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
     * Plays the move the search found, as {@link #play} does, unless the position the search was
     * run against has since changed, a human now plays the side to move or the search found no
     * move, any of which it reports on {@link System#out}. Runs on the event dispatch thread.
     */
    @Override
    protected void done() {
      Table.this.activeSearch = null;
      setMoveNowEnabled(false);
      try {
        final Move bestMove = get();
        assert this.searchBoard.getZobristHash() == this.zobristHashAtStart :
            "The search left its own board somewhere other than the position it was handed.";
        if (positionHasMovedOn(Table.this.board)) {
          System.out.println("Discarding the computer's move: the position changed while it " +
                  "was thinking.");
          return;
        }
        if (!Table.this.setup.isAIPlayer(Table.this.board.currentPlayer())) {
          System.out.println("Discarding the computer's move: a human now plays that side.");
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

  /** The moves of the game in the order they were played, each with its algebraic notation. */
  public static final class MoveLog {

    /** The moves. */
    private final List<Move> moves = new ArrayList<>();

    /**
     * The notation of each move, rendered against the position it was played from, at the same
     * index as the move.
     */
    private final List<String> notations = new ArrayList<>();

    /** Creates an empty log. */
    MoveLog() {
    }

    /**
     * Returns the moves, in the order they were played. The list belongs to this log.
     *
     * @return The moves.
     */
    public List<Move> getMoves() {
      return this.moves;
    }

    /**
     * Returns the notation of the move at the given index.
     *
     * @param index The index of the move.
     * @return The move's notation.
     */
    public String getNotation(final int index) {
      return this.notations.get(index);
    }

    /**
     * Returns the number of moves.
     *
     * @return The number of moves.
     */
    public int size() {
      return this.moves.size();
    }

    /**
     * Appends a move and its notation.
     *
     * @param move The move.
     * @param notation Its notation, rendered against the position it was played from.
     */
    void add(final Move move, final String notation) {
      this.moves.add(move);
      this.notations.add(notation);
    }

    /** Removes the last move. */
    void removeLast() {
      this.moves.removeLast();
      this.notations.removeLast();
    }

    /** Removes every move. */
    void clear() {
      this.moves.clear();
      this.notations.clear();
    }
  }
}