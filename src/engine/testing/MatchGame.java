package engine.testing;

import engine.board.Board;
import engine.board.Move;

import java.util.ArrayList;
import java.util.List;

/**
 * Plays one game between two engines running as separate processes, as the arbiter: it holds the
 * only board that counts, decides the outcome, and accepts a move only after resolving it against
 * its own legal moves, so an engine cannot end a game by claiming one.
 * <p>
 * Both engines are told the position as the standard starting position followed by every move
 * played so far, including the moves of the opening, rather than as a position in
 * Forsyth-Edwards Notation, so each engine has the game's repetition history.
 * <p>
 * Under a time control the arbiter keeps both clocks. The time a search takes, from sending the
 * search command to reading the move, is taken off the clock of the side that moved, and the
 * increment is added once the move is made. A side whose search takes longer than its clock held
 * loses the game on time.
 * <p>
 * A game that the engines agree is decided, or agree is level, is adjudicated rather than played
 * out, on the rules {@link Adjudicator} holds. A position that has already ended is judged on the
 * board before it is judged on the scores, so a checkmate is a checkmate rather than an
 * adjudicated win.
 * <p>
 * The arbiter judges moves with the move generation of the build it was compiled from, not that
 * of either engine; {@link PerftSuite} checks that move generation.
 *
 * @author Aaron Ho
 */
final class MatchGame {

  /** The long algebraic notation an engine reports when it has no move to make. */
  private static final String NULL_MOVE_NOTATION = "0000";

  /**
   * Private constructor to prevent instantiation of this utility class.
   *
   * @throws RuntimeException Always thrown to prevent instantiation.
   */
  private MatchGame() {
    throw new RuntimeException("Not instantiatable!");
  }

  /**
   * Plays one game between two engine processes, starting a new game on each of them first.
   *
   * @param settings The settings the game is played under.
   * @param opening The opening the game starts from, or {@code null} to start from the standard
   *                starting position.
   * @param white The engine playing White.
   * @param black The engine playing Black.
   * @param whiteLimit What stops a search by White, or {@code null} if the settings hold a time
   *     control.
   * @param blackLimit What stops a search by Black, or {@code null} if the settings hold a time
   *     control.
   * @param whiteTotals The totals the searches White carries out are folded into.
   * @param blackTotals The totals the searches Black carries out are folded into.
   * @param report The lines reporting the pair, which this method appends to when the match is
   *               verbose.
   * @return The outcome of the game, why it ended, and the moves it held.
   */
  public static Result play(final MatchSettings settings, final OpeningBook.Opening opening,
                            final EngineProcess white, final EngineProcess black,
                            final EngineProcess.Limit whiteLimit,
                            final EngineProcess.Limit blackLimit,
                            final SearchTotals whiteTotals, final SearchTotals blackTotals,
                            final List<String> report) {
    final List<String> moves = new ArrayList<>();
    final Board board = opening == null ? Board.createStandardBoard() : OpeningBook.play(opening);
    if (opening != null) {
      moves.addAll(opening.moves());
    }
    try {
      white.newGame();
      black.newGame();
      return playMoves(settings, board, moves, white, black, whiteLimit, blackLimit,
              whiteTotals, blackTotals, report);
    } catch (final EngineProcess.Fault fault) {
      return new Result(Outcome.FAILURE, fault.getMessage(), moves);
    }
  }

  /**
   * Plays moves until the game reaches a result or fails. Under a time control both clocks start
   * at the base time when this method is called.
   *
   * @param settings The settings the game is played under.
   * @param board The position the game is played on, which this method advances.
   * @param moves The moves played so far, which this method appends to.
   * @param white The engine playing White.
   * @param black The engine playing Black.
   * @param whiteLimit What stops a search by White, or {@code null} if the settings hold a time
   *     control.
   * @param blackLimit What stops a search by Black, or {@code null} if the settings hold a time
   *     control.
   * @param whiteTotals The totals the searches White carries out are folded into.
   * @param blackTotals The totals the searches Black carries out are folded into.
   * @param report The lines reporting the pair, which this method appends to when the match is
   *               verbose.
   * @return The outcome of the game, why it ended, and the moves it held.
   * @throws EngineProcess.Fault If an engine does not answer.
   */
  private static Result playMoves(final MatchSettings settings, final Board board,
                                  final List<String> moves, final EngineProcess white,
                                  final EngineProcess black,
                                  final EngineProcess.Limit whiteLimit,
                                  final EngineProcess.Limit blackLimit,
                                  final SearchTotals whiteTotals,
                                  final SearchTotals blackTotals, final List<String> report) {
    final Adjudicator adjudicator = new Adjudicator(settings.adjudicate(),
            settings.resignScore(), settings.resignPlies(), settings.drawScore(),
            settings.drawPlies(), settings.drawAfter());
    Adjudicator.Verdict verdict = Adjudicator.Verdict.NONE;
    final MatchSettings.TimeControl timeControl = settings.timeControl();
    long whiteClock = timeControl == null ? 0 : timeControl.baseMillis();
    long blackClock = whiteClock;

    while (true) {
      final Result terminal = terminalResult(board, moves);
      if (terminal != null) {
        return terminal;
      }
      if (verdict != Adjudicator.Verdict.NONE) {
        return new Result(outcomeOf(verdict), verdict.getReason(), moves, true);
      }
      if (moves.size() >= settings.plyCap()) {
        return new Result(Outcome.DRAW, "the ply cap of " + settings.plyCap() + " was reached",
                moves);
      }

      final boolean whiteToMove = board.currentPlayer().getAlliance().isWhite();
      final EngineProcess mover = whiteToMove ? white : black;
      final String moverName = "the " + mover.getName() + " engine, playing " +
              (whiteToMove ? "White" : "Black") + ",";
      mover.setPosition(moves);
      final EngineProcess.Reply reply = timeControl == null ?
              mover.go(whiteToMove ? whiteLimit : blackLimit) :
              mover.go(whiteClock, blackClock, timeControl.incrementMillis());
      if (timeControl != null) {
        final long left = (whiteToMove ? whiteClock : blackClock) - reply.elapsedMillis();
        if (left < 0) {
          return new Result(whiteToMove ? Outcome.BLACK_WINS : Outcome.WHITE_WINS,
                  moverName + " lost on time, " + -left + " ms past its clock", moves, false,
                  true);
        }
        if (whiteToMove) {
          whiteClock = left + timeControl.incrementMillis();
        } else {
          blackClock = left + timeControl.incrementMillis();
        }
      }
      if (NULL_MOVE_NOTATION.equals(reply.move())) {
        return new Result(Outcome.FAILURE, moverName + " reported no move in a position the " +
                "arbiter did not find terminal", moves);
      }
      final Move move = OpeningBook.resolve(board, reply.move());
      if (move == null) {
        return new Result(Outcome.FAILURE, moverName + " reported the illegal move " +
                reply.move(), moves);
      }
      board.makeMove(move);
      moves.add(reply.move());
      (whiteToMove ? whiteTotals : blackTotals).add(reply);
      if (settings.verbose()) {
        reportMove(report, moves.size(), whiteToMove, reply);
      }
      verdict = adjudicator.judge(reply, whiteToMove, moves.size());
    }
  }

  /**
   * Names the outcome a verdict awards.
   *
   * @param verdict What the reported scores settled.
   * @return The outcome of the game.
   * @throws IllegalArgumentException If the verdict settled nothing.
   */
  private static Outcome outcomeOf(final Adjudicator.Verdict verdict) {
    return switch (verdict) {
      case WHITE_WINS -> Outcome.WHITE_WINS;
      case BLACK_WINS -> Outcome.BLACK_WINS;
      case DRAW -> Outcome.DRAW;
      case NONE -> throw new IllegalArgumentException("A game that was not adjudicated has no " +
              "adjudicated outcome");
    };
  }

  /**
   * Returns how the game has ended in the given position, if it has. Conditions are checked in the
   * order
   * checkmate, stalemate, insufficient material, the fifty move rule, then threefold repetition,
   * so that a mate delivered on the fiftieth move is a mate.
   *
   * @param board The position to judge.
   * @param moves The moves played so far.
   * @return The result of the game, or {@code null} if the game has not ended.
   */
  private static Result terminalResult(final Board board, final List<String> moves) {
    final boolean whiteToMove = board.currentPlayer().getAlliance().isWhite();
    if (board.currentPlayer().isInCheckMate()) {
      return new Result(whiteToMove ? Outcome.BLACK_WINS : Outcome.WHITE_WINS, "checkmate", moves);
    }
    if (board.currentPlayer().isInStaleMate()) {
      return new Result(Outcome.DRAW, "stalemate", moves);
    }
    if (board.isInsufficientMaterial()) {
      return new Result(Outcome.DRAW, "insufficient material", moves);
    }
    if (board.isFiftyMoveRule()) {
      return new Result(Outcome.DRAW, "the fifty move rule", moves);
    }
    if (board.isThreefoldRepetition()) {
      return new Result(Outcome.DRAW, "threefold repetition", moves);
    }
    return null;
  }

  /**
   * Writes one move into the lines reporting its pair. The score column holds the score from
   * White's point of view, not from the point of view of the engine that reported it.
   *
   * @param report The lines reporting the pair, which this method appends to.
   * @param ply The number of the ply just played, counting the moves of the opening.
   * @param whiteMoved {@code true} if White played the move.
   * @param reply What the engine reported.
   */
  private static void reportMove(final List<String> report, final int ply,
                                 final boolean whiteMoved, final EngineProcess.Reply reply) {
    report.add(String.format("%6d  %s  %-6s  %4s  %9s  %7.2fs", ply, whiteMoved ? "W" : "B",
            reply.move(), reply.depth() == null ? "-" : String.valueOf(reply.depth()),
            scoreText(reply, whiteMoved), reply.elapsedMillis() / 1000.0));
  }

  /**
   * Names what an engine reported about the position it moved from, written from White's point
   * of view. Engines report scores from the point of view of the side to move, so a score
   * reported with a Black move is negated here.
   *
   * @param reply What the engine reported.
   * @param whiteMoved {@code true} if White played the move the score was reported with.
   * @return The distance to mate, the score in centipawns, or a dash if the engine reported
   *         neither, each from White's point of view.
   */
  private static String scoreText(final EngineProcess.Reply reply, final boolean whiteMoved) {
    if (reply.mateIn() != null) {
      return "mate " + (whiteMoved ? reply.mateIn() : -reply.mateIn());
    }
    if (reply.score() != null) {
      return "cp " + (whiteMoved ? reply.score() : -reply.score());
    }
    return "-";
  }

  /**
   * How a game ended from White's point of view.
   */
  public enum Outcome {

    /** White won. */
    WHITE_WINS,

    /** Black won. */
    BLACK_WINS,

    /** Neither side won. */
    DRAW,

    /** An engine failed, so the game has no result. */
    FAILURE
  }

  /**
   * How one game ended.
   *
   * @param outcome How the game ended from White's point of view.
   * @param reason Why the game ended.
   * @param moves The moves the game held, including the moves of the opening.
   * @param adjudicated {@code true} if the game ended on the reported scores rather than on the
   *     board.
   * @param lostOnTime {@code true} if the side that lost ran out of time on its clock.
   */
  public record Result(Outcome outcome, String reason, List<String> moves, boolean adjudicated,
                       boolean lostOnTime) {

    /**
     * Creates a result holding a copy of the moves given.
     */
    public Result {
      moves = List.copyOf(moves);
    }

    /**
     * Creates a result for a game that was not lost on time.
     *
     * @param outcome How the game ended from White's point of view.
     * @param reason Why the game ended.
     * @param moves The moves the game held, including the moves of the opening.
     * @param adjudicated {@code true} if the game ended on the reported scores rather than on the
     *     board.
     */
    public Result(final Outcome outcome, final String reason, final List<String> moves,
                  final boolean adjudicated) {
      this(outcome, reason, moves, adjudicated, false);
    }

    /**
     * Creates a result for a game that ended on the board.
     *
     * @param outcome How the game ended from White's point of view.
     * @param reason Why the game ended.
     * @param moves The moves the game held, including the moves of the opening.
     */
    public Result(final Outcome outcome, final String reason, final List<String> moves) {
      this(outcome, reason, moves, false);
    }
  }

  /**
   * The depths a set of searches by one engine reached. A search
   * reporting no depth is counted and left out of the depth, so a mean depth is a mean over the
   * searches that reported one.
   */
  public static final class SearchTotals {

    /** The searches folded in. */
    int searches;

    /** The searches folded in that reported a depth. */
    int depthSearches;

    /** The depths those searches reported, summed. */
    long depth;

    /** Creates the totals of no searches. */
    public SearchTotals() {
    }

    /**
     * Folds one search into the totals.
     *
     * @param reply What the engine reported for the search.
     */
    private void add(final EngineProcess.Reply reply) {
      this.searches++;
      if (reply.depth() != null) {
        this.depthSearches++;
        this.depth += reply.depth();
      }
    }

    /**
     * Folds another set of totals into these.
     *
     * @param other What the other searches came to.
     */
    void add(final SearchTotals other) {
      this.searches += other.searches;
      this.depthSearches += other.depthSearches;
      this.depth += other.depth;
    }

    /**
     * Returns the number of searches folded in.
     *
     * @return The searches folded in.
     */
    public int searches() {
      return this.searches;
    }

    /**
     * Returns the number of searches folded in that reported a depth.
     *
     * @return The searches folded in that reported a depth.
     */
    public int depthSearches() {
      return this.depthSearches;
    }

    /**
     * Returns the mean depth of the searches that reported one.
     *
     * @return The mean depth, or zero if no search reported a depth.
     */
    public double meanDepth() {
      return this.depthSearches == 0 ? 0 : (double) this.depth / this.depthSearches;
    }
  }
}
