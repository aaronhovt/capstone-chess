package engine.search;

import engine.Alliance;
import engine.board.AttackDetector;
import engine.board.Board;
import engine.board.MoveCode;
import engine.board.MoveGenerator;
import engine.piece.Piece;

import java.util.Arrays;

/**
 * The move ordering of an {@link AlphaBeta} engine's search: the order of the root moves, the
 * packed ordering keys the main search and quiescence search sort their moves by, and the
 * placement of the transposition table move ahead of the other moves.
 * <p>
 * A standard ordering key holds the index of its move in the generated move buffer in its low
 * {@link #ORDER_INDEX_BITS} bits, {@link Integer#MAX_VALUE} less the move's static exchange score
 * or quiet score in the 32 bits above them, and the move's tier above those. A capture ordering key
 * holds the index of its capture in its low {@link #CAPTURE_INDEX_BITS} bits and
 * {@link Integer#MAX_VALUE} less the capture's static exchange score above them. Ascending key
 * order is search order for both.
 *
 * @author Aaron Ho
 */
final class MoveOrdering {

  /** The number of low bits of a packed capture ordering key that hold a capture's index. */
  private static final int CAPTURE_INDEX_BITS = 30;

  /** The mask that recovers a capture's index from a packed capture ordering key. */
  private static final long CAPTURE_INDEX_MASK = (1L << CAPTURE_INDEX_BITS) - 1;

  /** The number of low bits of a packed standard ordering key that hold a move's source index. */
  private static final int ORDER_INDEX_BITS = 10;

  /** The mask that recovers a move's source index from a packed standard ordering key. */
  private static final long ORDER_INDEX_MASK = (1L << ORDER_INDEX_BITS) - 1;

  /**
   * The mask that recovers the negated score from a packed standard ordering key shifted right by
   * ORDER_INDEX_BITS.
   */
  private static final long ORDER_SCORE_MASK = (1L << 32) - 1;

  /** The bit position at which a packed standard ordering key holds its tier. */
  private static final int ORDER_TIER_SHIFT = ORDER_INDEX_BITS + 32;

  /** The bit position within a packed standard ordering key's tier that holds the capture rank. */
  private static final int ORDER_RANK_SHIFT = 2;

  /** The tier bit a packed standard ordering key sets when its quiet move is not a killer move. */
  private static final long KILLER_TIER_BIT = 2;

  /** The tier bit a packed standard ordering key sets when its quiet move is not a countermove. */
  private static final long COUNTER_TIER_BIT = 1;

  /** The tier rank of a capture whose static exchange score is not negative. */
  private static final long GOOD_CAPTURE_RANK = 0;

  /** The tier rank of a move that is not a capture. */
  private static final long QUIET_RANK = 1;

  /** The tier rank of a capture whose static exchange score is negative. */
  private static final long BAD_CAPTURE_RANK = 2;

  /**
   * The evasion targets passed for a node whose side to move is not in check, under which every
   * generated move is kept.
   */
  static final long ANY_SQUARE = -1L;

  /**
   * The number of leading moves of a main search node that are each selected from the remaining
   * ordering keys before the keys left after them are sorted.
   */
  static final int SELECTED_MOVES = 3;

  /** The history tables of the engine the ordering belongs to. */
  private final MoveHistory history;

  /** The static exchange evaluator. */
  private final StaticExchangeEvaluator seeEvaluator = StaticExchangeEvaluator.get();

  /**
   * Creates the move ordering of an engine.
   *
   * @param history The history tables of the engine, which every search thread shares.
   */
  MoveOrdering(final MoveHistory history) {
    this.history = history;
  }

  /**
   * Returns the root moves of the given position in search order: moves that give check first,
   * then castling moves, then good captures, quiet moves and bad captures in that order, then by
   * static exchange score and by history score, each highest first. Moves that compare equal keep
   * generation order.
   *
   * @param board The root position.
   * @return The packed root moves in search order.
   */
  int[] orderRootMoves(final Board board) {
    final int[] generated = new int[MoveGenerator.MAX_MOVES];
    final int count = MoveGenerator.generate(board, board.currentPlayer().getAlliance(), generated);
    final int historySide = MoveHistory.historySideOf(board);
    final boolean[] givesCheck = new boolean[count];
    final int[] exchangeScores = new int[count];
    final int[] historyScores = new int[count];
    final Integer[] order = new Integer[count];
    for (int i = 0; i < count; i++) {
      final int move = generated[i];
      givesCheck[i] = AttackDetector.givesCheck(board, move);
      exchangeScores[i] = MoveCode.isCapture(move) ? seeEvaluator.evaluate(board, move) : 0;
      historyScores[i] = history.historyOf(move, historySide);
      order[i] = i;
    }

    Arrays.sort(order, (first, second) -> {
      int comparison = Boolean.compare(givesCheck[second], givesCheck[first]);
      if (comparison == 0) {
        comparison = Boolean.compare(MoveCode.isCastle(generated[second]),
                MoveCode.isCastle(generated[first]));
      }
      if (comparison == 0) {
        comparison = Long.compare(captureRankOf(generated[first], exchangeScores[first]),
                captureRankOf(generated[second], exchangeScores[second]));
      }
      if (comparison == 0) {
        comparison = Integer.compare(exchangeScores[second], exchangeScores[first]);
      }
      if (comparison == 0) {
        comparison = Integer.compare(historyScores[second], historyScores[first]);
      }
      return comparison;
    });

    final int[] sorted = new int[count];
    for (int i = 0; i < count; i++) {
      sorted[i] = generated[order[i]];
    }
    return sorted;
  }

  /**
   * Returns the ordering rank of the given packed move, which places a good capture before a
   * quiet move and a quiet move before a bad capture.
   *
   * @param move The packed move to rank.
   * @param exchangeScore The static exchange score of the move, if it captures.
   * @return GOOD_CAPTURE_RANK, QUIET_RANK, or BAD_CAPTURE_RANK.
   */
  private static long captureRankOf(final int move, final int exchangeScore) {
    if (!MoveCode.isCapture(move)) {
      return QUIET_RANK;
    }
    return exchangeScore >= 0 ? GOOD_CAPTURE_RANK : BAD_CAPTURE_RANK;
  }

  /**
   * Writes the moves of the side to move into the given generated move buffer, in generation
   * order, and the packed standard ordering key of each to the same index of the given ordering
   * key buffer. Ascending key order is search order: good captures first, then killer moves, the
   * countermove and the other quiet moves by {@link MoveHistory#quietScoreOf quiet score}, then
   * bad captures; captures are ordered by static exchange score. Moves that compare equal keep
   * generation order. The keys are distinct, and {@link #moveIndexOf} and {@link #exchangeScoreOf}
   * read a key's move and exchange score. When the side to move is in check, only the moves that
   * {@link #answersCheck} keeps are written.
   *
   * @param board The current board position.
   * @param generated The ply's generated move buffer.
   * @param orderKeys The ply's ordering key buffer.
   * @param evasionTargets The {@link AttackDetector#evasionTargets} of the side to move when it is
   *                       in check, and {@link #ANY_SQUARE} when it is not.
   * @param firstKiller The {@link MoveCode#tableCode code} of the ply's most recent killer move,
   *                    or {@link TranspositionTable#NO_MOVE}.
   * @param secondKiller The code of the ply's other killer move, or
   *                     {@link TranspositionTable#NO_MOVE}.
   * @param previous The piece and destination of the move one ply earlier, or
   *                 {@link MoveHistory#NO_PIECE_DESTINATION}.
   * @param ownPrevious The piece and destination of the move two plies earlier, or
   *                    {@link MoveHistory#NO_PIECE_DESTINATION}.
   * @return The number of moves written.
   */
  int writeOrderKeys(final Board board, final int[] generated, final long[] orderKeys,
                     final long evasionTargets, final short firstKiller, final short secondKiller,
                     final int previous, final int ownPrevious) {
    final Alliance side = board.currentPlayer().getAlliance();
    int count = MoveGenerator.generate(board, side, generated);
    if (evasionTargets != ANY_SQUARE) {
      final long king = board.getPieces(side, Piece.PieceType.KING);
      int kept = 0;
      for (int i = 0; i < count; i++) {
        final int move = generated[i];
        if (answersCheck(move, king, evasionTargets)) {
          generated[kept++] = move;
        }
      }
      count = kept;
    }
    final int counter = history.counterMoveOf(board);
    final int historySide = MoveHistory.historySideOf(board);

    for (int i = 0; i < count; i++) {
      final int move = generated[i];
      final boolean capture = MoveCode.isCapture(move);

      final int exchangeScore = capture ? seeEvaluator.evaluate(board, move) : 0;

      final long rank = capture ? (exchangeScore >= 0 ? GOOD_CAPTURE_RANK : BAD_CAPTURE_RANK) :
              QUIET_RANK;
      long tier = rank << ORDER_RANK_SHIFT;
      if (!capture) {
        final short code = MoveCode.tableCode(move);
        tier += (code == firstKiller || code == secondKiller ? 0 : KILLER_TIER_BIT) +
                (code == counter ? 0 : COUNTER_TIER_BIT);
      }
      final long secondary = (long) Integer.MAX_VALUE - (capture ? (long) exchangeScore :
              (long) history.quietScoreOf(board, move, historySide, previous, ownPrevious));

      orderKeys[i] = (tier << ORDER_TIER_SHIFT) | (secondary << ORDER_INDEX_BITS) | i;
    }
    return count;
  }

  /**
   * Returns whether a move of a side in check can answer the check: a king move, an en passant
   * capture, or a move that lands on one of the given evasion targets. A move this rejects is
   * illegal. A move this keeps may still be illegal if it is one of those three kinds or moves a
   * pinned piece.
   *
   * @param move The packed move.
   * @param king The square of the moving side's king, as one bit per square.
   * @param evasionTargets The {@link AttackDetector#evasionTargets} of the moving side.
   * @return {@code true} if the move can answer the check.
   */
  private static boolean answersCheck(final int move, final long king,
                                      final long evasionTargets) {
    return ((king >>> MoveCode.origin(move)) & 1L) != 0L || MoveCode.isEnPassant(move)
            || ((evasionTargets >>> MoveCode.destination(move)) & 1L) != 0L;
  }

  /**
   * Writes the move with the given transposition table code into the first entry of a ply's
   * generated move buffer, and a key that refers to it into the first entry of its ordering key
   * buffer, if the side to move has that move among its pseudo-legal moves and, when that side is
   * in check, {@link #answersCheck} keeps it. Either way, other entries of the generated move
   * buffer may be overwritten.
   *
   * @param board The current board position.
   * @param moveCode The transposition table code of the move.
   * @param generated The ply's generated move buffer.
   * @param orderKeys The ply's ordering key buffer.
   * @param evasionTargets The {@link AttackDetector#evasionTargets} of the side to move when it is
   *                       in check, and {@link #ANY_SQUARE} when it is not.
   * @return {@code true} if the move was written, {@code false} if it was not.
   */
  static boolean placeTableMove(final Board board, final short moveCode, final int[] generated,
                                final long[] orderKeys, final long evasionTargets) {
    final Alliance side = board.currentPlayer().getAlliance();
    final int count = MoveGenerator.generateFrom(board, side, MoveCode.origin(moveCode),
            generated);
    final int index = indexOfMoveCode(generated, count, moveCode);
    if (index < 0) {
      return false;
    }
    if (evasionTargets != ANY_SQUARE && !answersCheck(generated[index],
            board.getPieces(side, Piece.PieceType.KING), evasionTargets)) {
      return false;
    }
    generated[0] = generated[index];
    orderKeys[0] = 0L;
    return true;
  }

  /**
   * Returns the index among the first entries of the given array of the packed move whose
   * transposition table code is the given code.
   *
   * @param moves The packed moves to search.
   * @param count The number of leading entries of moves that hold a move.
   * @param moveCode The code of the move to find.
   * @return The index of that move, or -1 if none of those moves has that code.
   */
  static int indexOfMoveCode(final int[] moves, final int count, final short moveCode) {
    for (int i = 0; i < count; i++) {
      if (MoveCode.tableCode(moves[i]) == moveCode) {
        return i;
      }
    }
    return -1;
  }

  /**
   * Returns the generation index of the move a packed standard ordering key belongs to.
   *
   * @param orderKey The packed ordering key.
   * @return The index of its move in the generated move buffer.
   */
  static int moveIndexOf(final long orderKey) {
    return (int) (orderKey & ORDER_INDEX_MASK);
  }

  /**
   * Returns the static exchange score held in a packed standard ordering key. The result is
   * meaningful only for the key of a capture.
   *
   * @param orderKey The packed ordering key of a capture.
   * @return The static exchange score of the capture.
   */
  static int exchangeScoreOf(final long orderKey) {
    return (int) ((long) Integer.MAX_VALUE - ((orderKey >>> ORDER_INDEX_BITS) & ORDER_SCORE_MASK));
  }

  /**
   * Returns the {@link SearchStatistics} cutoff class of the move a packed standard ordering key
   * belongs to.
   *
   * @param orderKey The packed ordering key of the move.
   * @param tableMove Whether the move is the transposition table move searched first.
   * @return The cutoff class.
   */
  static int cutClassOf(final long orderKey, final boolean tableMove) {
    if (tableMove) {
      return SearchStatistics.CUT_BY_TABLE_MOVE;
    }
    final long tier = orderKey >>> ORDER_TIER_SHIFT;
    final long rank = tier >>> ORDER_RANK_SHIFT;
    if (rank == GOOD_CAPTURE_RANK) {
      return SearchStatistics.CUT_BY_GOOD_CAPTURE;
    } else if (rank == BAD_CAPTURE_RANK) {
      return SearchStatistics.CUT_BY_BAD_CAPTURE;
    } else if ((tier & KILLER_TIER_BIT) == 0) {
      return SearchStatistics.CUT_BY_KILLER;
    } else if ((tier & COUNTER_TIER_BIT) == 0) {
      return SearchStatistics.CUT_BY_COUNTERMOVE;
    }
    return SearchStatistics.CUT_BY_OTHER_QUIET;
  }

  /**
   * Swaps the smallest of the keys from the given index up to the given count into the given
   * index.
   *
   * @param keys The packed ordering keys.
   * @param from The index to fill, which must be less than count.
   * @param count The number of leading entries of keys that hold a key.
   */
  static void selectSmallestKey(final long[] keys, final int from, final int count) {
    int smallest = from;
    for (int i = from + 1; i < count; i++) {
      if (keys[i] < keys[smallest]) {
        smallest = i;
      }
    }
    final long key = keys[smallest];
    keys[smallest] = keys[from];
    keys[from] = key;
  }

  /**
   * Returns the packed capture ordering key of a capture. Ascending key order places captures by
   * static exchange score, highest first, and captures with equal scores by index.
   *
   * @param exchangeScore The static exchange score of the capture.
   * @param index The index of the capture in its ply's capture buffer, less than
   *              2<sup>{@link #CAPTURE_INDEX_BITS}</sup>.
   * @return The packed capture ordering key.
   */
  static long captureKey(final int exchangeScore, final int index) {
    final long descendingSee = (long) Integer.MAX_VALUE - (long) exchangeScore;
    return (descendingSee << CAPTURE_INDEX_BITS) | index;
  }

  /**
   * Returns the index of the capture a packed capture ordering key belongs to.
   *
   * @param captureKey The packed capture ordering key.
   * @return The index of its capture in its ply's capture buffer.
   */
  static int captureIndexOf(final long captureKey) {
    return (int) (captureKey & CAPTURE_INDEX_MASK);
  }
}
