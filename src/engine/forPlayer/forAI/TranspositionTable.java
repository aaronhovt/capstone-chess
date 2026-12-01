package engine.forPlayer.forAI;

import engine.forBoard.MoveCode;

/**
 * The entry type and constants of the transposition table: the node types that classify a stored
 * score as exact or as a bound, and the move code an entry holds. The table itself is kept by
 * {@link AlphaBeta}, which shares one table among its search threads.
 *
 * @author Aaron Ho
 * @author dareTo81
 */
public class TranspositionTable {

  /** Prevents instantiation. */
  private TranspositionTable() {}

  /**
   * The values of one transposition table slot, as a probe returns them: the score, the depth,
   * the node type and the best move's code. Changing an entry does not change the table.
   */
  static class Entry {

    /**
     * The score the search found for the position at {@link #depth}, from the point of view of the
     * side to move. {@link #nodeType} classifies it as exact or as a bound from that same point of
     * view.
     */
    double score;

    /** The remaining depth the position was searched to. */
    short depth;

    /** {@link #EXACT}, {@link #LOWERBOUND} or {@link #UPPERBOUND}. */
    byte nodeType;

    /**
     * The code of the best move found for this position, as given by {@link MoveCode#tableCode},
     * or {@link #NO_MOVE} if none was recorded.
     */
    short moveCode;

    /**
     * Creates an entry with a score, depth and node type of zero and no move.
     */
    Entry() {
      this.score = 0.0;
      this.depth = 0;
      this.nodeType = 0;
      this.moveCode = NO_MOVE;
    }
  }

  /** The move code of an entry that holds no best move. */
  static final short NO_MOVE = 0;

  /**
   * Returns the square a move with the given code leaves.
   *
   * @param moveCode A code returned by {@link MoveCode#tableCode}.
   * @return The move's origin square.
   */
  static int originOf(final short moveCode) {
    return moveCode >>> 9;
  }

  /**
   * Returns the square a move with the given code arrives on.
   *
   * @param moveCode A code returned by {@link MoveCode#tableCode}.
   * @return The move's destination square.
   */
  static int destinationOf(final short moveCode) {
    return (moveCode >>> 3) & 63;
  }

  /** The node type of a score that is exact. */
  public static final byte EXACT = 0;

  /** The node type of a score that is a lower bound on the position's score. */
  public static final byte LOWERBOUND = 1;

  /** The node type of a score that is an upper bound on the position's score. */
  public static final byte UPPERBOUND = 2;
}