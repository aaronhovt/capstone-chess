package engine.forPlayer.forAI;

import engine.forBoard.MoveCode;

/**
 * The TranspositionTable class provides a hash table implementation for storing previously evaluated
 * chess positions during search operations. This optimization technique allows the chess engine to
 * avoid redundant calculations by caching position evaluations along with their search depth and
 * node type information.
 * <p>
 * The transposition table uses Zobrist hashing to uniquely identify board positions and stores
 * evaluation scores with associated metadata including search depth, node type classification,
 * and age information for replacement strategies. This significantly improves search performance
 * by enabling alpha-beta pruning cutoffs and avoiding duplicate work in the search tree.
 *
 * @author Aaron Ho
 * @author dareTo81
 */
public class TranspositionTable {

  /** Private constructor to prevent instantiation. */
  private TranspositionTable() {}

  /**
   * The Entry class holds the values of one transposition table slot, as returned by a probe.
   * Each entry carries the evaluation score, search depth, node classification and best move code
   * of the slot it was read from. Changing an entry does not change the table.
   */
  static class Entry {

    /**
     * The evaluation score for the position at the specified search depth, from the point of view
     * of the side to move. The node type classifies it as a bound from that same point of view.
     */
    double score;

    /** The search depth at which this position was evaluated. */
    short depth;

    /** The node type classification indicating the nature of the stored bound. */
    byte nodeType;

    /**
     * The code of the best move found for this position, as given by {@link MoveCode#tableCode},
     * or {@link #NO_MOVE} if none was recorded.
     */
    short moveCode;

    /**
     * Constructs a new Entry with a score, depth and node type of zero and no move.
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

  /** Node type constant indicating an exact evaluation score within the alpha-beta window. */
  public static final byte EXACT = 0;

  /** Node type constant indicating a lower bound on the position evaluation. */
  public static final byte LOWERBOUND = 1;

  /** Node type constant indicating an upper bound on the position evaluation. */
  public static final byte UPPERBOUND = 2;
}