package engine.search;

import engine.board.Board;
import engine.board.MoveCode;
import engine.piece.Piece;

import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * The quiet move ordering tables an {@link AlphaBeta} engine keeps from one search to the next:
 * the history heuristic, the continuation history and the countermoves. Every search thread of
 * the engine reads and writes the same tables without locking.
 *
 * @author Aaron Ho
 */
final class MoveHistory {

  /**
   * The bound on the magnitude of a history or continuation history score, which
   * {@link #historyAfter} keeps every score within. Three times this bound must fit in the 32 bits
   * a packed ordering key holds a quiet score in.
   */
  private static final int HISTORY_MAX = Tunable.intValue("HISTORY_MAX", 974);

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
   * Returns the ordering score of a quiet move: its history heuristic score plus its continuation
   * history scores after the two earlier moves given.
   *
   * @param board The position the move is played from.
   * @param move The packed quiet move to score.
   * @param historySide The index of the side that plays the move within the history table.
   * @param previous The piece and destination of the move one ply earlier, or
   *                 {@link #NO_PIECE_DESTINATION}.
   * @param ownPrevious The piece and destination of the move two plies earlier, or
   *                    {@link #NO_PIECE_DESTINATION}.
   * @return The score, within three times HISTORY_MAX of zero.
   */
  int quietScoreOf(final Board board, final int move, final int historySide,
                   final int previous, final int ownPrevious) {
    final int movedPiece = pieceDestinationOf(board, move);
    return historyOf(move, historySide) + continuationOf(previous, movedPiece) +
            continuationOf(ownPrevious, movedPiece);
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
   * Raises the history heuristic score of a move by the square of the given depth, as
   * {@link #addHistory} adds.
   *
   * @param board The position the move is played from, whose side to move plays it.
   * @param move The packed move to record in the history heuristic.
   * @param depth The depth at which this move was found to be good.
   */
  void recordHistory(final Board board, final int move, final int depth) {
    addHistory(historySideOf(board), MoveCode.origin(move), MoveCode.destination(move),
            depth * depth);
  }

  /**
   * Lowers by the square of the given depth the history heuristic score, and the continuation
   * history scores after each of the two earlier moves given, of each of the given quiet moves,
   * which were searched at a node before a later quiet move failed high there.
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
    final int malus = -depth * depth;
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
   * Halves every score in the history heuristic and continuation history tables toward zero.
   * The caller must not let any search thread use the tables while they are halved.
   */
  void halve() {
    for (final int[][] origins : historyHeuristic) {
      for (final int[] destinations : origins) {
        for (int destination = 0; destination < destinations.length; destination++) {
          destinations[destination] /= 2;
        }
      }
    }
    for (int index = 0; index < continuationHistory.length; index++) {
      continuationHistory[index] /= 2;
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
