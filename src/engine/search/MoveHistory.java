package engine.search;

import engine.board.Board;
import engine.board.MoveCode;
import engine.piece.Piece;

import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * The quiet move ordering tables one search thread of an {@link AlphaBeta} engine keeps from one
 * search to the next: the history heuristic, the continuation history and the countermoves. Only
 * the thread that owns the tables reads and writes them.
 *
 * @author Aaron Ho
 */
final class MoveHistory {

  /**
   * The bound on the magnitude of a history or continuation history score, which
   * {@link #historyAfter} keeps every score within. This bound times the sum of the three quiet
   * score weights, in sixteenths, must fit in the 32 bits a packed ordering key holds a quiet score
   * in.
   */
  private static final int HISTORY_MAX = Tunable.intValue("HISTORY_MAX", 974);

  /** The number of parts a coefficient or weight given in sixteenths divides one unit into. */
  private static final int HISTORY_COEFFICIENT_UNITS = 16;

  /** The coefficient of the square of the depth in a history bonus, in sixteenths. */
  private static final int HISTORY_BONUS_QUADRATIC =
          Tunable.intValue("HISTORY_BONUS_QUADRATIC", 16);

  /** The coefficient of the depth in a history bonus, in sixteenths. */
  private static final int HISTORY_BONUS_LINEAR = Tunable.intValue("HISTORY_BONUS_LINEAR", 0);

  /** The largest history bonus. */
  private static final int HISTORY_BONUS_MAX = Tunable.intValue("HISTORY_BONUS_MAX", 974);

  /** The coefficient of the square of the depth in a history malus, in sixteenths. */
  private static final int HISTORY_MALUS_QUADRATIC =
          Tunable.intValue("HISTORY_MALUS_QUADRATIC", 16);

  /** The coefficient of the depth in a history malus, in sixteenths. */
  private static final int HISTORY_MALUS_LINEAR = Tunable.intValue("HISTORY_MALUS_LINEAR", 0);

  /** The largest history malus. */
  private static final int HISTORY_MALUS_MAX = Tunable.intValue("HISTORY_MALUS_MAX", 974);

  /** The weight of a move's history score in its quiet score, in sixteenths. */
  private static final int QUIET_HISTORY_WEIGHT = Tunable.intValue("QUIET_HISTORY_WEIGHT", 16);

  /**
   * The weight of a move's continuation history score after the move one ply earlier in its quiet
   * score, in sixteenths.
   */
  private static final int QUIET_PREVIOUS_WEIGHT = Tunable.intValue("QUIET_PREVIOUS_WEIGHT", 16);

  /**
   * The weight of a move's continuation history score after the move two plies earlier in its
   * quiet score, in sixteenths.
   */
  private static final int QUIET_OWN_PREVIOUS_WEIGHT =
          Tunable.intValue("QUIET_OWN_PREVIOUS_WEIGHT", 16);

  /**
   * The part of every history and continuation history score kept when the tables are aged, in
   * sixteenths.
   */
  private static final int HISTORY_AGING_KEPT = Tunable.intValue("HISTORY_AGING_KEPT", 8);

  /**
   * The number of {@link #pieceDestinationOf piece and destination} indices: one for each colour,
   * piece type and destination square.
   */
  private static final int PIECE_DESTINATIONS = 2 * 6 * 64;

  /** The piece and destination entry of a ply that made a null move. */
  static final int NO_PIECE_DESTINATION = -1;

  /**
   * The history heuristic scores of moves, indexed by the side that plays the move, its origin
   * square, and its destination square. Every score stays within HISTORY_MAX of zero.
   */
  private final int[][][] historyHeuristic = new int[2][64][64];

  /**
   * The continuation history scores of moves, indexed by the piece and destination of an earlier
   * move on the search path times {@link #PIECE_DESTINATIONS}, plus the piece and destination of
   * the move being scored. The opponent move one ply earlier and the side to move's own move two
   * plies earlier are both looked up in this one table. Every score stays within HISTORY_MAX of
   * zero.
   */
  private final short[] continuationHistory = new short[PIECE_DESTINATIONS * PIECE_DESTINATIONS];

  /**
   * The countermove of each opponent move, at index origin * 64 + destination of that move: the
   * {@link MoveCode#tableCode code} of the last quiet move that failed high in reply to it, or
   * {@link TranspositionTable#NO_MOVE} if none is recorded.
   */
  private final AtomicIntegerArray counterMoves = new AtomicIntegerArray(64 * 64);

  /** Creates tables with every score zero and no countermove recorded. */
  MoveHistory() {
  }

  /**
   * Returns the code of the countermove recorded against the move that produced the given
   * position.
   *
   * @param board The position being searched.
   * @return The {@link MoveCode#tableCode code} of the recorded countermove, or
   *         {@link TranspositionTable#NO_MOVE}, which is the code of no move, if none is
   *         recorded.
   */
  int counterMoveOf(final Board board) {
    final int lastMove = board.getTransitionCode();
    if (lastMove == MoveCode.NONE) {
      return TranspositionTable.NO_MOVE;
    }
    return counterMoves.get(MoveCode.origin(lastMove) * 64 + MoveCode.destination(lastMove));
  }

  /**
   * Returns the history heuristic score recorded for the given packed move.
   *
   * @param move The move to score.
   * @param historySide The index of the side that plays the move within the history table.
   * @return The recorded history score.
   */
  int historyOf(final int move, final int historySide) {
    return historyHeuristic[historySide][MoveCode.origin(move)][MoveCode.destination(move)];
  }

  /**
   * Returns the {@link #quietScore quiet score} of a quiet move.
   *
   * @param board The position the move is played from.
   * @param move The packed quiet move to score.
   * @param historySide The index of the side that plays the move within the history table.
   * @param previous The piece and destination of the move one ply earlier, or
   *                 {@link #NO_PIECE_DESTINATION}.
   * @param ownPrevious The piece and destination of the move two plies earlier, or
   *                    {@link #NO_PIECE_DESTINATION}.
   * @return The score.
   */
  int quietScoreOf(final Board board, final int move, final int historySide,
                   final int previous, final int ownPrevious) {
    return quietScore(move, historySide, pieceDestinationOf(board, move), previous, ownPrevious);
  }

  /**
   * Returns the quiet score of a quiet move, which orders it and can lessen its late move
   * reduction: its history heuristic score and its continuation history scores after the two
   * earlier moves given, each times its weight in sixteenths, summed and divided by sixteen,
   * rounded toward zero.
   *
   * @param move The packed quiet move to score.
   * @param historySide The index of the side that plays the move within the history table.
   * @param movedPiece The {@link #pieceDestinationOf piece and destination} of the move.
   * @param previous The piece and destination of the move one ply earlier, or
   *                 {@link #NO_PIECE_DESTINATION}.
   * @param ownPrevious The piece and destination of the move two plies earlier, or
   *                    {@link #NO_PIECE_DESTINATION}.
   * @return The score.
   */
  int quietScore(final int move, final int historySide, final int movedPiece,
                 final int previous, final int ownPrevious) {
    return (QUIET_HISTORY_WEIGHT * historyOf(move, historySide)
            + QUIET_PREVIOUS_WEIGHT * continuationOf(previous, movedPiece)
            + QUIET_OWN_PREVIOUS_WEIGHT * continuationOf(ownPrevious, movedPiece))
            / HISTORY_COEFFICIENT_UNITS;
  }

  /**
   * Returns the continuation history score of a move after an earlier move.
   *
   * @param earlier The piece and destination of the earlier move, or
   *                {@link #NO_PIECE_DESTINATION}, for which the score is zero.
   * @param movedPiece The piece and destination of the move scored.
   * @return The recorded score.
   */
  int continuationOf(final int earlier, final int movedPiece) {
    return earlier == NO_PIECE_DESTINATION ? 0 :
            continuationHistory[earlier * PIECE_DESTINATIONS + movedPiece];
  }

  /**
   * Records a packed quiet move as a countermove response to the last opponent move for move
   * ordering. A capture is not recorded.
   *
   * @param board The current board position.
   * @param move The packed move to record as a countermove.
   */
  void recordCounterMove(final Board board, final int move) {
    if (MoveCode.isCapture(move)) {
      return;
    }
    final int lastMove = board.getTransitionCode();
    if (lastMove != MoveCode.NONE) {
      counterMoves.set(MoveCode.origin(lastMove) * 64 + MoveCode.destination(lastMove),
              MoveCode.tableCode(move));
    }
  }

  /**
   * Returns the amount a move that proved good at the given depth raises its history scores by:
   * {@link #HISTORY_BONUS_QUADRATIC} times the square of the depth plus
   * {@link #HISTORY_BONUS_LINEAR} times the depth, in sixteenths, truncated, kept from zero to
   * {@link #HISTORY_BONUS_MAX}.
   *
   * @param depth The depth at which the move was found to be good.
   * @return The bonus, from zero to {@link #HISTORY_BONUS_MAX}.
   */
  static int historyBonus(final int depth) {
    return scaledByDepth(depth, HISTORY_BONUS_QUADRATIC, HISTORY_BONUS_LINEAR, HISTORY_BONUS_MAX);
  }

  /**
   * Returns the amount a quiet move searched before a later quiet move failed high at the given
   * depth lowers its history scores by: {@link #HISTORY_MALUS_QUADRATIC} times the square of the
   * depth plus {@link #HISTORY_MALUS_LINEAR} times the depth, in sixteenths, truncated, kept from
   * zero to {@link #HISTORY_MALUS_MAX}.
   *
   * @param depth The depth at which the move was searched.
   * @return The malus, from zero to {@link #HISTORY_MALUS_MAX}.
   */
  static int historyMalus(final int depth) {
    return scaledByDepth(depth, HISTORY_MALUS_QUADRATIC, HISTORY_MALUS_LINEAR, HISTORY_MALUS_MAX);
  }

  /**
   * Returns quadratic times the square of the depth plus linear times the depth, divided by
   * {@link #HISTORY_COEFFICIENT_UNITS} with truncation, kept from zero to the given largest value.
   *
   * @param depth The depth.
   * @param quadratic The coefficient of the square of the depth, in sixteenths.
   * @param linear The coefficient of the depth, in sixteenths.
   * @param largest The largest value returned.
   * @return The amount.
   */
  private static int scaledByDepth(final int depth, final int quadratic, final int linear,
                                   final int largest) {
    final int amount = (quadratic * depth * depth + linear * depth) / HISTORY_COEFFICIENT_UNITS;
    return Math.max(0, Math.min(amount, largest));
  }

  /**
   * Raises the history heuristic score of a move by the {@link #historyBonus} of the given depth,
   * as {@link #addHistory} adds.
   *
   * @param board The position the move is played from, whose side to move plays it.
   * @param move The packed move to record in the history heuristic.
   * @param depth The depth at which this move was found to be good.
   */
  void recordHistory(final Board board, final int move, final int depth) {
    addHistory(historySideOf(board), MoveCode.origin(move), MoveCode.destination(move),
            historyBonus(depth));
  }

  /**
   * Lowers by the {@link #historyMalus} of the given depth the history heuristic score, and the
   * continuation history scores after each of the two earlier moves given, of each of the given
   * quiet moves, which were searched at a node before a later quiet move failed high there.
   *
   * @param board The position the moves are played from, whose side to move plays them.
   * @param quiets The {@link MoveCode#tableCode codes} of the quiet moves searched at the
   *               node before the move that cut it off.
   * @param count The number of leading entries of quiets that hold such a move.
   * @param depth The depth at which those moves were searched.
   * @param previous The piece and destination of the move one ply before the node, or
   *                 {@link #NO_PIECE_DESTINATION}.
   * @param ownPrevious The piece and destination of the move two plies before the node, or
   *                    {@link #NO_PIECE_DESTINATION}.
   */
  void penalizeSearchedQuiets(final Board board, final short[] quiets, final int count,
                              final int depth, final int previous, final int ownPrevious) {
    final int malus = -historyMalus(depth);
    final int historySide = historySideOf(board);
    for (int i = 0; i < count; i++) {
      final int origin = TranspositionTable.originOf(quiets[i]);
      final int destination = TranspositionTable.destinationOf(quiets[i]);
      addHistory(historySide, origin, destination, malus);
      addContinuations(previous, ownPrevious, pieceDestinationOf(board, origin, destination),
              malus);
    }
  }

  /**
   * Adds the given amount to the continuation history scores of a move after each of the two
   * earlier moves given that is not {@link #NO_PIECE_DESTINATION}, in the way
   * {@link #addHistory} adds to a history heuristic score.
   *
   * @param previous The piece and destination of the move one ply earlier, or
   *                 {@link #NO_PIECE_DESTINATION}.
   * @param ownPrevious The piece and destination of the move two plies earlier, or
   *                    {@link #NO_PIECE_DESTINATION}.
   * @param movedPiece The piece and destination of the move credited or penalized.
   * @param bonus The amount to add, negative to penalize the move.
   */
  void addContinuations(final int previous, final int ownPrevious, final int movedPiece,
                        final int bonus) {
    if (previous != NO_PIECE_DESTINATION) {
      final int index = previous * PIECE_DESTINATIONS + movedPiece;
      continuationHistory[index] = (short) historyAfter(continuationHistory[index], bonus);
    }
    if (ownPrevious != NO_PIECE_DESTINATION) {
      final int index = ownPrevious * PIECE_DESTINATIONS + movedPiece;
      continuationHistory[index] = (short) historyAfter(continuationHistory[index], bonus);
    }
  }

  /**
   * Multiplies every score in the history heuristic and continuation history tables by
   * {@link #HISTORY_AGING_KEPT} sixteenths, rounded toward zero. Called by the thread that owns
   * the tables, before it starts a search.
   */
  void age() {
    for (final int[][] origins : historyHeuristic) {
      for (final int[] destinations : origins) {
        for (int destination = 0; destination < destinations.length; destination++) {
          destinations[destination] =
                  destinations[destination] * HISTORY_AGING_KEPT / HISTORY_COEFFICIENT_UNITS;
        }
      }
    }
    for (int index = 0; index < continuationHistory.length; index++) {
      continuationHistory[index] = (short)
              (continuationHistory[index] * HISTORY_AGING_KEPT / HISTORY_COEFFICIENT_UNITS);
    }
  }

  /**
   * Returns the index within the history heuristic table of the side to move in the given
   * position. A caller recording a move must hand this the position the move is played from, not
   * the position it leads to.
   *
   * @param board The position whose side to move is being indexed.
   * @return Zero if White is to move, one if Black is to move.
   */
  static int historySideOf(final Board board) {
    return board.currentPlayer().getAlliance().isWhite() ? 0 : 1;
  }

  /**
   * Returns the continuation history index of a move: its moving piece's colour and type, and the
   * square it arrives on.
   *
   * @param board The position the move is played from, which must hold a piece on the move's
   *              origin.
   * @param move The packed move.
   * @return The index, from 0 to {@link #PIECE_DESTINATIONS} - 1.
   */
  static int pieceDestinationOf(final Board board, final int move) {
    return pieceDestinationOf(board, MoveCode.origin(move), MoveCode.destination(move));
  }

  /**
   * Returns the continuation history index of a move between the given squares: its moving
   * piece's colour and type, and the square it arrives on.
   *
   * @param board The position the move is played from, which must hold a piece on the origin.
   * @param origin The square the move leaves.
   * @param destination The square the move arrives on.
   * @return The index, from 0 to {@link #PIECE_DESTINATIONS} - 1.
   */
  static int pieceDestinationOf(final Board board, final int origin, final int destination) {
    final Piece piece = board.getPiece(origin);
    final int colourOffset = piece.getPieceAllegiance().isWhite() ? 0 : 6;
    return (colourOffset + piece.getPieceType().ordinal()) * 64 + destination;
  }

  /**
   * Adds the given amount to the history heuristic score of a move between the given squares,
   * less that amount's share of the distance the entry has already travelled toward the bound it
   * is moving toward, so an entry near the bound barely moves further. The amount is clamped to
   * HISTORY_MAX first, which holds an entry within HISTORY_MAX of zero.
   *
   * @param historySide The index of the side that plays the move within the history table.
   * @param origin The square the move leaves.
   * @param destination The square the move arrives on.
   * @param bonus The amount to add, negative to penalize the move.
   */
  private void addHistory(final int historySide, final int origin, final int destination,
                          final int bonus) {
    final int[] destinations = historyHeuristic[historySide][origin];
    destinations[destination] = historyAfter(destinations[destination], bonus);
  }

  /**
   * Returns a history score after the given amount is added to it in the way {@link #addHistory}
   * describes.
   *
   * @param score The score, within HISTORY_MAX of zero.
   * @param bonus The amount to add, negative to penalize the move.
   * @return The new score, within HISTORY_MAX of zero.
   */
  private static int historyAfter(final int score, final int bonus) {
    final int change = Math.max(-HISTORY_MAX, Math.min(bonus, HISTORY_MAX));
    return score + change - score * Math.abs(change) / HISTORY_MAX;
  }
}
