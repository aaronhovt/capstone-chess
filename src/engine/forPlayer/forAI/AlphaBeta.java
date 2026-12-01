package engine.forPlayer.forAI;

import engine.Alliance;
import engine.forBoard.AttackDetector;
import engine.forBoard.Board;
import engine.forBoard.Move;
import engine.forBoard.MoveCode;
import engine.forBoard.MoveGenerator;
import engine.forPiece.Piece;
import engine.forPlayer.Player;

import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.function.Consumer;


/**
 * The AlphaBeta class implements a chess engine using the alpha-beta search algorithm
 * with Lazy SMP parallel search optimization. This implementation employs advanced chess
 * engine techniques including iterative deepening, aspiration windows, transposition tables,
 * quiescence search, null move pruning, late move reductions, and various move ordering
 * heuristics to achieve high-performance chess move selection.
 * <p>
 * The engine searches on several threads at once. Every thread runs its own iterative deepening
 * over a private copy of the position and shares nothing but the transposition table, so a helper
 * thread contributes by filling that table rather than by returning a move. It incorporates modern
 * pruning techniques and evaluation caching to reduce the search space and improve performance.
 *
 * @author Aaron Ho
 */
public class AlphaBeta implements MoveStrategy {

  /**
   * The squares of one colour, a8 among them, as one bit per tile. Two bishops stand on squares of
   * the same colour when both or neither are in it.
   */
  private static final long A8_COLOURED_SQUARES = 0xAA55AA55AA55AA55L;

  /** The score of a position won against a bare king, before material and king placement. */
  private static final double BARE_KING_WIN = 3000;

  /** The score per step the bare king stands from the centre, or towards the mating corner. */
  private static final int MOP_UP_EDGE_WEIGHT = 20;

  /** The score per step the two kings stand closer than the greatest distance of seven. */
  private static final int MOP_UP_KING_WEIGHT = 10;

  /** The material the stronger side's pieces count for against a bare king, by piece type. */
  private static final int[] MOP_UP_PIECE_VALUES = {100, 320, 330, 500, 900, 0};

  /** The squares of a corner of each colour: a8 and h1, then h8 and a1. */
  private static final int[][] CORNERS_BY_COLOUR = {{0, 63}, {7, 56}};

  /** The depth used by {@link #execute(Board)} when a caller supplies no depth of its own. */
  private final int maxDepth;

  /** The count of boards evaluated during the search process. */
  private final AtomicLong boardsEvaluated = new AtomicLong(0);

  /**
   * The evaluation cache hits of the finished main search and helper iterations of the current
   * search.
   */
  private final AtomicLong cacheHits = new AtomicLong(0);

  /**
   * The evaluation cache misses of the finished main search and helper iterations of the current
   * search.
   */
  private final AtomicLong cacheMisses = new AtomicLong(0);

  /**
   * The receiver of the report line printed after each completed iteration of the main search.
   * It is called on the thread running {@link #execute}.
   */
  private volatile Consumer<String> reportListener = report -> { };

  /** The root score of the most recent search, from White's point of view. */
  private volatile double lastScore;

  /** The depth of the deepest iteration the most recent search finished. */
  private volatile int lastDepth;

  /**
   * The search state of each thread that searches for this engine. A thread's state is created on
   * its first search and kept for the life of the engine.
   */
  private final ThreadLocal<ThreadState> threadStates = ThreadLocal.withInitial(ThreadState::new);

  /** The number of search threads, including the thread that calls the search. */
  private final int threadCount;

  /** Flag indicating whether the search should be stopped. */
  private volatile boolean searchStopped;

  /** Thread pool holding this engine's helper search threads. */
  private final ExecutorService searchThreadPool;

  /** Thread-safe transposition table for storing previously evaluated positions. */
  private final LocklessTranspositionTable transpositionTable;

  /** Cache of board evaluations belonging to this engine, kept from one search to the next. */
  private final EvaluationCache evaluationCache = new EvaluationCache();

  /**
   * History heuristic table for move ordering, indexed by the side that plays the move, its
   * origin square, and its destination square. The two sides are kept apart because a pair of
   * squares that both sides can traverse would otherwise mix their cutoff evidence into one score.
   */
  private final int[][][] historyHeuristic = new int[2][64][64];

  /**
   * The bound on the magnitude of a history heuristic score. An entry approaches this value, and
   * its negation, without passing either, because each update moves the entry by an amount scaled
   * down by how little headroom it has left in the direction it is moving. The bound sits within
   * reach of what a single search accumulates, which is what makes that scaling take effect. It
   * also keeps the score a packed ordering key subtracts from Integer.MAX_VALUE inside the 32 bits
   * that key reserves for it.
   */
  private static final int HISTORY_MAX = Tunable.intValue("HISTORY_MAX", 974);

  /**
   * The number of {@link #pieceDestinationOf piece and destination} indices: one for each colour,
   * piece type and destination square.
   */
  private static final int PIECE_DESTINATIONS = 2 * 6 * 64;

  /** The piece and destination entry of a ply that made a null move. */
  private static final int NO_PIECE_DESTINATION = -1;

  /**
   * Continuation history table for move ordering, indexed by the piece and destination of an
   * earlier move on the search path times {@link #PIECE_DESTINATIONS}, plus the piece and
   * destination of the move being scored. The opponent move one ply earlier and the side to move's
   * own move two plies earlier are both looked up in this one table. Every score stays within
   * HISTORY_MAX of zero.
   */
  private final short[] continuationHistory = new short[PIECE_DESTINATIONS * PIECE_DESTINATIONS];

  /**
   * The number of quiet moves searched at one node that are held for penalizing. A node that cuts
   * off after searching more quiet moves than this leaves the ones past the limit unpenalized.
   */
  private static final int MAX_TRACKED_QUIETS = 64;

  /** The state one thread searches with, which no other thread reads or writes. */
  private static final class ThreadState {
    /**
     * The statistics of the search the thread is running, replaced at the start of each main
     * search and of each helper iteration.
     */
    SearchStats stats;

    /**
     * The {@link MoveCode#tableCode codes} of the quiet moves searched so far at each
     * ply, held so that a cutoff can penalize the quiet moves that were searched before it. A
     * ply's entries are meaningful only up to the count kept by the node searching at that ply.
     */
    final short[][] searchedQuiets = new short[MAX_SEARCH_DEPTH][MAX_TRACKED_QUIETS];

    /**
     * The static evaluation of the node at each ply from the point of view of its side to move,
     * or NaN for a node in check. A ply's entry is meaningful only for the node on the current
     * search path at that ply, which writes it before it searches any move.
     */
    final double[] staticEvals = new double[MAX_SEARCH_DEPTH];

    /**
     * The arrays a quiescence node at each ply writes its moves, their static exchange scores and
     * their ordering keys into. A ply's entries are meaningful only while the node at that ply is
     * searching its moves.
     */
    final QuiescenceBuffers quiescenceBuffers = new QuiescenceBuffers();

    /**
     * The arrays a node of the main search at each ply generates and orders its moves in. A ply's
     * entries are meaningful only while the node at that ply is searching its moves.
     */
    final NegamaxBuffers negamaxBuffers = new NegamaxBuffers();

    /**
     * Killer moves table storing the {@link MoveCode#tableCode codes} of good non-capture
     * moves for each search ply, with {@link TranspositionTable#NO_MOVE} where none is held.
     */
    final short[][] killers = new short[2][MAX_SEARCH_DEPTH];

    /**
     * The array {@link AttackDetector#writeCheckSquares} writes for the node at each ply. A ply's
     * entries are meaningful only while the node at that ply is searching its moves.
     */
    final long[][] checkSquares = new long[MAX_SEARCH_DEPTH][AttackDetector.CHECK_SQUARES_LENGTH];

    /**
     * The {@link MoveCode#tableCode code} of the move the node at each ply leaves out of
     * its search, or {@link TranspositionTable#NO_MOVE} where the node searches every move. A ply's
     * entry is set only while the node at that ply tests whether its table move is singular.
     */
    final short[] excludedMoves = new short[MAX_SEARCH_DEPTH];

    /**
     * The number of moves searched two plies deeper on the path to the node at each ply. A node
     * writes the entry of the next ply before it searches each move or its null move, and the
     * entry of the first ply is never written, so it stays zero.
     */
    final int[] doubleExtensions = new int[MAX_SEARCH_DEPTH];

    /**
     * The {@link #pieceDestinationOf piece and destination} of the move made at each ply of the
     * current search path, or {@link #NO_PIECE_DESTINATION} where that ply made a null move. A
     * node writes its ply's entry before it makes each move or its null move.
     */
    final int[] movedPieces = new int[MAX_SEARCH_DEPTH];

    /** The depth of the root search the thread is running. */
    int rootDepth;

    /**
     * The nodes searched under each root move since the table was last cleared, indexed by the
     * move's {@link MoveCode#tableCode table code}. Only the main search clears it, at its start.
     */
    final long[] rootMoveNodes = new long[ROOT_MOVE_SLOTS];

    /** The nodes searched under all root moves since {@link #rootMoveNodes} was last cleared. */
    long rootNodes;
  }

  /**
   * The per ply arrays of the main search, indexed by ply and then by move.
   *
   * @param generated The packed moves at each ply in generation order.
   * @param orderKeys The packed ordering keys of the generated moves, which the node at that ply
   *                  rearranges into search order as it searches.
   */
  private record NegamaxBuffers(int[][] generated, long[][] orderKeys) {

    /** Creates the arrays for every ply a search can reach. */
    NegamaxBuffers() {
      this(new int[MAX_SEARCH_DEPTH][MoveGenerator.MAX_MOVES],
              new long[MAX_SEARCH_DEPTH][MoveGenerator.MAX_MOVES]);
    }
  }

  /**
   * The per ply arrays of quiescence search, indexed by ply and then by move.
   *
   * @param moves The packed moves generated at each ply.
   * @param exchangeScores The static exchange score of each of those moves.
   * @param orderKeys The packed ordering keys of those moves.
   */
  private record QuiescenceBuffers(int[][] moves, int[][] exchangeScores, long[][] orderKeys) {

    /** Creates the arrays for every ply a search can reach. */
    QuiescenceBuffers() {
      this(new int[MAX_SEARCH_DEPTH][MoveGenerator.MAX_MOVES],
              new int[MAX_SEARCH_DEPTH][MoveGenerator.MAX_MOVES],
              new long[MAX_SEARCH_DEPTH][MoveGenerator.MAX_MOVES]);
    }
  }

  /**
   * Countermove table holding, for each origin and destination square of an opponent move at
   * index origin * 64 + destination, the {@link MoveCode#tableCode code} of the quiet
   * move recorded in response, or {@link TranspositionTable#NO_MOVE} if none is recorded.
   */
  private final AtomicIntegerArray counterMoves = new AtomicIntegerArray(64 * 64);

  /** The node limit that lets a search run to the depth it was asked for. */
  public static final long UNLIMITED_NODES = Long.MAX_VALUE;

  /** The time limit in milliseconds that lets a search run to the depth it was asked for. */
  public static final long UNLIMITED_TIME = Long.MAX_VALUE;

  /** The deadline held by a search that is not under a time limit. */
  private static final long NO_DEADLINE = Long.MAX_VALUE;

  /** The mask a node count is tested against to decide whether the clock is read. */
  private static final long TIME_CHECK_MASK = 1023;

  /**
   * The factors a soft time limit is multiplied by, indexed by the number of finished iterations
   * in a row that returned the same best move as the iteration before them. The last factor holds
   * for any longer run.
   */
  private static final double[] SOFT_TIME_SCALES = {1.5, 1.2, 1.0, 0.85, 0.75};

  /**
   * The value the share of root nodes spent on the best move is subtracted from to give the factor
   * a soft time limit is multiplied by, before {@link #NODE_SHARE_FACTOR}.
   */
  private static final double NODE_SHARE_BASE = 1.5;

  /** The multiplier of the soft time limit factor computed from the best move's share of nodes. */
  private static final double NODE_SHARE_FACTOR = 1.0;

  /**
   * The factor a soft time limit is multiplied by, in place of every other factor, when the side
   * to move has only one legal move.
   */
  private static final double SINGLE_MOVE_SOFT_SCALE = 0.1;

  /** The number of distinct move table codes, the size of a root move node table. */
  private static final int ROOT_MOVE_SLOTS = 1 << 15;

  /** Maximum search depth supported by data structures. */
  private static final int MAX_SEARCH_DEPTH = 100;

  /** The ply at which a node is evaluated rather than searched, bounding search recursion. */
  private static final int MAX_PLY = MAX_SEARCH_DEPTH - 2;

  /** The transposition table size in megabytes used when a caller does not specify one. */
  private static final int DEFAULT_TABLE_SIZE_MB = 256;

  /** The greatest remaining depth at which a node is pruned by reverse futility. */
  private static final int FUTILITY_PRUNING_DEPTH = Tunable.intValue("FUTILITY_PRUNING_DEPTH", 6);

  /** The futility pruning margin per ply of remaining depth. */
  private static final int FUTILITY_MARGIN = Tunable.intValue("FUTILITY_MARGIN", 54);

  /** The greatest remaining depth at which quiet moves late in the move order are pruned. */
  private static final int LATE_MOVE_PRUNING_DEPTH = Tunable.intValue("LATE_MOVE_PRUNING_DEPTH", 4);

  /**
   * The number of moves searched at a node, beyond the square of its remaining depth, after which
   * late move pruning skips its quiet moves.
   */
  private static final int LATE_MOVE_PRUNING_BASE = Tunable.intValue("LATE_MOVE_PRUNING_BASE", 2);

  /** The greatest remaining depth at which quiet moves are pruned by futility. */
  private static final int QUIET_FUTILITY_DEPTH = Tunable.intValue("QUIET_FUTILITY_DEPTH", 6);

  /** The quiet move futility pruning margin per ply of remaining depth. */
  private static final int QUIET_FUTILITY_MARGIN = Tunable.intValue("QUIET_FUTILITY_MARGIN", 61);

  /** The greatest remaining depth at which quiet moves are pruned by static exchange score. */
  private static final int QUIET_EXCHANGE_PRUNING_DEPTH =
          Tunable.intValue("QUIET_EXCHANGE_PRUNING_DEPTH", 8);

  /**
   * The material a quiet move may lose to the exchange on its destination square per ply of
   * remaining depth before it is pruned, in the evaluation network's centipawns.
   */
  private static final int QUIET_EXCHANGE_MARGIN = Tunable.intValue("QUIET_EXCHANGE_MARGIN", 138);

  /** The least remaining depth at which a null move is searched. */
  private static final int NULL_MOVE_DEPTH = Tunable.intValue("NULL_MOVE_DEPTH", 3);

  /** The plies by which a null move's search is reduced at every depth. */
  private static final int NULL_MOVE_BASE_REDUCTION =
          Tunable.intValue("NULL_MOVE_BASE_REDUCTION", 3);

  /**
   * The plies of remaining depth for each further ply by which a null move's search is reduced.
   */
  private static final int NULL_MOVE_DEPTH_DIVISOR = Tunable.intValue("NULL_MOVE_DEPTH_DIVISOR", 3);

  /** The least remaining depth at which a null move cutoff is verified before it is taken. */
  private static final int NULL_MOVE_VERIFICATION_DEPTH =
          Tunable.intValue("NULL_MOVE_VERIFICATION_DEPTH", 7);

  /** The least remaining depth at which a zero-window node tries ProbCut. */
  private static final int PROBCUT_DEPTH = Tunable.intValue("PROBCUT_DEPTH", 5);

  /**
   * The margin above beta that a capture's reduced search must reach for ProbCut to cut the node
   * off, in the evaluation network's centipawns.
   */
  private static final double PROBCUT_MARGIN = Tunable.doubleValue("PROBCUT_MARGIN", 216);

  /** The plies by which ProbCut's search of a capture is shallower than the node's own search. */
  private static final int PROBCUT_REDUCTION = Tunable.intValue("PROBCUT_REDUCTION", 2);

  /**
   * The most plies by which the depth of a transposition table entry may fall short of a node's
   * remaining depth for a table score below ProbCut's bound to stop the node from trying ProbCut.
   */
  private static final int PROBCUT_TABLE_DEPTH_MARGIN =
          Tunable.intValue("PROBCUT_TABLE_DEPTH_MARGIN", 3);

  /**
   * The least remaining depth at which an open-window node with no transposition table move is
   * searched one ply shallower.
   */
  private static final int INTERNAL_REDUCTION_DEPTH =
          Tunable.intValue("INTERNAL_REDUCTION_DEPTH", 5);

  /**
   * The least remaining depth at which a zero-window node with no transposition table move is
   * searched one ply shallower.
   */
  private static final int ZERO_WINDOW_INTERNAL_REDUCTION_DEPTH =
          Tunable.intValue("ZERO_WINDOW_INTERNAL_REDUCTION_DEPTH", 6);

  /** The least remaining depth at which a node tests whether its table move is singular. */
  private static final int SINGULAR_DEPTH = Tunable.intValue("SINGULAR_DEPTH", 6);

  /**
   * The most plies by which the depth of a transposition table entry may fall short of a node's
   * remaining depth for the node to test whether the entry's move is singular.
   */
  private static final int SINGULAR_TABLE_DEPTH_MARGIN =
          Tunable.intValue("SINGULAR_TABLE_DEPTH_MARGIN", 4);

  /**
   * The margin per ply of remaining depth below the table score that every other move must fail
   * to reach for the table move to be singular.
   */
  private static final double SINGULAR_MARGIN = Tunable.doubleValue("SINGULAR_MARGIN", 2.4);

  /**
   * The margin below the singular test's bound that every other move must also fail to reach for
   * a singular table move at a zero-window node to be searched two plies deeper.
   */
  private static final double DOUBLE_EXTENSION_MARGIN =
          Tunable.doubleValue("DOUBLE_EXTENSION_MARGIN", 27);

  /** The most moves on one search path that may be searched two plies deeper. */
  private static final int MAX_DOUBLE_EXTENSIONS = Tunable.intValue("MAX_DOUBLE_EXTENSIONS", 5);

  /**
   * Whether the search counts what it does into the {@link SearchStatistics} of its thread, read
   * once from the system property {@value SearchStatistics#PROPERTY} when this class is loaded.
   */
  static final boolean COLLECT_STATISTICS = Boolean.getBoolean(SearchStatistics.PROPERTY);

  /** The width of a zero window, being the smallest score separation the search distinguishes. */
  private static final double ZERO_WINDOW = 0.1;

  /** The constant term of the late move reduction formula, in plies. */
  private static final double LMR_BASE = Tunable.doubleValue("LMR_BASE", 0.76);

  /**
   * The divisor of the product of the logarithms of remaining depth and move number in the late
   * move reduction formula.
   */
  private static final double LMR_DIVISOR = Tunable.doubleValue("LMR_DIVISOR", 2.13);

  /** The least remaining depth at which late moves are reduced. */
  private static final int LATE_MOVE_REDUCTION_DEPTH =
          Tunable.intValue("LATE_MOVE_REDUCTION_DEPTH", 3);

  /** The number of moves a node searches before it reduces the moves after them. */
  private static final int LATE_MOVE_REDUCTION_MOVES =
          Tunable.intValue("LATE_MOVE_REDUCTION_MOVES", 4);

  /** The quiet score above which a late quiet move is reduced one ply less. */
  private static final int LATE_MOVE_REDUCTION_HISTORY_THRESHOLD =
          Tunable.intValue("LATE_MOVE_REDUCTION_HISTORY_THRESHOLD", 28);

  /**
   * The late move reduction in plies, indexed by remaining depth and then by move number, each
   * counted from one and capped at the last index.
   */
  private static final int[][] LATE_MOVE_REDUCTIONS = new int[64][64];

  static {
    for (int depth = 1; depth < LATE_MOVE_REDUCTIONS.length; depth++) {
      for (int moveNumber = 1; moveNumber < LATE_MOVE_REDUCTIONS[depth].length; moveNumber++) {
        LATE_MOVE_REDUCTIONS[depth][moveNumber] =
                (int) (LMR_BASE + Math.log(depth) * Math.log(moveNumber) / LMR_DIVISOR);
      }
    }
  }

  /**
   * The margin added to the static exchange score of a pawn capture when testing whether the
   * capture can raise the score of a quiescence node past its bound.
   */
  private static final double PAWN_CAPTURE_DELTA_MARGIN =
          Tunable.doubleValue("PAWN_CAPTURE_DELTA_MARGIN", 45);

  /**
   * The margin added to the static exchange score of a knight or bishop capture when testing
   * whether the capture can raise the score of a quiescence node past its bound.
   */
  private static final double MINOR_CAPTURE_DELTA_MARGIN =
          Tunable.doubleValue("MINOR_CAPTURE_DELTA_MARGIN", -23);

  /**
   * The margin added to the static exchange score of a rook capture when testing whether the
   * capture can raise the score of a quiescence node past its bound.
   */
  private static final double ROOK_CAPTURE_DELTA_MARGIN =
          Tunable.doubleValue("ROOK_CAPTURE_DELTA_MARGIN", -40);

  /** The evaluation margin for razoring pruning technique. */
  private static final double RAZOR_MARGIN = Tunable.doubleValue("RAZOR_MARGIN", 159);

  /** The starting half-width of the aspiration window at the root. */
  private static final double ASPIRATION_WINDOW = Tunable.doubleValue("ASPIRATION_WINDOW", 42);

  /** The static exchange evaluation threshold for pruning bad captures. */
  private static final int SEE_PRUNING_THRESHOLD = Tunable.intValue("SEE_PRUNING_THRESHOLD", -96);

  /** The greatest remaining depth at which bad captures are pruned by static exchange score. */
  private static final int SEE_PRUNING_DEPTH = Tunable.intValue("SEE_PRUNING_DEPTH", 3);

  /**
   * The number of moves a node searches before it prunes the bad captures after them by static
   * exchange score.
   */
  private static final int SEE_PRUNING_MOVES = Tunable.intValue("SEE_PRUNING_MOVES", 0);

  /** The low bits of a packed quiescence ordering key that hold the source index of a capture. */
  private static final long INDEX_MASK = (1L << 30) - 1;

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
  private static final long ANY_SQUARE = -1L;

  /**
   * The number of leading moves of a main search node that are each selected from the remaining
   * ordering keys before the keys left after them are sorted.
   */
  private static final int SELECTED_MOVES = 3;

  /** The score of a checkmate delivered at the root, reduced by one for each ply to the mate. */
  public static final double MATE_VALUE = 1000000;

  /** The lowest magnitude at which a score is a checkmate score rather than an evaluation. */
  public static final double MATE_THRESHOLD = MATE_VALUE - MAX_SEARCH_DEPTH;

  /** Reference to the static exchange evaluator for move evaluation. */
  private final StaticExchangeEvaluator seeEvaluator = StaticExchangeEvaluator.get();

  /**
   * Returns the root moves of the given position in search order: moves that give check first,
   * then castling moves, then good captures, quiet moves and bad captures in that order, then by
   * static exchange score and by history score, each highest first. Moves that compare equal keep
   * generation order.
   *
   * @param board The root position.
   * @return The packed root moves in search order.
   */
  private int[] orderRootMoves(final Board board) {
    final int[] generated = new int[MoveGenerator.MAX_MOVES];
    final int count = MoveGenerator.generate(board, board.currentPlayer().getAlliance(), generated);
    final int historySide = historySideOf(board);
    final boolean[] givesCheck = new boolean[count];
    final int[] exchangeScores = new int[count];
    final int[] historyScores = new int[count];
    final Integer[] order = new Integer[count];
    for (int i = 0; i < count; i++) {
      final int move = generated[i];
      givesCheck[i] = AttackDetector.givesCheck(board, move);
      exchangeScores[i] = MoveCode.isCapture(move) ? seeEvaluator.evaluate(board, move) : 0;
      historyScores[i] = historyOf(move, historySide);
      order[i] = i;
    }

    // The sort is stable, so moves that compare equal keep generation order. The two score
    // comparisons take their operands reversed, so that a higher static exchange score and a
    // higher history score each sort first.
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
   * Writes the moves of the side to move at the given ply into that ply's row of the generated
   * move buffer, in generation order, and the packed ordering key of each to the same index of the
   * ply's row of the ordering key buffer. Ascending key order is search order: good captures
   * first, then killer moves, the countermove and the other quiet moves by {@link #quietScoreOf
   * quiet score}, then bad captures; captures are ordered by static exchange score. The keys are
   * distinct, and {@link #moveIndexOf} and {@link #exchangeScoreOf} read a key's move and exchange
   * score. When the side to move is in check, only the moves that {@link #answersCheck} keeps are
   * written.
   *
   * @param state The state of the calling thread.
   * @param board The current board position.
   * @param ply The current search ply.
   * @param evasionTargets The {@link AttackDetector#evasionTargets} of the side to move when it is
   *                       in check, and {@link #ANY_SQUARE} when it is not.
   * @return The number of moves written.
   */
  private int writeOrderKeys(final ThreadState state, final Board board, final int ply,
                             final long evasionTargets) {
    final NegamaxBuffers buffers = state.negamaxBuffers;
    final int[] generated = buffers.generated()[ply];
    final long[] orderKeys = buffers.orderKeys()[ply];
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
    final short[][] killers = state.killers;
    final int counter = counterMoveOf(board);
    final int historySide = historySideOf(board);
    final int previous = earlierMovedPiece(state, ply, 1);
    final int ownPrevious = earlierMovedPiece(state, ply, 2);

    // Bits 42 through 45 hold the tier. Its upper bits hold the capture rank, so that a good
    // capture outranks a quiet move and a quiet move outranks a bad capture. Its two lowest
    // bits are set on a quiet move that is not a killer move and on one that is not the
    // countermove, so that among quiet moves a killer move sorts first and a countermove
    // next. Bits 10 through 41 hold the static exchange score of a capture or the quiet score of a
    // quiet move, negated against Integer.MAX_VALUE so that higher scores sort first. A quiet
    // score is a sum of three scores that each stay within HISTORY_MAX of zero, so that
    // difference stays within those bits instead of carrying into the tier above them. Bits 0
    // through 9 hold the source index, so equal keys keep move generation order and a list of
    // more than ORDER_INDEX_MASK moves cannot be packed. Every key is non-negative, so sorting
    // the packed values ascending yields the intended move order.
    for (int i = 0; i < count; i++) {
      final int move = generated[i];
      final boolean capture = MoveCode.isCapture(move);

      final int exchangeScore = capture ? seeEvaluator.evaluate(board, move) : 0;

      final long rank = capture ? (exchangeScore >= 0 ? GOOD_CAPTURE_RANK : BAD_CAPTURE_RANK) :
              QUIET_RANK;
      long tier = rank << ORDER_RANK_SHIFT;
      if (!capture) {
        final short code = MoveCode.tableCode(move);
        tier += (code == killers[0][ply] || code == killers[1][ply] ? 0 : KILLER_TIER_BIT) +
                (code == counter ? 0 : COUNTER_TIER_BIT);
      }
      final long secondary = (long) Integer.MAX_VALUE - (capture ? (long) exchangeScore :
              (long) quietScoreOf(board, move, historySide, previous, ownPrevious));

      orderKeys[i] = (tier << ORDER_TIER_SHIFT) | (secondary << ORDER_INDEX_BITS) | i;
    }
    return count;
  }

  /**
   * Determines whether a move of a side in check can answer the check: a king move, an en passant
   * capture, or a move that lands on one of the given evasion targets. A move this rejects is
   * illegal. A move this keeps may still be illegal if it is one of those three kinds or moves a
   * pinned piece.
   *
   * @param move The packed move.
   * @param king The square of the moving side's king, as one bit per tile.
   * @param evasionTargets The {@link AttackDetector#evasionTargets} of the moving side.
   * @return {@code true} if the move can answer the check, {@code false} if it cannot.
   */
  private static boolean answersCheck(final int move, final long king,
                                      final long evasionTargets) {
    return ((king >>> MoveCode.origin(move)) & 1L) != 0L || MoveCode.isEnPassant(move)
            || ((evasionTargets >>> MoveCode.destination(move)) & 1L) != 0L;
  }

  /**
   * Returns the generation index of the move a packed standard ordering key belongs to.
   *
   * @param orderKey The packed ordering key.
   * @return The index of its move in the generated move buffer.
   */
  private static int moveIndexOf(final long orderKey) {
    return (int) (orderKey & ORDER_INDEX_MASK);
  }

  /**
   * Returns the static exchange score held in a packed standard ordering key. The result is
   * meaningful only for the key of a capture.
   *
   * @param orderKey The packed ordering key of a capture.
   * @return The static exchange score of the capture.
   */
  private static int exchangeScoreOf(final long orderKey) {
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
  private static int cutClassOf(final long orderKey, final boolean tableMove) {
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
   * Returns the search statistics of the calling thread. Called only when
   * {@link #COLLECT_STATISTICS} is set.
   *
   * @return The calling thread's statistics.
   */
  private static SearchStatistics statistics() {
    return SearchStatistics.current();
  }

  /**
   * Swaps the smallest of the keys from the given index up to the given count into the given
   * index.
   *
   * @param keys The packed ordering keys.
   * @param from The index to fill, which must be less than count.
   * @param count The number of leading entries of keys that hold a key.
   */
  private static void selectSmallestKey(final long[] keys, final int from, final int count) {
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
   * Returns the code of the countermove recorded against the move that produced the given
   * position.
   *
   * @param board The position being searched.
   * @return The {@link MoveCode#tableCode code} of the recorded countermove, or
   *         {@link TranspositionTable#NO_MOVE}, which is the code of no move, if none is
   *         recorded.
   */
  private int counterMoveOf(final Board board) {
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
  private int historyOf(final int move, final int historySide) {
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
  private int quietScoreOf(final Board board, final int move, final int historySide,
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
  private int continuationOf(final int earlier, final int movedPiece) {
    return earlier == NO_PIECE_DESTINATION ? 0 :
            continuationHistory[earlier * PIECE_DESTINATIONS + movedPiece];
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
  private static int pieceDestinationOf(final Board board, final int move) {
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
  private static int pieceDestinationOf(final Board board, final int origin,
                                        final int destination) {
    final Piece piece = board.getPiece(origin);
    final int colourOffset = piece.getPieceAllegiance().isWhite() ? 0 : 6;
    return (colourOffset + piece.getPieceType().ordinal()) * 64 + destination;
  }

  /**
   * Returns the piece and destination of the move made the given number of plies before the node
   * at the given ply.
   *
   * @param state The state of the calling thread.
   * @param ply The ply of the node.
   * @param back How many plies earlier the move was made, one for the move that produced the node.
   * @return The piece and destination, or {@link #NO_PIECE_DESTINATION} if that ply made a null
   *         move or lies before the root.
   */
  private static int earlierMovedPiece(final ThreadState state, final int ply, final int back) {
    return ply >= back ? state.movedPieces[ply - back] : NO_PIECE_DESTINATION;
  }

  /**
   * Constructs an AlphaBeta chess engine with the given default search depth and a transposition
   * table of the default size.
   *
   * @param maxDepth The depth used by {@link #execute(Board)} when no depth is supplied per search.
   */
  public AlphaBeta(final int maxDepth) {
    this(maxDepth, DEFAULT_TABLE_SIZE_MB);
  }

  /**
   * Constructs an AlphaBeta chess engine with the given default search depth and transposition
   * table size, searching on one thread per available processor.
   *
   * @param maxDepth The depth used by {@link #execute(Board)} when no depth is supplied per search.
   * @param tableSizeMB The size of the transposition table in megabytes, at least one.
   * @throws IllegalArgumentException If the requested table size is less than one megabyte.
   */
  public AlphaBeta(final int maxDepth, final int tableSizeMB) {
    this(maxDepth, tableSizeMB, Runtime.getRuntime().availableProcessors());
  }

  /**
   * Constructs an AlphaBeta chess engine with the given default search depth, transposition table
   * size, and search thread count. The count includes the thread that calls
   * {@link #execute(Board, int)}, so a count of one searches on the calling thread alone and makes
   * the search reproducible, since a search with helper threads reaches different results on
   * different runs of the same position. The table is allocated once here and serves every search
   * this engine runs.
   *
   * @param maxDepth The depth used by {@link #execute(Board)} when no depth is supplied per search.
   * @param tableSizeMB The size of the transposition table in megabytes, at least one.
   * @param threadCount The number of search threads, at least one.
   * @throws IllegalArgumentException If the requested table size or thread count is less than one.
   */
  public AlphaBeta(final int maxDepth, final int tableSizeMB, final int threadCount) {
    if (tableSizeMB < 1) {
      throw new IllegalArgumentException(
              "The transposition table needs at least one megabyte, requested " + tableSizeMB);
    }
    if (threadCount < 1) {
      throw new IllegalArgumentException(
              "The search needs at least one thread, requested " + threadCount);
    }
    this.maxDepth = maxDepth;
    this.threadCount = threadCount;
    this.searchThreadPool = Executors.newFixedThreadPool(Math.max(1, threadCount - 1));
    this.transpositionTable = new LocklessTranspositionTable(tableSizeMB);
  }

  /**
   * Returns a string representation of this chess engine.
   *
   * @return A string identifying this engine implementation.
   */
  @Override
  public String toString() {
    return "StockAB with Lazy SMP";
  }

  /**
   * Executes the alpha-beta search to this engine's default depth.
   *
   * @param board The current chess board position.
   * @return The best move determined by the search algorithm.
   */
  @Override
  public Move execute(final Board board) {
    return execute(board, this.maxDepth);
  }

  public Move execute(final Board board, final int searchDepth) {
    return execute(board, searchDepth, UNLIMITED_NODES);
  }

  /**
   * Executes the alpha-beta search algorithm with iterative deepening to find the best move for
   * the current player, to the given depth and under no time limit.
   *
   * @param board The current chess board position.
   * @param searchDepth The maximum depth for iterative deepening on this search.
   * @param nodeLimit The number of positions to evaluate before the search is stopped, or
   *                  UNLIMITED_NODES to run every iteration to its end.
   * @return The best move determined by the search algorithm.
   */
  public Move execute(final Board board, final int searchDepth, final long nodeLimit) {
    return execute(board, searchDepth, nodeLimit, UNLIMITED_TIME);
  }

  /**
   * Executes the alpha-beta search algorithm with iterative deepening to find the best move for
   * the current player, to the given depth, under one time limit that both stops the search and
   * ends the iterations, as {@link #execute(Board, int, long, long, long)} does with both of its
   * time limits equal.
   *
   * @param board The current chess board position.
   * @param searchDepth The maximum depth for iterative deepening on this search.
   * @param nodeLimit The number of positions to evaluate before the search is stopped, or
   *                  UNLIMITED_NODES to run every iteration to its end.
   * @param timeLimitMillis The milliseconds to search for before the search is stopped, or
   *                        UNLIMITED_TIME to run every iteration to its end.
   * @return The best move determined by the search algorithm.
   */
  public Move execute(final Board board, final int searchDepth, final long nodeLimit,
                      final long timeLimitMillis) {
    return execute(board, searchDepth, nodeLimit, timeLimitMillis, timeLimitMillis);
  }

  /**
   * Executes the alpha-beta search algorithm with iterative deepening to find the best move for
   * the current player, to the given depth.
   * <p>
   * The calling thread is the main search thread and its result is the one returned. Every other
   * search thread runs its own independent iterative deepening over a private copy of the position
   * and its results are discarded, so the only thing those threads contribute is the entries they
   * leave in the shared transposition table. They are stopped as soon as the main search finishes,
   * and this method does not return until they have.
   * <p>
   * A search that reaches the node limit or the time limit is stopped where it stands. If the
   * iteration it was in the middle of finished searching a root move whose score landed inside
   * that iteration's window, the move and score returned are that iteration's best so far;
   * otherwise they are those of the deepest iteration that finished. The first iteration is held
   * to neither limit, so a finished iteration always exists. When the soft time limit is shorter
   * than the time limit, no further iteration is started once the soft time limit, multiplied by a
   * factor from {@link #SOFT_TIME_SCALES} and by {@link #NODE_SHARE_BASE} less the best move's
   * share of the root nodes searched so far, times {@link #NODE_SHARE_FACTOR}, has passed. The
   * first factor shrinks as more finished iterations in a row return the same best move, and the
   * second as more of the search is spent on that move, so the search starts fewer iterations when
   * the move is settled and more when it has just changed or other moves needed long searches.
   * When the side to move has only one legal move, the soft time limit is multiplied by
   * {@link #SINGLE_MOVE_SOFT_SCALE} alone.
   * <p>
   * The clock is not read at every node, so a search under a time limit runs somewhat past its
   * deadline rather than stopping on it.
   *
   * @param board The current chess board position.
   * @param searchDepth The maximum depth for iterative deepening on this search.
   * @param nodeLimit The number of positions to evaluate before the search is stopped, or
   *                  UNLIMITED_NODES to run every iteration to its end.
   * @param softTimeLimitMillis The milliseconds after which no further iteration is started,
   *                            before it is scaled by the stability of the best move, or
   *                            UNLIMITED_TIME to start iterations until another limit ends the
   *                            search.
   * @param timeLimitMillis The milliseconds to search for before the search is stopped, or
   *                        UNLIMITED_TIME to run every iteration to its end.
   * @return The best move determined by the search algorithm.
   */
  public Move execute(final Board board, final int searchDepth, final long nodeLimit,
                      final long softTimeLimitMillis, final long timeLimitMillis) {
    final long startTime = System.currentTimeMillis();
    final long searchStart = System.nanoTime();
    final long deadline = deadlineOf(timeLimitMillis);
    final boolean softLimited = softTimeLimitMillis < timeLimitMillis;
    final boolean singleMove = softLimited && legalMoveCount(board) == 1;
    int bestMove = MoveCode.NONE;
    double bestScore = 0;
    int bestDepth = 0;
    int stableIterations = 0;

    this.searchStopped = false;
    this.boardsEvaluated.set(0);
    this.transpositionTable.incrementAge();

    this.cacheHits.set(0);
    this.cacheMisses.set(0);
    halveHistoryHeuristic();

    final Board mainBoard = board.copy();
    final long rootHash = mainBoard.getZobristHash();
    final List<Future<?>> helpers = startHelperSearches(board, searchDepth);

    final SearchStats stats = new SearchStats();
    final ThreadState mainState = this.threadStates.get();
    mainState.stats = stats;
    Arrays.fill(mainState.rootMoveNodes, 0L);
    mainState.rootNodes = 0;

    try {
      for (int currentDepth = 1; currentDepth <= searchDepth && !searchStopped; currentDepth++) {
        stats.nodeLimit = currentDepth == 1 ? UNLIMITED_NODES : nodeLimit;
        stats.deadline = currentDepth == 1 ? NO_DEADLINE : deadline;

        final long iterationStart = stats.boardsEvaluated;
        final RootResult result = currentDepth >= 4 ?
                searchRootAspirationWindow(mainBoard, currentDepth, bestMove, bestScore) :
                searchRoot(mainBoard, currentDepth, -Double.MAX_VALUE, Double.MAX_VALUE, bestMove);
        if (COLLECT_STATISTICS) {
          final long iterationNodes = stats.boardsEvaluated - iterationStart;
          if (searchStopped) {
            statistics().iterationStopped(iterationNodes);
          } else {
            statistics().iterationFinished(currentDepth, iterationNodes);
          }
        }

        if (result.move() == MoveCode.NONE) {
          break;
        }

        final boolean sameMove = result.move() == bestMove;
        bestMove = result.move();
        bestScore = result.score();

        if (searchStopped) {
          break;
        }

        bestDepth = currentDepth;
        stableIterations = sameMove ? stableIterations + 1 : 0;

        recordHistory(mainBoard, bestMove, currentDepth);

        final long evaluatedPositions = this.boardsEvaluated.get() + stats.boardsEvaluated;
        final long executionTime = System.currentTimeMillis() - startTime;
        final String report = String.format(
                "%s | depth = %d | boards evaluated = %d | time = %.2f sec | nps = %.2f | %s",
                toMove(mainBoard, bestMove), currentDepth, evaluatedPositions,
                executionTime / 1000.0,
                evaluatedPositions / (executionTime / 1000.0),
                EvaluationCache.describe(this.cacheHits.get() + stats.cacheHits,
                        this.cacheMisses.get() + stats.cacheMisses));

        System.out.println(report);
        this.reportListener.accept(report);

        if (softLimited) {
          final double bestMoveShare =
                  (double) mainState.rootMoveNodes[MoveCode.tableCode(bestMove)] /
                  Math.max(1, mainState.rootNodes);
          final double scale = singleMove ? SINGLE_MOVE_SOFT_SCALE :
                  SOFT_TIME_SCALES[Math.min(stableIterations, SOFT_TIME_SCALES.length - 1)] *
                  (NODE_SHARE_BASE - bestMoveShare) * NODE_SHARE_FACTOR;
          final long softLimitNanos = (long) (softTimeLimitMillis * 1_000_000L * scale);
          if (System.nanoTime() - searchStart >= softLimitNanos) {
            break;
          }
        }
      }
    } finally {
      stopHelperSearches(helpers);
      addCounts(stats);
    }

    assert mainBoard.getZobristHash() == rootHash :
            "The main search left its board somewhere other than the root position.";

    // Adding zero turns the negative zero that negating a drawn score can produce into zero.
    this.lastScore = (mainBoard.currentPlayer().getAlliance().isWhite() ? bestScore : -bestScore) + 0.0;
    this.lastDepth = bestDepth;

    if (COLLECT_STATISTICS) {
      statistics().searchFinished(bestDepth, System.currentTimeMillis() - startTime,
              stats.boardsEvaluated);
    }

    return toMove(board, bestMove);
  }

  /**
   * Returns the number of legal moves the side to move has.
   *
   * @param board The position to count the moves of. It is left unchanged.
   * @return The number of legal moves.
   */
  private static int legalMoveCount(final Board board) {
    final int[] moves = new int[MoveGenerator.MAX_MOVES];
    final int count = MoveGenerator.generate(board, board.currentPlayer().getAlliance(), moves);
    int legal = 0;
    for (int i = 0; i < count; i++) {
      if (board.isLegal(moves[i])) {
        legal++;
      }
    }
    return legal;
  }

  /**
   * Returns the move of the given position equal to the given packed move.
   *
   * @param board The position the move belongs to.
   * @param move A packed move of the side to move, or {@link MoveCode#NONE}.
   * @return The equal move from the side to move's legal moves, or the null move for
   *         {@link MoveCode#NONE}.
   * @throws IllegalStateException If the side to move has no such move.
   */
  private static Move toMove(final Board board, final int move) {
    if (move == MoveCode.NONE) {
      return Move.nullMove();
    }
    for (final Move candidate : board.currentPlayer().getLegalMoves()) {
      if (MoveCode.of(candidate) == move) {
        return candidate;
      }
    }
    throw new IllegalStateException("The position has no move " + move + ".");
  }

  /**
   * Returns the point in time a search under the given time limit is stopped at.
   *
   * @param timeLimitMillis The milliseconds the search may run for, or UNLIMITED_TIME to run
   *                        without a deadline.
   * @return The deadline as a reading of {@link System#nanoTime()}, or NO_DEADLINE if the search
   *         is not under a time limit.
   */
  private static long deadlineOf(final long timeLimitMillis) {
    if (timeLimitMillis >= UNLIMITED_TIME / 1_000_000L) {
      return NO_DEADLINE;
    }
    return System.nanoTime() + timeLimitMillis * 1_000_000L;
  }

  /**
   * Reports whether a search thread has reached the node limit or the deadline it is searching
   * under. The clock is read only on the node counts the check mask selects, so a deadline is
   * noticed a little after it passes.
   *
   * @param stats The statistics of the calling thread, holding its limits and its node count.
   * @return {@code true} if the search should be stopped.
   */
  private static boolean limitReached(final SearchStats stats) {
    if (stats.boardsEvaluated >= stats.nodeLimit) {
      return true;
    }
    return (stats.boardsEvaluated & TIME_CHECK_MASK) == 0 && System.nanoTime() >= stats.deadline;
  }

  /**
   * Starts a search thread for every search thread this engine owns beyond the calling one. Each
   * is given its own copy of the position, taken here on the calling thread.
   *
   * @param board The root board position.
   * @param searchDepth The maximum depth for iterative deepening on this search.
   * @return The futures of the started searches, empty if this engine searches on one thread.
   */
  private List<Future<?>> startHelperSearches(final Board board, final int searchDepth) {
    final List<Future<?>> helpers = new ArrayList<>();
    for (int helperId = 1; helperId < this.threadCount; helperId++) {
      final int id = helperId;
      final Board helperBoard = board.copy();
      helpers.add(this.searchThreadPool.submit(() -> runHelperSearch(helperBoard, searchDepth, id)));
    }
    return helpers;
  }

  /**
   * Raises the stop flag and waits for every helper search to unwind.
   *
   * @param helpers The futures returned by {@link #startHelperSearches}.
   */
  private void stopHelperSearches(final List<Future<?>> helpers) {
    this.searchStopped = true;
    for (final Future<?> helper : helpers) {
      try {
        helper.get();
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      } catch (final ExecutionException e) {
        System.err.println("Helper search thread failed: " + e.getCause());
      }
    }
  }

  /**
   * Runs one helper's iterative deepening over its own copy of the position, discarding the moves
   * it finds. The ladder starts one ply higher for odd numbered helpers so that helpers do not all
   * repeat the main search, and never runs past the depth the main search was asked for, so no
   * entry deeper than that depth reaches the transposition table.
   *
   * @param board The helper's private copy of the root position.
   * @param searchDepth The maximum depth for iterative deepening on this search.
   * @param helperId The helper's number, counted from one.
   */
  private void runHelperSearch(final Board board, final int searchDepth, final int helperId) {
    final long rootHash = board.getZobristHash();
    int bestMove = MoveCode.NONE;

    for (int depth = 1 + (helperId % 2); depth <= searchDepth && !searchStopped; depth++) {
      final SearchStats stats = new SearchStats();
      this.threadStates.get().stats = stats;
      try {
        bestMove = searchRoot(board, depth, -Double.MAX_VALUE, Double.MAX_VALUE, bestMove).move();
      } finally {
        addCounts(stats);
      }
    }

    assert board.getZobristHash() == rootHash :
            "Helper search left its board somewhere other than the root position.";
  }

  /**
   * Raises the stop flag and shuts this engine's search thread pool down. The engine cannot
   * search after this returns.
   */
  public void shutdown() {
    this.searchStopped = true;
    this.searchThreadPool.shutdown();
  }

  /**
   * Sets the receiver of the report line printed after each completed iteration of the main
   * search, replacing any receiver set before. It is called on the thread running
   * {@link #execute}, so a receiver that updates a user interface must hand the line over to that
   * interface's thread.
   *
   * @param listener The receiver of the report lines.
   */
  public void setReportListener(final Consumer<String> listener) {
    this.reportListener = Objects.requireNonNull(listener);
  }

  /**
   * Returns the root score of the most recent search, from White's point of view.
   *
   * @return The score of the move the last search returned.
   */
  public double getLastScore() {
    return this.lastScore;
  }

  /**
   * Returns the depth of the deepest iteration the most recent search finished. An iteration the
   * node limit aborted is not counted, and the depth is the one the calling thread reached rather
   * than the one any helper thread reached.
   *
   * @return The depth the last search finished, or zero if it finished no iteration.
   */
  public int getLastDepth() {
    return this.lastDepth;
  }

  /**
   * Returns the number of positions the most recent search evaluated, counting every thread that
   * took part in it. The count is reset at the start of each search.
   *
   * @return The number of positions the last search evaluated.
   */
  public long getBoardsEvaluated() {
    return this.boardsEvaluated.get();
  }

  /**
   * Adds the node count and evaluation cache counts of a finished search or helper iteration to
   * the counts of the current search.
   *
   * @param stats The statistics of the finished search or iteration.
   */
  private void addCounts(final SearchStats stats) {
    this.boardsEvaluated.addAndGet(stats.boardsEvaluated);
    this.cacheHits.addAndGet(stats.cacheHits);
    this.cacheMisses.addAndGet(stats.cacheMisses);
  }

  /**
   * Retrieves a cached board evaluation or computes a new evaluation if not found in cache. A
   * position {@link #isDrawnByMaterial} is scored zero; any other is scored by the evaluation
   * network. The lookup is counted as a hit or a miss in the given statistics.
   *
   * @param stats The statistics of the calling thread's search.
   * @param board The board position to evaluate.
   * @return The evaluation score for the board position, from White's point of view.
   */
  private double getCachedEvaluation(final SearchStats stats, final Board board) {
    final long zobristHash = board.getZobristHash();
    final double cachedScore = this.evaluationCache.probe(zobristHash);
    if (!Double.isNaN(cachedScore)) {
      stats.cacheHits++;
      return cachedScore;
    }
    stats.cacheMisses++;

    double score = 0;
    if (!isDrawnByMaterial(board)) {
      score = mopUpScore(board);
      if (Double.isNaN(score)) {
        final int networkScore = board.evaluateNetwork();
        score = board.currentPlayer().getAlliance().isWhite() ? networkScore : -networkScore;
      }
    }
    this.evaluationCache.store(zobristHash, score);
    return score;
  }

  /**
   * Returns the score of a position in which one side has only its king and the other side has
   * the material to force mate: a queen, a rook, a bishop and a knight, or bishops on squares of
   * both colours. The score is {@link #BARE_KING_WIN} plus the stronger side's material, plus
   * {@link #MOP_UP_EDGE_WEIGHT} for each step the bare king stands from the centre, plus
   * {@link #MOP_UP_KING_WEIGHT} for each step the kings stand closer than seven apart. When the
   * mating material is a bishop and a knight alone, the bare king is scored by how near it stands
   * to a corner of the bishop's colour instead of by its distance from the centre.
   *
   * @param board The board position to score.
   * @return The score from White's point of view, or NaN if the position is not such an ending.
   */
  private static double mopUpScore(final Board board) {
    final boolean whiteBare = board.getOccupancy(Alliance.WHITE) ==
            board.getPieces(Alliance.WHITE, Piece.PieceType.KING);
    final boolean blackBare = board.getOccupancy(Alliance.BLACK) ==
            board.getPieces(Alliance.BLACK, Piece.PieceType.KING);
    if (whiteBare == blackBare) {
      return Double.NaN;
    }
    final Alliance strong = whiteBare ? Alliance.BLACK : Alliance.WHITE;
    final Alliance weak = whiteBare ? Alliance.WHITE : Alliance.BLACK;
    final long heavy = board.getPieces(strong, Piece.PieceType.QUEEN)
            | board.getPieces(strong, Piece.PieceType.ROOK);
    final long bishops = board.getPieces(strong, Piece.PieceType.BISHOP);
    final long knights = board.getPieces(strong, Piece.PieceType.KNIGHT);
    final boolean bothBishopColours = (bishops & A8_COLOURED_SQUARES) != 0L
            && (bishops & ~A8_COLOURED_SQUARES) != 0L;
    if (heavy == 0L && !bothBishopColours && (bishops == 0L || knights == 0L)) {
      return Double.NaN;
    }

    double score = BARE_KING_WIN;
    for (final Piece.PieceType type : Piece.PieceType.values()) {
      score += MOP_UP_PIECE_VALUES[type.ordinal()] * Long.bitCount(board.getPieces(strong, type));
    }
    final int weakKing = Long.numberOfTrailingZeros(board.getPieces(weak, Piece.PieceType.KING));
    final int strongKing = Long.numberOfTrailingZeros(board.getPieces(strong, Piece.PieceType.KING));
    if (heavy == 0L && !bothBishopColours) {
      final int[] corners = CORNERS_BY_COLOUR[(bishops & A8_COLOURED_SQUARES) != 0L ? 0 : 1];
      final int nearest = Math.min(manhattanDistance(weakKing, corners[0]),
              manhattanDistance(weakKing, corners[1]));
      score += MOP_UP_EDGE_WEIGHT * (14 - nearest) / 2.0;
    } else {
      score += MOP_UP_EDGE_WEIGHT * centreDistance(weakKing);
    }
    score += MOP_UP_KING_WEIGHT * (7 - Math.max(Math.abs(weakKing / 8 - strongKing / 8),
            Math.abs(weakKing % 8 - strongKing % 8)));
    return strong.isWhite() ? score : -score;
  }

  /**
   * Returns how many steps a square stands from the four centre squares, counting files and ranks.
   *
   * @param square The square.
   * @return The distance, from 0 on a centre square to 6 in a corner.
   */
  private static int centreDistance(final int square) {
    final int file = square % 8;
    final int rank = square / 8;
    return Math.max(3 - file, file - 4) + Math.max(3 - rank, rank - 4);
  }

  /**
   * Returns the number of file and rank steps between two squares.
   *
   * @param from The first square.
   * @param to The second square.
   * @return The sum of the file distance and the rank distance.
   */
  private static int manhattanDistance(final int from, final int to) {
    return Math.abs(from % 8 - to % 8) + Math.abs(from / 8 - to / 8);
  }

  /**
   * Returns whether neither side has the material to win: no pawns, rooks or queens remain, and
   * either at most one minor piece is left, each side has one bishop and the two stand on squares
   * of the same colour, or the only minor pieces are two knights of one side.
   *
   * @param board The board position to judge.
   * @return {@code true} if the position is scored as a draw on material.
   */
  private static boolean isDrawnByMaterial(final Board board) {
    if ((board.getPieces(Alliance.WHITE, Piece.PieceType.PAWN)
            | board.getPieces(Alliance.BLACK, Piece.PieceType.PAWN)
            | board.getPieces(Alliance.WHITE, Piece.PieceType.ROOK)
            | board.getPieces(Alliance.BLACK, Piece.PieceType.ROOK)
            | board.getPieces(Alliance.WHITE, Piece.PieceType.QUEEN)
            | board.getPieces(Alliance.BLACK, Piece.PieceType.QUEEN)) != 0L) {
      return false;
    }
    final long whiteKnights = board.getPieces(Alliance.WHITE, Piece.PieceType.KNIGHT);
    final long blackKnights = board.getPieces(Alliance.BLACK, Piece.PieceType.KNIGHT);
    final long whiteBishops = board.getPieces(Alliance.WHITE, Piece.PieceType.BISHOP);
    final long blackBishops = board.getPieces(Alliance.BLACK, Piece.PieceType.BISHOP);
    final int knights = Long.bitCount(whiteKnights) + Long.bitCount(blackKnights);
    final int bishops = Long.bitCount(whiteBishops) + Long.bitCount(blackBishops);
    if (knights + bishops <= 1) {
      return true;
    }
    if (knights == 0 && Long.bitCount(whiteBishops) == 1 && Long.bitCount(blackBishops) == 1) {
      return ((whiteBishops & A8_COLOURED_SQUARES) == 0L) ==
              ((blackBishops & A8_COLOURED_SQUARES) == 0L);
    }
    return bishops == 0 && knights == 2 &&
            (Long.bitCount(whiteKnights) == 2 || Long.bitCount(blackKnights) == 2);
  }

  /**
   * Searches the root with a narrow window centered on the score of the previous iteration. A
   * search whose score reaches or passes a bound is discarded and repeated with that bound moved
   * to infinity. If the repeated search fails on the other bound, the root is searched again with
   * a full window. A checkmate score from the previous iteration is never narrowed. Scores are from
   * the point of view of the side to move at the root.
   *
   * @param board The board this search thread owns, in the root position.
   * @param depth The current search depth.
   * @param previousBestMove The packed best move from the previous iteration.
   * @param previousScore The root score from the previous iteration.
   * @return The best move found and its score. If the search was stopped, this is the best move of
   *         the attempt that was stopped, which is {@link MoveCode#NONE} if no root move searched
   *         in that attempt scored inside its window.
   */
  private RootResult searchRootAspirationWindow(final Board board, final int depth,
                                                final int previousBestMove, final double previousScore) {
    if (Math.abs(previousScore) >= MATE_THRESHOLD) {
      return searchRoot(board, depth, -Double.MAX_VALUE, Double.MAX_VALUE, previousBestMove);
    }

    double alpha = previousScore - ASPIRATION_WINDOW;
    double beta = previousScore + ASPIRATION_WINDOW;

    if (COLLECT_STATISTICS) {
      statistics().aspirationStarted();
    }
    for (int attempt = 0; attempt < 2; attempt++) {
      final long attemptStart = COLLECT_STATISTICS ? threadStates.get().stats.boardsEvaluated : 0;
      final RootResult result = searchRoot(board, depth, alpha, beta, previousBestMove);
      if (COLLECT_STATISTICS) {
        final boolean settled = this.searchStopped;
        statistics().aspirationAttempt(threadStates.get().stats.boardsEvaluated - attemptStart,
                !settled && result.score() <= alpha, !settled && result.score() >= beta);
      }

      if (this.searchStopped) {
        return result;
      } if (result.score() > alpha && result.score() < beta) {
        return result;
      }

      if (result.score() <= alpha) {
        alpha = -Double.MAX_VALUE;
      } else {
        beta = Double.MAX_VALUE;
      }
    }

    if (COLLECT_STATISTICS) {
      statistics().aspirationFullWindow();
      final long attemptStart = threadStates.get().stats.boardsEvaluated;
      final RootResult result =
              searchRoot(board, depth, -Double.MAX_VALUE, Double.MAX_VALUE, previousBestMove);
      statistics().aspirationAttempt(threadStates.get().stats.boardsEvaluated - attemptStart,
              false, false);
      return result;
    }
    return searchRoot(board, depth, -Double.MAX_VALUE, Double.MAX_VALUE, previousBestMove);
  }

  /**
   * Searches every legal root move on the calling thread and returns the best one with its score.
   * The move that was best in the previous iteration is searched first. The first legal move is
   * searched against the full window, and each later move against a zero window at the best score
   * found so far, then again against the window from that score to the far bound if it scores
   * strictly inside it. A root move that leaves the mover in check is skipped. A search that is
   * stopped part way returns the best of the moves whose search finished, and
   * {@link MoveCode#NONE} if none of them scored inside the window. The move being searched
   * when the stop came is not considered. Bounds and scores are from the point of view of the side
   * to move at the root.
   *
   * @param board The board this search thread owns, in the root position. It is left in that
   *              position when this method returns.
   * @param depth The current search depth.
   * @param alpha The alpha bound for alpha-beta search.
   * @param beta The beta bound for alpha-beta search.
   * @param previousBestMove The packed best move from the previous iteration, or
   *                         {@link MoveCode#NONE}.
   * @return The best move found and its score.
   */
  private RootResult searchRoot(final Board board, final int depth, final double alpha,
                                final double beta, final int previousBestMove) {
    final int[] rootMoves = orderRootMoves(board);

    if (rootMoves.length == 0) {
      return new RootResult(MoveCode.NONE, 0);
    }

    if (previousBestMove != MoveCode.NONE) {
      for (int i = 0; i < rootMoves.length; i++) {
        if (rootMoves[i] == previousBestMove) {
          System.arraycopy(rootMoves, 0, rootMoves, 1, i);
          rootMoves[0] = previousBestMove;
          break;
        }
      }
    }

    final ThreadState state = threadStates.get();
    state.rootDepth = depth;
    state.staticEvals[0] = board.currentPlayer().isInCheck() ? Double.NaN :
            evaluateForSideToMove(state.stats, board);

    int bestMove = MoveCode.NONE;
    double bestScore = alpha;
    boolean firstMove = true;

    for (final int move : rootMoves) {
      if (searchStopped) {
        break;
      }

      state.movedPieces[0] = pieceDestinationOf(board, move);
      board.makeMove(move);
      if (board.currentPlayer().getOpponent().isInCheck()) {
        board.unmakeMove(move);
        continue;
      }

      final long nodesBefore = state.stats.boardsEvaluated;
      double score;
      try {
        if (firstMove) {
          score = -negamax(state, board, depth - 1, -beta, -bestScore, 1, true);
        } else {
          score = -negamax(state, board, depth - 1, -(bestScore + ZERO_WINDOW), -bestScore, 1,
                  true);
          if (score > bestScore && score < beta) {
            score = -negamax(state, board, depth - 1, -beta, -bestScore, 1, true);
          }
        }
      } finally {
        board.unmakeMove(move);
      }
      final long moveNodes = state.stats.boardsEvaluated - nodesBefore;
      state.rootMoveNodes[MoveCode.tableCode(move)] += moveNodes;
      state.rootNodes += moveNodes;
      firstMove = false;

      if (searchStopped) {
        break;
      }

      if (score > bestScore) {
        bestScore = score;
        bestMove = move;

        if (bestScore >= beta) {
          recordCounterMove(board, move);
          break;
        }
      }
    }

    return new RootResult(bestMove, bestScore);
  }

  /**
   * The move a root search chose and the score it was given.
   *
   * @param move The packed best root move found, or {@link MoveCode#NONE}.
   * @param score The score of that move, from the point of view of the side to move at the root.
   */
  private record RootResult(int move, double score) {
  }

  /**
   * Records a packed quiet move as a countermove response to the last opponent move for move
   * ordering. A capture is not recorded.
   *
   * @param board The current board position.
   * @param move The packed move to record as a countermove.
   */
  private void recordCounterMove(final Board board, final int move) {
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
   * Returns whether the position at a node below the root is to be scored as a draw without
   * being searched. A position that has already been reached once on the path to this node, or
   * that has reached the fifty-move limit without the side to move being checkmated, is drawn.
   * A position reached through a null move is never treated as drawn, since it was never reached
   * in a real game.
   *
   * @param board The board at the current node.
   * @return {@code true} if the node is to be scored as a draw.
   */
  private static boolean isDrawnByRule(final Board board) {
    if (board.getTransitionMove() == Move.nullMove()) {
      return false;
    }
    if (board.isFiftyMoveRule()) {
      return !board.currentPlayer().isInCheckMate();
    }
    return board.repetitionCount() >= 2;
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
  private static int indexOfMoveCode(final int[] moves, final int count, final short moveCode) {
    for (int i = 0; i < count; i++) {
      if (MoveCode.tableCode(moves[i]) == moveCode) {
        return i;
      }
    }
    return -1;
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
  private static boolean placeTableMove(final Board board, final short moveCode,
                                        final int[] generated, final long[] orderKeys,
                                        final long evasionTargets) {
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
   * Scores a position in which the side to move has no legal moves. A checkmate scores
   * {@link #MATE_VALUE} against the mated side, reduced by the ply at which it occurs so that
   * shorter mates outrank longer ones, and a stalemate scores as a draw. The caller must already
   * know that the side to move has no legal moves.
   *
   * @param inCheck Whether the side to move is in check.
   * @param ply The current search ply, counted from the root.
   * @return The terminal score from the point of view of the side to move, negative when it is
   *         mated.
   */
  private static double terminalScore(final boolean inCheck, final int ply) {
    return inCheck ? -(MATE_VALUE - ply) : 0;
  }

  /**
   * Converts a score into the form the transposition table stores. A checkmate score counts plies
   * from the root, which makes it a property of the path to the position rather than of the
   * position, so it is rewritten to count plies from this node before it is stored.
   *
   * @param score The score as the search produced it.
   * @param ply The current search ply, counted from the root.
   * @return The score to store against the position's key.
   */
  private static double scoreToTable(final double score, final int ply) {
    if (score >= MATE_THRESHOLD) {
      return score + ply;
    }
    if (score <= -MATE_THRESHOLD) {
      return score - ply;
    }
    return score;
  }

  /**
   * Converts a score read from the transposition table back into a score counted from the root,
   * reversing {@link #scoreToTable}.
   *
   * @param score The score as it was stored.
   * @param ply The current search ply, counted from the root.
   * @return The score as the search at this ply should read it.
   */
  private static double scoreFromTable(final double score, final int ply) {
    if (score >= MATE_THRESHOLD) {
      return score - ply;
    }
    if (score <= -MATE_THRESHOLD) {
      return score + ply;
    }
    return score;
  }

  /**
   * Returns the number of plies by which the search of a move is reduced, from the remaining depth
   * at the node and the move's place in the order of moves searched there. Depths and move numbers
   * past the end of the table read its last entry.
   *
   * @param depth The remaining search depth at the node, at least one.
   * @param moveNumber The move's number among the legal moves searched at the node, counted from
   *                   one.
   * @return The reduction in plies.
   */
  private static int lateMoveReduction(final int depth, final int moveNumber) {
    final int lastIndex = LATE_MOVE_REDUCTIONS.length - 1;
    return LATE_MOVE_REDUCTIONS[Math.min(depth, lastIndex)][Math.min(moveNumber, lastIndex)];
  }

  /**
   * Returns whether a move, not yet made on the board, may be skipped without a search because it
   * is a quiet move late in the move order at a shallow node. A capture, a promotion, and any move
   * at a node in check are never prunable. A checking move is not prunable either, which the
   * caller tests, and the caller applies its own mate guard on the window.
   *
   * @param move The move under consideration.
   * @param depth The remaining search depth at the node.
   * @param movesSearched The number of legal moves already searched at the node.
   * @param inCheckAtNode Whether the side to move at the node is in check.
   * @return {@code true} if the move may be skipped unless it gives check.
   */
  private static boolean isLateMovePrunable(final int move, final int depth,
                                            final int movesSearched, final boolean inCheckAtNode) {
    return depth <= LATE_MOVE_PRUNING_DEPTH
            && movesSearched >= LATE_MOVE_PRUNING_BASE + depth * depth
            && !inCheckAtNode
            && !MoveCode.isCapture(move)
            && MoveCode.promotionType(move) == null;
  }

  /**
   * Returns whether a move, not yet made on the board, may be skipped without a search because it
   * is a quiet move at a shallow node whose static score falls short of the bound by at least the
   * quiet move futility margin for the remaining depth. The first move searched at a node, a
   * capture, a promotion, and any move at a node in check are never prunable. A checking move is
   * not prunable either, which the caller tests, and the caller applies its own mate guard on the
   * bound.
   *
   * @param move The move under consideration.
   * @param depth The remaining search depth at the node.
   * @param movesSearched The number of legal moves already searched at the node.
   * @param inCheckAtNode Whether the side to move at the node is in check.
   * @param shortfall How far the static score of the node falls short of the bound the side to
   *                  move must pass, positive when it falls short.
   * @return {@code true} if the move may be skipped unless it gives check.
   */
  private static boolean isFutileQuietMove(final int move, final int depth,
                                           final int movesSearched, final boolean inCheckAtNode,
                                           final double shortfall) {
    return depth <= QUIET_FUTILITY_DEPTH
            && movesSearched > 0
            && !inCheckAtNode
            && !MoveCode.isCapture(move)
            && MoveCode.promotionType(move) == null
            && shortfall >= depth * QUIET_FUTILITY_MARGIN;
  }

  /**
   * Returns whether late move pruning or quiet move futility skips every quiet move that does not
   * give check from this point of a main search node's move loop until the node returns, whatever
   * order the remaining moves are taken in. A quiet move here is one that neither captures nor
   * promotes. The arguments are the node's values at this point of its move loop.
   *
   * @param depth The remaining search depth at the node.
   * @param movesSearched The number of legal moves already searched at the node.
   * @param inCheckAtNode Whether the side to move at the node is in check.
   * @param alpha The alpha bound of the node, as narrowed by the transposition table.
   * @param beta The beta bound of the node, as narrowed by the transposition table.
   * @param currentAlpha The best score found so far at the node, or alpha if none is better.
   * @param staticEval The static evaluation of the node.
   * @return {@code true} if every quiet move that does not give check is skipped from here on.
   */
  private static boolean quietMovesPrunedFromHere(final int depth, final int movesSearched,
                                                  final boolean inCheckAtNode, final double alpha,
                                                  final double beta, final double currentAlpha,
                                                  final double staticEval) {
    if (inCheckAtNode) {
      return false;
    }
    return lateMovePruningActive(depth, movesSearched, alpha)
            || (depth <= QUIET_FUTILITY_DEPTH
                && movesSearched > 0
                && currentAlpha - staticEval >= depth * QUIET_FUTILITY_MARGIN
                && beta <= MATE_THRESHOLD);
  }

  /**
   * Returns whether quiet move futility skips the quiet moves that do not give check at a main
   * search node that is not in check, at this point of its move loop.
   *
   * @param depth The remaining search depth at the node.
   * @param movesSearched The number of legal moves already searched at the node.
   * @param currentAlpha The best score found so far at the node, or alpha if none is better.
   * @param staticEval The static evaluation of the node.
   * @return {@code true} if those moves are futile.
   */
  private static boolean isFutileNode(final int depth, final int movesSearched,
                                      final double currentAlpha, final double staticEval) {
    return depth <= QUIET_FUTILITY_DEPTH
            && movesSearched > 0
            && currentAlpha - staticEval >= depth * QUIET_FUTILITY_MARGIN
            && currentAlpha < MATE_THRESHOLD;
  }

  /**
   * Returns whether late move pruning skips every quiet move that does not give check at a main
   * search node that is not in check. A quiet move here is one that neither captures nor promotes.
   *
   * @param depth The remaining search depth at the node.
   * @param movesSearched The number of legal moves already searched at the node.
   * @param alpha The alpha bound of the node, as narrowed by the transposition table.
   * @return {@code true} if late move pruning skips those moves.
   */
  private static boolean lateMovePruningActive(final int depth, final int movesSearched,
                                               final double alpha) {
    return depth <= LATE_MOVE_PRUNING_DEPTH
            && movesSearched >= LATE_MOVE_PRUNING_BASE + depth * depth
            && alpha > -MATE_THRESHOLD;
  }

  /**
   * Removes from the ordering keys between the given index and the given count those of quiet
   * moves that do not give check, keeping the other keys in their order from the given index on.
   * A quiet move here is one that neither captures nor promotes.
   *
   * @param board The current board position.
   * @param generated The ply's generated move buffer the keys refer to.
   * @param keys The ply's ordering keys.
   * @param from The index of the first key to filter.
   * @param count The number of leading entries of keys that hold a key.
   * @param lateMoves Whether the removed moves are counted as late move skips rather than as
   *                  futile move skips, when {@link #COLLECT_STATISTICS} is set.
   * @param checkSquares The array {@link AttackDetector#writeCheckSquares} wrote for the position.
   * @return The number of leading entries of keys that hold a key afterwards.
   */
  private static int dropQuietNonChecks(final Board board, final int[] generated,
                                        final long[] keys, final int from, final int count,
                                        final boolean lateMoves, final long[] checkSquares) {
    int kept = from;
    for (int i = from; i < count; i++) {
      final int move = generated[moveIndexOf(keys[i])];
      if (MoveCode.isCapture(move) || MoveCode.promotionType(move) != null
              || AttackDetector.givesCheck(board, move, checkSquares)) {
        keys[kept++] = keys[i];
      } else if (COLLECT_STATISTICS) {
        if (lateMoves) {
          statistics().lateMoveSkip();
        } else {
          statistics().futileMoveSkip();
        }
      }
    }
    return kept;
  }

  /**
   * Returns whether the static evaluation of a node is higher than that of the last node before it
   * on the search path with the same side to move and not in check, looking back two plies and
   * then four. A node with no such earlier node counts as improving.
   *
   * @param evals The static evaluations of the nodes on the search path, indexed by ply, NaN for a
   *              node in check.
   * @param ply The ply of the node.
   * @param staticEval The static evaluation of the node, not NaN.
   * @return {@code true} if the node is improving.
   */
  private static boolean isImproving(final double[] evals, final int ply,
                                     final double staticEval) {
    double earlier = ply >= 2 ? evals[ply - 2] : Double.NaN;
    if (Double.isNaN(earlier) && ply >= 4) {
      earlier = evals[ply - 4];
    }
    return Double.isNaN(earlier) || staticEval > earlier;
  }

  /**
   * Stores an entry in the transposition table unless the search has been stopped. A score
   * produced after the stop flag is raised is not the result of a completed search.
   *
   * @param zobristHash The Zobrist hash of the board position.
   * @param score The score to store, already converted by {@link #scoreToTable}.
   * @param depth The search depth the score was produced at.
   * @param nodeType The type of node (exact, lower bound, upper bound).
   * @param moveCode The {@link MoveCode#tableCode code} of the best move found at this
   *                 node, or {@link TranspositionTable#NO_MOVE}.
   */
  private void storeIfSearching(final long zobristHash, final double score, final int depth,
                                final byte nodeType, final short moveCode) {
    if (!searchStopped) {
      transpositionTable.store(zobristHash, score, depth, nodeType, moveCode);
    }
  }

  /**
   * Returns the origins from which a move of the side to move can leave that side's own king in
   * check: the king's square and the squares of the side's pinned pieces. An en passant capture
   * can as well, from any origin. When the side is in check, this holds only for the moves
   * {@link #answersCheck} keeps.
   *
   * @param board The board in the position before the move.
   * @return The origins, as one bit per tile.
   */
  private static long testedOrigins(final Board board) {
    final Alliance side = board.currentPlayer().getAlliance();
    return AttackDetector.pinnedPieces(board, side) |
            board.getPieces(side, Piece.PieceType.KING);
  }

  /**
   * Determines whether the move just made left the side that made it in check. A move that is not
   * an en passant capture and whose origin is not among the given origins cannot, so it is recorded
   * as legal without testing.
   *
   * @param board The board in the position after the move.
   * @param move The packed move just made.
   * @param testedOrigins The origins {@link #testedOrigins} returned before the move.
   * @return {@code true} if the side that made the move is in check, {@code false} otherwise.
   */
  private static boolean moverInCheck(final Board board, final int move,
                                      final long testedOrigins) {
    final Player mover = board.currentPlayer().getOpponent();
    if (((testedOrigins >>> MoveCode.origin(move)) & 1L) == 0L && !MoveCode.isEnPassant(move)) {
      mover.recordNotInCheck();
      return false;
    }
    return mover.isInCheck();
  }

  /**
   * Returns the static evaluation of a position from the point of view of the side to move.
   *
   * @param stats The statistics of the calling thread's search.
   * @param board The board position to evaluate.
   * @return The evaluation score, positive when the side to move stands better.
   */
  private double evaluateForSideToMove(final SearchStats stats, final Board board) {
    final double score = getCachedEvaluation(stats, board);
    return board.currentPlayer().getAlliance().isWhite() ? score : -score;
  }

  /**
   * Searches a position with alpha-beta search and the pruning techniques and search extensions
   * of this engine. Scores, bounds and the returned value are all from the point of view of the
   * side to move. A returned score at or below alpha is an upper bound on the score of the
   * position and one at or above beta a lower bound, and either may lie outside the window.
   * <p>
   * A node whose ply holds an excluded move in the thread state searches every move but that one.
   * It neither reads nor writes the transposition table, is not pruned by its static evaluation
   * or a null move, and returns alpha when the excluded move is its only legal move.
   *
   * @param state The state of the calling thread.
   * @param board The current board position.
   * @param depth The remaining search depth.
   * @param alpha The alpha bound.
   * @param beta The beta bound.
   * @param ply The current search ply.
   * @param nullMoveAllowed Whether a null move may be played at this node.
   * @return The score of the position for the side to move.
   */
  private double negamax(final ThreadState state, final Board board, int depth, double alpha,
                         double beta, int ply, boolean nullMoveAllowed) {
    SearchStats stats = state.stats;
    stats.boardsEvaluated++;
    if (COLLECT_STATISTICS) {
      statistics().negamaxEntered(depth);
    }
    if (limitReached(stats)) {
      this.searchStopped = true;
    }

    if (ply > 0 && isDrawnByRule(board)) {
      return 0;
    } if (searchStopped) {
      return depth <= 0 ? quiescenceSearch(state, board, alpha, beta, ply) :
              evaluateForSideToMove(stats, board);
    } if (depth <= 0) {
      return quiescenceSearch(state, board, alpha, beta, ply);
    } if (ply >= MAX_PLY) {
      return evaluateForSideToMove(stats, board);
    }

    // Read before the transposition probe narrows the window. A zero window built by adding
    // ZERO_WINDOW to a score can come out slightly wider than ZERO_WINDOW.
    final boolean openWindow = beta - alpha > 2 * ZERO_WINDOW;
    final short excludedMove = state.excludedMoves[ply];
    final boolean excluding = excludedMove != TranspositionTable.NO_MOVE;

    long zobristHash = board.getZobristHash();
    TranspositionTable.Entry entry = excluding ? null : transpositionTable.get(zobristHash);
    // The bounds a table entry at this depth proves. A score this node returns is kept within them.
    double tableLower = -Double.MAX_VALUE;
    double tableUpper = Double.MAX_VALUE;
    if (entry != null && entry.depth >= depth) {
      final double entryScore = scoreFromTable(entry.score, ply);
      if (entry.nodeType == TranspositionTable.EXACT) {
        if (COLLECT_STATISTICS) {
          statistics().tableCutoff();
        }
        return entryScore;
      } else if (entry.nodeType == TranspositionTable.LOWERBOUND) {
        tableLower = entryScore;
        alpha = Math.max(alpha, entryScore);
      } else if (entry.nodeType == TranspositionTable.UPPERBOUND) {
        tableUpper = entryScore;
        beta = Math.min(beta, entryScore);
      }
      if (alpha >= beta) {
        if (COLLECT_STATISTICS) {
          statistics().tableCutoff();
        }
        return entryScore;
      }
    }

    final boolean inCheckAtNode = board.currentPlayer().isInCheck();
    final double staticEval = inCheckAtNode ? Double.NaN : evaluateForSideToMove(stats, board);
    final double[] evals = state.staticEvals;
    evals[ply] = staticEval;
    final boolean improving = !inCheckAtNode && isImproving(evals, ply, staticEval);

    // No static evaluation reaches a mate score, so razoring against a mate bound would send every
    // such node to quiescence, which cannot find a shorter mate that ends in a quiet move.
    if (depth == 1 && !inCheckAtNode && !excluding && alpha < MATE_THRESHOLD) {
      if (staticEval + RAZOR_MARGIN < alpha) {
        if (COLLECT_STATISTICS) {
          statistics().razored();
        }
        return quiescenceSearch(state, board, alpha, beta, ply);
      }
    }

    // An improving node is pruned with the margin of one ply less. A node whose beta is a mate
    // against the side to move is not pruned, because every static evaluation clears that beta and
    // would cut off a shorter mate.
    if (depth <= FUTILITY_PRUNING_DEPTH && !openWindow && !inCheckAtNode && !excluding
            && beta > -MATE_THRESHOLD) {
      if (staticEval >= beta + (improving ? depth - 1 : depth) * FUTILITY_MARGIN) {
        if (COLLECT_STATISTICS) {
          statistics().reverseFutility();
        }
        return staticEval;
      }
    }

    if (depth >= NULL_MOVE_DEPTH && nullMoveAllowed && !openWindow && !inCheckAtNode
            && !excluding && beta < MATE_THRESHOLD && staticEval >= beta
            && hasNonPawnMaterial(board, board.currentPlayer().getAlliance())) {
      final int R = NULL_MOVE_BASE_REDUCTION + depth / NULL_MOVE_DEPTH_DIVISOR;
      double nullMoveScore;
      if (COLLECT_STATISTICS) {
        statistics().nullMoveTried();
      }
      state.doubleExtensions[ply + 1] = state.doubleExtensions[ply];
      state.movedPieces[ply] = NO_PIECE_DESTINATION;
      board.makeNullMove();
      try {
        nullMoveScore = -negamax(state, board, depth - 1 - R, -beta, -(beta - ZERO_WINDOW),
                ply + 1, false);
      } finally {
        board.unmakeNullMove();
      }
      if (nullMoveScore >= beta) {
        final boolean verified = depth < NULL_MOVE_VERIFICATION_DEPTH
                || negamax(state, board, depth - R, beta - ZERO_WINDOW, beta, ply, false) >= beta;
        if (COLLECT_STATISTICS && depth >= NULL_MOVE_VERIFICATION_DEPTH) {
          statistics().verification(!verified);
        }
        // The node fails high with the null move's score, except that a mate score is not
        // returned, because passing is not a legal move and cannot show a mate.
        if (verified) {
          if (COLLECT_STATISTICS) {
            statistics().nullMoveCutoff();
          }
          return nullMoveScore >= MATE_THRESHOLD ? beta : nullMoveScore;
        }
      }
    }

    // A capture or promotion whose reduced search reaches PROBCUT_MARGIN above beta cuts the node
    // off with that search's score. A table entry deep enough whose score is below that bound
    // keeps the node from trying.
    if (depth >= PROBCUT_DEPTH && !openWindow && !inCheckAtNode && !excluding
            && Math.abs(beta) < MATE_THRESHOLD) {
      final double probCutBeta = beta + PROBCUT_MARGIN;
      if (entry == null || entry.depth < depth - PROBCUT_TABLE_DEPTH_MARGIN
              || scoreFromTable(entry.score, ply) >= probCutBeta) {
        final double probCutScore = probCut(state, board, depth, probCutBeta, ply, staticEval,
                tableUpper);
        if (!Double.isNaN(probCutScore)) {
          return probCutScore;
        }
      }
    }

    // A node with no move to search first is searched one ply shallower.
    final short ttMoveCode = entry != null ? entry.moveCode : TranspositionTable.NO_MOVE;
    if (COLLECT_STATISTICS && !excluding) {
      statistics().movesReached(depth, openWindow, ttMoveCode != TranspositionTable.NO_MOVE);
    }
    if (ttMoveCode == TranspositionTable.NO_MOVE && !excluding && depth >= (openWindow
            ? INTERNAL_REDUCTION_DEPTH : ZERO_WINDOW_INTERNAL_REDUCTION_DEPTH)) {
      depth--;
      if (COLLECT_STATISTICS) {
        statistics().internalReduction();
      }
    }

    // The table move is singular when a shallower search of every other move fails low against a
    // bound below the table score, and is then searched one ply deeper. When that search fails
    // high instead and the bound it fails high against is at or above beta, more than one move
    // reaches beta and the node returns that search's score without searching its moves, or the
    // bound when that score is a mate, which a shallow search without the table move cannot show.
    // That cutoff is not taken against a beta that is a mate for the opponent, because a shallow
    // search cannot show that the side to move escapes the mate. When that search fails high
    // against a bound below beta and the table score is at or above beta, the table move is
    // searched one ply shallower, under the same guard on beta. A singular table move at a
    // zero-window node is searched two plies deeper instead when a second search of every other
    // move also fails low against a bound DOUBLE_EXTENSION_MARGIN lower, while fewer than
    // MAX_DOUBLE_EXTENSIONS moves on the path to the node were.
    boolean singularMove = false;
    boolean doubleExtended = false;
    boolean tableMoveShortened = false;
    if (!excluding && depth >= SINGULAR_DEPTH && ply < 2 * state.rootDepth
            && ttMoveCode != TranspositionTable.NO_MOVE
            && entry.depth >= depth - SINGULAR_TABLE_DEPTH_MARGIN
            && entry.nodeType != TranspositionTable.UPPERBOUND) {
      final double tableScore = scoreFromTable(entry.score, ply);
      if (Math.abs(tableScore) < MATE_THRESHOLD) {
        final double singularBeta = tableScore - SINGULAR_MARGIN * depth;
        final long nodesBefore = stats.boardsEvaluated;
        final double singularScore;
        state.excludedMoves[ply] = ttMoveCode;
        try {
          singularScore = negamax(state, board, (depth - 1) / 2, singularBeta - ZERO_WINDOW,
                  singularBeta, ply, false);
        } finally {
          state.excludedMoves[ply] = TranspositionTable.NO_MOVE;
        }
        singularMove = singularScore < singularBeta;
        final boolean multiCut = !singularMove && singularBeta >= beta
                && beta > -MATE_THRESHOLD;
        if (COLLECT_STATISTICS) {
          statistics().singularTest(singularMove, multiCut, stats.boardsEvaluated - nodesBefore);
        }
        if (multiCut) {
          return singularScore >= MATE_THRESHOLD ? singularBeta : singularScore;
        }
        if (singularMove && !openWindow
                && state.doubleExtensions[ply] < MAX_DOUBLE_EXTENSIONS) {
          final double doubleBeta = singularBeta - DOUBLE_EXTENSION_MARGIN;
          final long doubleNodesBefore = stats.boardsEvaluated;
          final double doubleScore;
          state.excludedMoves[ply] = ttMoveCode;
          try {
            doubleScore = negamax(state, board, (depth - 1) / 2, doubleBeta - ZERO_WINDOW,
                    doubleBeta, ply, false);
          } finally {
            state.excludedMoves[ply] = TranspositionTable.NO_MOVE;
          }
          doubleExtended = doubleScore < doubleBeta;
          if (COLLECT_STATISTICS) {
            statistics().doubleExtensionTest(doubleExtended,
                    stats.boardsEvaluated - doubleNodesBefore);
          }
        }
        tableMoveShortened = !singularMove && tableScore >= beta && beta > -MATE_THRESHOLD;
      }
    }

    double currentAlpha = alpha;
    double bestScore = -Double.MAX_VALUE;
    boolean firstMove = true;
    boolean singularQuietTableMove = false;
    int bestFoundMove = MoveCode.NONE;
    final short[][] killers = state.killers;
    int movesSearched = 0;
    final short[] quietsSearched = state.searchedQuiets[ply];
    int quietCount = 0;

    final NegamaxBuffers buffers = state.negamaxBuffers;
    final int[] generatedMoves = buffers.generated()[ply];
    final long[] orderKeys = buffers.orderKeys()[ply];
    final int historySide = historySideOf(board);
    final int previous = earlierMovedPiece(state, ply, 1);
    final int ownPrevious = earlierMovedPiece(state, ply, 2);
    final long testedOrigins = testedOrigins(board);
    final long evasionTargets = inCheckAtNode ?
            AttackDetector.evasionTargets(board, board.currentPlayer().getAlliance()) : ANY_SQUARE;
    final long[] checkSquares = state.checkSquares[ply];
    AttackDetector.writeCheckSquares(board, checkSquares);

    // The transposition table move is searched first and the other moves follow in ascending key
    // order. Most nodes that have the move cut off on it, so the other moves are generated and
    // keyed only when the search moves past it, and until then it is the only move in the buffers.
    final boolean ttMoveFirst = ttMoveCode != TranspositionTable.NO_MOVE &&
            placeTableMove(board, ttMoveCode, generatedMoves, orderKeys, evasionTargets);
    int moveCount = ttMoveFirst ? 1 : writeOrderKeys(state, board, ply, evasionTargets);
    boolean othersKeyed = !ttMoveFirst;
    final boolean quietPruning = !inCheckAtNode
            && (depth <= LATE_MOVE_PRUNING_DEPTH || depth <= QUIET_FUTILITY_DEPTH);
    boolean keysSorted = false;
    boolean quietsDropped = false;

    for (int moveIndex = 0; moveIndex < moveCount || !othersKeyed; moveIndex++) {
      if (!othersKeyed && moveIndex == 1) {
        moveCount = writeOrderKeys(state, board, ply, evasionTargets);
        othersKeyed = true;
        // The keys are still in generation order here, so the move's index is its key's index.
        final int ttIndex = indexOfMoveCode(generatedMoves, moveCount, ttMoveCode);
        final long ttKey = orderKeys[ttIndex];
        orderKeys[ttIndex] = orderKeys[0];
        orderKeys[0] = ttKey;
        if (moveIndex == moveCount) {
          break;
        }
      }
      // Most nodes cut off within their first few moves, so those are selected one at a time and
      // the keys left after them are sorted only when the search reaches them. Once every quiet
      // move left that does not give check is going to be skipped, the order among those moves
      // cannot matter, so their keys are dropped and only the keys left are put in order.
      if (quietPruning && !quietsDropped && quietMovesPrunedFromHere(depth, movesSearched,
              inCheckAtNode, alpha, beta, currentAlpha, staticEval)) {
        final int keptCount = dropQuietNonChecks(board, generatedMoves, orderKeys, moveIndex,
                moveCount, lateMovePruningActive(depth, movesSearched, alpha), checkSquares);
        if (keptCount < moveCount && isFutileNode(depth, movesSearched, currentAlpha, staticEval)) {
          bestScore = Math.max(bestScore, staticEval + depth * QUIET_FUTILITY_MARGIN);
        }
        moveCount = keptCount;
        quietsDropped = true;
        if (!keysSorted) {
          Arrays.sort(orderKeys, moveIndex, moveCount);
          keysSorted = true;
        }
        if (moveIndex == moveCount) {
          break;
        }
      } else if (!keysSorted) {
        if (moveIndex < SELECTED_MOVES) {
          if (moveIndex > 0 || !ttMoveFirst) {
            selectSmallestKey(orderKeys, moveIndex, moveCount);
          }
        } else {
          Arrays.sort(orderKeys, moveIndex, moveCount);
          keysSorted = true;
        }
      }
      final long orderKey = orderKeys[moveIndex];
      final int move = generatedMoves[moveIndexOf(orderKey)];
      if (excluding && MoveCode.tableCode(move) == excludedMove) {
        continue;
      }
      final boolean capture = MoveCode.isCapture(move);
      if (capture && depth <= SEE_PRUNING_DEPTH && movesSearched > SEE_PRUNING_MOVES &&
              exchangeScoreOf(orderKey) < SEE_PRUNING_THRESHOLD) {
        if (COLLECT_STATISTICS) {
          statistics().exchangeSkip();
        }
        continue;
      }

      // A quiet move cannot find a shorter mate once a mate is the bound, so futility is not
      // applied against a winning mate bound. A pruned move is skipped before it is made, legal
      // or not, so whether it gives check is answered without making it. A futile move counts
      // toward the best score as the static evaluation plus the futility margin.
      final boolean givesCheck = AttackDetector.givesCheck(board, move, checkSquares);
      final boolean lateMoveSkip = isLateMovePrunable(move, depth, movesSearched, inCheckAtNode)
              && alpha > -MATE_THRESHOLD;
      final boolean futileSkip = isFutileQuietMove(move, depth, movesSearched, inCheckAtNode,
              currentAlpha - staticEval) && currentAlpha < MATE_THRESHOLD;
      if ((lateMoveSkip || futileSkip) && !givesCheck) {
        if (futileSkip) {
          bestScore = Math.max(bestScore, staticEval + depth * QUIET_FUTILITY_MARGIN);
        }
        if (COLLECT_STATISTICS) {
          if (lateMoveSkip) {
            statistics().lateMoveSkip();
          } else {
            statistics().futileMoveSkip();
          }
        }
        continue;
      }

      // A quiet move that does not give check is skipped before it is made, legal or not, when the
      // exchange on its destination square loses more than the quiet exchange margin for the
      // remaining depth. A promotion scores zero and is never skipped here.
      if (depth <= QUIET_EXCHANGE_PRUNING_DEPTH && movesSearched > 0 && !inCheckAtNode
              && !capture && !givesCheck && alpha > -MATE_THRESHOLD
              && seeEvaluator.evaluateQuiet(board, move) < -depth * QUIET_EXCHANGE_MARGIN) {
        if (COLLECT_STATISTICS) {
          statistics().quietExchangeSkip();
        }
        continue;
      }

      final int movedPiece = pieceDestinationOf(board, move);
      state.movedPieces[ply] = movedPiece;
      board.makeMove(move);
      if (moverInCheck(board, move, testedOrigins)) {
        if (COLLECT_STATISTICS) {
          statistics().illegalMove();
        }
        board.unmakeMove(move);
        continue;
      }
      board.currentPlayer().recordInCheck(givesCheck);

      double currentValue;
      try {
        int newDepth = depth - 1;
        // A move is extended by one ply at most, except the table move the singular tests extend
        // by two: the singular table move, or a check that does not evade a check. A chain of
        // checks by both sides therefore loses depth. A table move that the singular test
        // shortened is searched one ply shallower unless it is extended.
        final boolean tableMove = MoveCode.tableCode(move) == ttMoveCode;
        if (singularMove && tableMove && !capture) {
          singularQuietTableMove = true;
        }
        final boolean doubled = doubleExtended && tableMove;
        if (doubled) {
          newDepth += 2;
        } else if ((singularMove && tableMove) || (givesCheck && !inCheckAtNode)) {
          newDepth++;
        } else if (tableMoveShortened && tableMove) {
          newDepth--;
          if (COLLECT_STATISTICS) {
            statistics().negativeExtension();
          }
        }
        state.doubleExtensions[ply + 1] = state.doubleExtensions[ply] + (doubled ? 1 : 0);

        if (firstMove) {
          currentValue = -negamax(state, board, newDepth, -beta, -currentAlpha, ply + 1, true);
        } else {
          int reduction = 0;
          if (depth >= LATE_MOVE_REDUCTION_DEPTH && movesSearched >= LATE_MOVE_REDUCTION_MOVES
                  && !capture && !inCheckAtNode) {
            reduction = lateMoveReduction(depth, movesSearched + 1);
            // A move at a node whose quiet table move was singular is reduced one ply more.
            if (singularQuietTableMove) {
              reduction++;
              if (COLLECT_STATISTICS) {
                statistics().singularReductionIncreased();
              }
            }
            // A quiet move whose quiet score, its history score plus its continuation history
            // scores after the two moves before this node, is above
            // LATE_MOVE_REDUCTION_HISTORY_THRESHOLD is reduced one ply less. The
            // scores are read for the side that played the move and the piece it moved, both
            // captured before the move was made.
            if (reduction > 0 && historyOf(move, historySide) +
                    continuationOf(previous, movedPiece) +
                    continuationOf(ownPrevious, movedPiece)
                    > LATE_MOVE_REDUCTION_HISTORY_THRESHOLD) {
              reduction--;
            }
            // A move at an open-window node is reduced one ply less.
            if (reduction > 0 && openWindow) {
              reduction--;
            }
          }

          if (COLLECT_STATISTICS) {
            statistics().zeroWindowSearch(reduction > 0);
          }
          currentValue = -negamax(state, board, newDepth - reduction,
                  -(currentAlpha + ZERO_WINDOW), -currentAlpha, ply + 1, true);

          // A reduced search that raises alpha is not evidence at this node's depth, so the move
          // is searched again against the same window at its unreduced depth before its score is
          // allowed to raise alpha or cut this node off. Without this the node would store a
          // bound at its own depth on the strength of a search shallower than that depth.
          if (reduction > 0 && currentValue > currentAlpha) {
            if (COLLECT_STATISTICS) {
              statistics().reductionReSearch();
            }
            currentValue = -negamax(state, board, newDepth, -(currentAlpha + ZERO_WINDOW),
                    -currentAlpha, ply + 1, true);
          }

          if (currentValue > currentAlpha && currentValue < beta) {
            if (COLLECT_STATISTICS) {
              statistics().windowReSearch();
            }
            currentValue = -negamax(state, board, newDepth, -beta, -currentAlpha, ply + 1, true);
          }
        }
      } finally {
        board.unmakeMove(move);
      }

      if (currentValue > bestScore) {
        bestScore = currentValue;
      }
      if (currentValue > currentAlpha) {
        currentAlpha = currentValue;
        bestFoundMove = move;

        if (currentAlpha >= beta) {
          if (COLLECT_STATISTICS) {
            statistics().failHigh(depth, movesSearched,
                    cutClassOf(orderKey, moveIndex == 0 && ttMoveFirst));
          }
          if (!capture) {
            final short code = MoveCode.tableCode(move);
            if (code != killers[0][ply]) {
              killers[1][ply] = killers[0][ply];
              killers[0][ply] = code;
            }
            recordHistory(board, move, depth);
            addContinuations(previous, ownPrevious, movedPiece, depth * depth);
            penalizeSearchedQuiets(board, quietsSearched, quietCount, depth, previous,
                    ownPrevious);
          }

          recordCounterMove(board, move);

          final double cutScore = Math.min(bestScore, tableUpper);
          if (COLLECT_STATISTICS) {
            statistics().failSoftGap(SearchStatistics.MAIN_FAIL_HIGH, cutScore, beta);
          }
          if (!excluding) {
            storeIfSearching(zobristHash, scoreToTable(cutScore, ply), depth,
                    TranspositionTable.LOWERBOUND, MoveCode.tableCode(bestFoundMove));
          }
          return cutScore;
        }
      }

      if (!capture && quietCount < MAX_TRACKED_QUIETS) {
        quietsSearched[quietCount++] = MoveCode.tableCode(move);
      }

      firstMove = false;
      movesSearched++;
    }

    // No legal move was searched. Neither the static exchange skip nor late move pruning in the
    // loop can fire until three legal moves have been counted, so this can only mean the
    // position has no legal move, or no legal move but the one this node leaves out.
    if (movesSearched == 0) {
      return excluding ? alpha : terminalScore(inCheckAtNode, ply);
    }

    final double score = Math.max(bestScore, tableLower);
    byte nodeType = TranspositionTable.EXACT;
    if (score <= alpha) {
      nodeType = TranspositionTable.UPPERBOUND;
    } else if (score >= beta) {
      nodeType = TranspositionTable.LOWERBOUND;
    }
    if (COLLECT_STATISTICS) {
      if (nodeType == TranspositionTable.UPPERBOUND) {
        statistics().failLow(movesSearched);
        statistics().failSoftGap(SearchStatistics.MAIN_FAIL_LOW, score, alpha);
      } else {
        statistics().exact();
      }
    }
    if (!excluding) {
      storeIfSearching(zobristHash, scoreToTable(score, ply), depth, nodeType,
              bestFoundMove == MoveCode.NONE ? TranspositionTable.NO_MOVE :
                      MoveCode.tableCode(bestFoundMove));
    }

    return score;
  }

  /**
   * Searches the captures and queen promotions of a zero-window node whose static exchange score
   * reaches the margin by which a bound lies above the static evaluation, in descending order of
   * that score, against a zero window at the bound. Each move is searched first by quiescence and,
   * when that reaches the bound, again {@link #PROBCUT_REDUCTION} plies shallower than the node.
   * The score of the first move whose second search reaches the bound, kept at or below the upper
   * bound the node's table entry proves, is stored in the transposition table as a lower bound at
   * that shallower depth and returned.
   * <p>
   * The search uses this ply's quiescence buffers, which hold nothing while a main search node
   * at the same ply is running.
   *
   * @param state The state of the calling thread.
   * @param board The current board position, side to move not in check.
   * @param depth The remaining depth of the node.
   * @param probCutBeta The bound the searches must reach.
   * @param ply The ply of the node.
   * @param staticEval The static evaluation of the node.
   * @param tableUpper The upper bound the node's table entry proves.
   * @return The score of the first move that reaches the bound, or NaN when none does.
   */
  private double probCut(final ThreadState state, final Board board, final int depth,
                         final double probCutBeta, final int ply, final double staticEval,
                         final double tableUpper) {
    final QuiescenceBuffers buffers = state.quiescenceBuffers;
    final int[] captures = buffers.moves()[ply];
    final long[] orderKeys = buffers.orderKeys()[ply];
    final int captureCount = MoveGenerator.generateQuiescence(board,
            board.currentPlayer().getAlliance(), captures);
    final double exchangeFloor = probCutBeta - staticEval;
    int candidateCount = 0;
    for (int i = 0; i < captureCount; i++) {
      final int seeScore = seeEvaluator.evaluate(board, captures[i]);
      if (seeScore >= exchangeFloor) {
        final long descendingSee = (long) Integer.MAX_VALUE - (long) seeScore;
        orderKeys[candidateCount++] = (descendingSee << 30) | i;
      }
    }
    if (candidateCount == 0) {
      return Double.NaN;
    }
    Arrays.sort(orderKeys, 0, candidateCount);

    final long testedOrigins = testedOrigins(board);
    final long[] checkSquares = state.checkSquares[ply];
    AttackDetector.writeCheckSquares(board, checkSquares);
    final long zobristHash = board.getZobristHash();
    final double probCutAlpha = probCutBeta - ZERO_WINDOW;
    for (int order = 0; order < candidateCount; order++) {
      final int move = captures[(int) (orderKeys[order] & INDEX_MASK)];
      final boolean givesCheck = AttackDetector.givesCheck(board, move, checkSquares);
      state.movedPieces[ply] = pieceDestinationOf(board, move);
      board.makeMove(move);
      if (moverInCheck(board, move, testedOrigins)) {
        board.unmakeMove(move);
        continue;
      }
      board.currentPlayer().recordInCheck(givesCheck);
      state.doubleExtensions[ply + 1] = state.doubleExtensions[ply];
      if (COLLECT_STATISTICS) {
        statistics().probCutTried();
      }
      double score;
      try {
        score = -quiescenceSearch(state, board, -probCutBeta, -probCutAlpha, ply + 1);
        if (score >= probCutBeta) {
          score = -negamax(state, board, depth - 1 - PROBCUT_REDUCTION, -probCutBeta,
                  -probCutAlpha, ply + 1, true);
        }
      } finally {
        board.unmakeMove(move);
      }
      if (score >= probCutBeta) {
        final double cutScore = Math.min(score, tableUpper);
        if (COLLECT_STATISTICS) {
          statistics().probCutCutoff();
        }
        storeIfSearching(zobristHash, scoreToTable(cutScore, ply), depth - PROBCUT_REDUCTION,
                TranspositionTable.LOWERBOUND, MoveCode.tableCode(move));
        return cutScore;
      }
    }
    return Double.NaN;
  }

  /**
   * Implements quiescence search to handle tactical sequences involving captures
   * and checks to avoid the horizon effect in evaluation.
   * <p>
   * The moves searched are captures and quiet promotions to a queen.
   * <p>
   * A checkmate is scored as a mate by the evasion search this node delegates to when the side to
   * move is in check. A stalemate is not detected here and scores as the static evaluation.
   *
   * Scores, bounds and the returned value are all from the point of view of the side to move. A
   * returned score at or below alpha is an upper bound on the quiescence score and one at or above
   * beta a lower bound, and either may lie outside the window.
   *
   * @param state The state of the calling thread.
   * @param board The current board position.
   * @param alpha The alpha bound.
   * @param beta The beta bound.
   * @param ply The current search ply.
   * @return The quiescence search score of the position for the side to move.
   */
  private double quiescenceSearch(final ThreadState state, Board board, double alpha, double beta,
                                  int ply) {
    SearchStats stats = state.stats;
    stats.boardsEvaluated++;
    if (COLLECT_STATISTICS) {
      statistics().quiescenceEntered();
    }
    if (limitReached(stats)) {
      this.searchStopped = true;
    }

    if (searchStopped) {
      return evaluateForSideToMove(stats, board);
    }

    if (ply >= MAX_PLY) {
      return evaluateForSideToMove(stats, board);
    }

    long zobristHash = board.getZobristHash();
    TranspositionTable.Entry entry = transpositionTable.get(zobristHash);
    // The bounds the table entry proves. A score this node returns is kept within them.
    double tableLower = -Double.MAX_VALUE;
    double tableUpper = Double.MAX_VALUE;
    if (entry != null) {
      final double entryScore = scoreFromTable(entry.score, ply);
      if (entry.nodeType == TranspositionTable.EXACT) {
        if (COLLECT_STATISTICS) {
          statistics().quiescenceTableCutoff();
        }
        return entryScore;
      } else if (entry.nodeType == TranspositionTable.LOWERBOUND) {
        tableLower = entryScore;
        alpha = Math.max(alpha, entryScore);
      } else if (entry.nodeType == TranspositionTable.UPPERBOUND) {
        tableUpper = entryScore;
        beta = Math.min(beta, entryScore);
      }
      if (alpha >= beta) {
        if (COLLECT_STATISTICS) {
          statistics().quiescenceTableCutoff();
        }
        return entryScore;
      }
    }

    // A side that is in check cannot decline to move, so the static score is not a bound on what
    // this node can reach and must not narrow the window or cut the node off. Evasions are searched
    // at the ply of this node rather than the next one, because no move was made on the way in.
    if (board.currentPlayer().isInCheck()) {
      if (COLLECT_STATISTICS) {
        statistics().quiescenceInCheck();
      }
      return negamax(state, board, 1, alpha, beta, ply, true);
    }

    final double originalAlpha = alpha;
    final double originalBeta = beta;

    double standPat = evaluateForSideToMove(stats, board);

    if (standPat >= beta) {
      final double cutScore = Math.min(standPat, tableUpper);
      if (COLLECT_STATISTICS) {
        statistics().standPatCutoff();
        statistics().failSoftGap(SearchStatistics.QUIESCENCE_FAIL_HIGH, cutScore, beta);
      }
      storeIfSearching(zobristHash, scoreToTable(cutScore, ply), 0,
              TranspositionTable.LOWERBOUND, TranspositionTable.NO_MOVE);
      return cutScore;
    }
    double bestScore = standPat;
    if (standPat > alpha) alpha = standPat;

    final QuiescenceBuffers buffers = state.quiescenceBuffers;
    final int[] captures = buffers.moves()[ply];
    final int[] captureSeeScores = buffers.exchangeScores()[ply];
    final long[] orderKeys = buffers.orderKeys()[ply];
    final int captureCount = MoveGenerator.generateQuiescence(board,
            board.currentPlayer().getAlliance(), captures);
    final long testedOrigins = captureCount == 0 ? 0L : testedOrigins(board);
    final long[] checkSquares = state.checkSquares[ply];
    if (captureCount > 0) {
      AttackDetector.writeCheckSquares(board, checkSquares);
    }

    // The static exchange score is resolved once per capture here. Each evaluator call walks every
    // piece on the board, so reading it from inside a comparator costs O(n log n) board scans per
    // node, and the loop below would then scan again for every capture it searches.
    //
    // Bits 30 through 61 of an ordering key hold the static exchange score negated against
    // Integer.MAX_VALUE so higher scores sort first, and bits 0 through 29 hold the source index so
    // equal keys keep move generation order. Every key is non-negative, so sorting the packed
    // values ascending yields the intended move order.
    for (int i = 0; i < captureCount; i++) {
      captureSeeScores[i] = seeEvaluator.evaluate(board, captures[i]);
      final long descendingSee = (long) Integer.MAX_VALUE - (long) captureSeeScores[i];
      orderKeys[i] = (descendingSee << 30) | i;
    }
    Arrays.sort(orderKeys, 0, captureCount);

    for (int order = 0; order < captureCount; order++) {
      final int index = (int) (orderKeys[order] & INDEX_MASK);
      final int move = captures[index];
      final int seeScore = captureSeeScores[index];
      // The exchange score does not count a promotion, so a capture that promotes is never
      // judged by it here, and every other move searched here is a capture.
      final boolean promotion = MoveCode.promotionType(move) != null;
      final double deltaMargin = promotion ? 0 : deltaMarginOf(MoveCode.isEnPassant(move) ?
              Piece.PieceType.PAWN :
              board.getPiece(MoveCode.destination(move)).getPieceType());

      // A capture that gives check is never pruned. A pruned capture is skipped before it is made,
      // legal or not, so whether it gives check is answered without making it. A capture pruned
      // by delta counts toward the best score as the stand-pat score plus its exchange score and
      // delta margin.
      final boolean prunedByExchange = seeScore < SEE_PRUNING_THRESHOLD;
      final double deltaScore = standPat + seeScore + deltaMargin;
      final boolean prunedByDelta = !promotion && deltaScore <= alpha;
      final boolean givesCheck = AttackDetector.givesCheck(board, move, checkSquares);
      if ((prunedByExchange || prunedByDelta) && !givesCheck) {
        if (prunedByDelta) {
          bestScore = Math.max(bestScore, deltaScore);
        }
        if (COLLECT_STATISTICS) {
          if (prunedByExchange) {
            statistics().captureExchangePruned();
          } else {
            statistics().captureDeltaPruned();
          }
        }
        continue;
      }

      state.movedPieces[ply] = pieceDestinationOf(board, move);
      board.makeMove(move);
      if (moverInCheck(board, move, testedOrigins)) {
        if (COLLECT_STATISTICS) {
          statistics().captureIllegal();
        }
        board.unmakeMove(move);
        continue;
      }
      board.currentPlayer().recordInCheck(givesCheck);
      if (COLLECT_STATISTICS) {
        statistics().captureSearched();
      }

      double score;
      try {
        score = -quiescenceSearch(state, board, -beta, -alpha, ply + 1);
      } finally {
        board.unmakeMove(move);
      }

      if (score > bestScore) bestScore = score;
      if (score > alpha) alpha = score;

      if (alpha >= beta) {
        final double cutScore = Math.min(bestScore, tableUpper);
        if (COLLECT_STATISTICS) {
          statistics().captureCutoff();
          statistics().failSoftGap(SearchStatistics.QUIESCENCE_FAIL_HIGH, cutScore, beta);
        }
        storeIfSearching(zobristHash, scoreToTable(cutScore, ply), 0,
                TranspositionTable.LOWERBOUND, TranspositionTable.NO_MOVE);
        return cutScore;
      }
    }

    final double finalScore = Math.max(bestScore, tableLower);
    byte nodeType = TranspositionTable.EXACT;
    if (finalScore <= originalAlpha) {
      nodeType = TranspositionTable.UPPERBOUND;
      if (COLLECT_STATISTICS) {
        statistics().failSoftGap(SearchStatistics.QUIESCENCE_FAIL_LOW, finalScore, originalAlpha);
      }
    } else if (finalScore >= originalBeta) {
      nodeType = TranspositionTable.LOWERBOUND;
    }
    storeIfSearching(zobristHash, scoreToTable(finalScore, ply), 0, nodeType,
            TranspositionTable.NO_MOVE);
    return finalScore;
  }

  /**
   * Returns the delta pruning margin for a capture, chosen by the type of the piece it captures.
   * A queen capture has an infinite margin, so it is never delta pruned.
   *
   * @param capturedType The type of the piece the capture takes.
   * @return The margin added to the capture's static exchange score.
   */
  private static double deltaMarginOf(final Piece.PieceType capturedType) {
    return switch (capturedType) {
      case PAWN -> PAWN_CAPTURE_DELTA_MARGIN;
      case KNIGHT, BISHOP -> MINOR_CAPTURE_DELTA_MARGIN;
      case ROOK -> ROOK_CAPTURE_DELTA_MARGIN;
      default -> Double.POSITIVE_INFINITY;
    };
  }

  /**
   * Checks whether a player has non-pawn material remaining on the board.
   * Used to determine if null move pruning is safe to apply.
   *
   * @param board The current board.
   * @param alliance The alliance of the player to check for non-pawn material.
   * @return {@code true} if the player has pieces other than pawns and king, {@code false}
   *     otherwise.
   */
  private boolean hasNonPawnMaterial(final Board board, final Alliance alliance) {
    return (board.getOccupancy(alliance) & ~board.getPieces(alliance, Piece.PieceType.PAWN)
            & ~board.getPieces(alliance, Piece.PieceType.KING)) != 0L;
  }

  /**
   * Returns the index within the history heuristic table of the side to move in the given
   * position. A caller recording a move must hand this the position the move is played from, not
   * the position it leads to.
   *
   * @param board The position whose side to move is being indexed.
   * @return Zero if White is to move, one if Black is to move.
   */
  private static int historySideOf(final Board board) {
    return board.currentPlayer().getAlliance().isWhite() ? 0 : 1;
  }

  /**
   * Credits a packed move that was found to be good in the history heuristic table, so that later
   * searches order it earlier.
   *
   * @param board The position the move is played from, whose side to move plays it.
   * @param move The packed move to record in the history heuristic.
   * @param depth The depth at which this move was found to be good.
   */
  private void recordHistory(final Board board, final int move, final int depth) {
    addHistory(historySideOf(board), MoveCode.origin(move), MoveCode.destination(move),
            depth * depth);
  }

  /**
   * Penalizes in the history heuristic table, and in the continuation history table after each of
   * the two earlier moves given, each of the given quiet moves, which were searched at a node that
   * a later quiet move cut off, so that later searches order them after the quiet moves that have
   * yet to be refuted.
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
  private void penalizeSearchedQuiets(final Board board, final short[] quiets, final int count,
                                      final int depth, final int previous,
                                      final int ownPrevious) {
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
  private void addContinuations(final int previous, final int ownPrevious, final int movedPiece,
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
   * Adds the given amount to the history heuristic score of a move between the given squares,
   * less that amount's share of the distance the entry has already travelled toward the bound it
   * is moving toward. An entry near the bound therefore barely moves further, while one at the
   * opposite bound takes the amount close to whole, so a move that has been passed over many
   * times can still be rehabilitated by the cutoffs it does produce. The amount is clamped to
   * HISTORY_MAX first, which is what holds an entry within HISTORY_MAX of zero.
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

  /**
   * Halves every score in the history heuristic and continuation history tables toward zero,
   * which is how evidence gathered earlier in the game gives way to evidence from the position
   * being searched now. Called at the start of a search, before any helper thread of that search
   * is started.
   */
  private void halveHistoryHeuristic() {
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
   * The SearchStats class tracks performance statistics for individual search threads
   * during parallel search operations.
   */
  private static class SearchStats {
    /** The number of board positions evaluated by this thread. */
    long boardsEvaluated;
    /** The number of evaluation cache lookups by this thread that found the position. */
    long cacheHits;
    /** The number of evaluation cache lookups by this thread that did not find the position. */
    long cacheMisses;
    /** The node count at which this thread stops the search. */
    long nodeLimit = UNLIMITED_NODES;
    /** The reading of {@link System#nanoTime()} at which this thread stops the search. */
    long deadline = NO_DEADLINE;
  }

  /**
   * The LocklessTranspositionTable class implements a transposition table that every search
   * thread probes and stores into without locking. Each slot is two consecutive words of one
   * array: a check word and a data word packing the score, move code, depth, node type and age.
   * The check word is the key combined by exclusive or with the data word, so a probe accepts a
   * slot only when both words were written by the same store. A slot left mixed by two threads
   * storing into it at once reads as a miss. Two threads storing the same key at once can leave
   * that key in both slots of its bucket, and a probe then finds the first.
   * <p>
   * The score is kept as a float, which holds every whole number of magnitude up to 2^24 exactly.
   * The age is kept in six bits, so it wraps after 63 searches.
   */
  private static class LocklessTranspositionTable {
    /** The number of words each slot occupies. */
    private static final int WORDS_PER_SLOT = 2;
    /**
     * The number of words left unused at the start of the array. With the array's data starting
     * 16 bytes into an object that starts on a 64-byte boundary, as a large array does with the
     * default object header, every two-slot bucket then starts on a 32-byte boundary and lies
     * within one cache line.
     */
    private static final int PADDING = 2;
    /** The offset within a slot of the key combined with the slot's data word. */
    private static final int CHECK = 0;
    /** The offset within a slot of the packed score, move code, depth, node type and age. */
    private static final int DATA = 1;
    /** The mask of the age within a data word, and of the values the age counter takes. */
    private static final int AGE_MASK = 0x3F;
    /** The position of the node type within a data word. */
    private static final int NODE_TYPE_SHIFT = 6;
    /** The mask of the node type, once shifted down. */
    private static final int NODE_TYPE_MASK = 0x3;
    /** The position of the depth within a data word. */
    private static final int DEPTH_SHIFT = 8;
    /** The position of the move code within a data word. */
    private static final int MOVE_SHIFT = 16;
    /** The position of the score's float bits within a data word. */
    private static final int SCORE_SHIFT = 32;

    /** The words of every slot, all zero for an empty slot. */
    private final long[] words;
    /** The bit mask for indexing into the hash table. */
    private final int mask;
    /** The current age counter for entry replacement decisions. */
    private volatile byte currentAge;

    /**
     * Constructs a new transposition table with the specified size.
     *
     * @param sizeMB The size of the transposition table in megabytes.
     */
    public LocklessTranspositionTable(int sizeMB) {
      long bytes = (long) sizeMB * 1024 * 1024;
      int entryCount = (int) (bytes / (WORDS_PER_SLOT * Long.BYTES));
      int size = Integer.highestOneBit(entryCount);

      words = new long[PADDING + size * WORDS_PER_SLOT];
      mask = size - 1;
      currentAge = 0;

      System.out.println("Transposition Table created with " + size + " entries (" +
              ((long) size * WORDS_PER_SLOT * Long.BYTES / (1024 * 1024)) + " MB)");
    }

    /**
     * Returns the data word holding the given values.
     *
     * @param scoreBits The bits of the score as a float.
     * @param depth The search depth, of which only the low 8 bits are kept.
     * @param nodeType The node type.
     * @param age The age, of which only the bits of {@link #AGE_MASK} are kept.
     * @param moveCode The move code.
     * @return The packed data word.
     */
    private static long pack(final int scoreBits, final int depth, final byte nodeType,
                             final byte age, final short moveCode) {
      return (age & AGE_MASK) | (long) (nodeType & NODE_TYPE_MASK) << NODE_TYPE_SHIFT
              | (depth & 0xFFL) << DEPTH_SHIFT | (moveCode & 0xFFFFL) << MOVE_SHIFT
              | (long) scoreBits << SCORE_SHIFT;
    }

    /**
     * Returns the bits of the score, as a float, held in a data word.
     *
     * @param data The data word.
     * @return The score's float bits.
     */
    private static int scoreBitsOf(final long data) {
      return (int) (data >>> SCORE_SHIFT);
    }

    /**
     * Returns the depth held in a data word.
     *
     * @param data The data word.
     * @return The depth.
     */
    private static short depthOf(final long data) {
      return (byte) (data >>> DEPTH_SHIFT);
    }

    /**
     * Returns the node type held in a data word.
     *
     * @param data The data word.
     * @return The node type.
     */
    private static byte nodeTypeOf(final long data) {
      return (byte) ((data >>> NODE_TYPE_SHIFT) & NODE_TYPE_MASK);
    }

    /**
     * Returns the age held in a data word.
     *
     * @param data The data word.
     * @return The age.
     */
    private static byte ageOf(final long data) {
      return (byte) (data & AGE_MASK);
    }

    /**
     * Returns the move code held in a data word.
     *
     * @param data The data word.
     * @return The move code.
     */
    private static short moveCodeOf(final long data) {
      return (short) (data >>> MOVE_SHIFT);
    }

    /**
     * Returns the index in the array of the first word of the given slot.
     *
     * @param slot The index of the slot.
     * @return The index of the slot's check word.
     */
    private static int baseOf(final int slot) {
      return PADDING + slot * WORDS_PER_SLOT;
    }

    /**
     * Returns the key held in the given slot, zero for an empty slot. The key of a slot another
     * thread is writing can be any value.
     *
     * @param slot The index of the slot.
     * @return The slot's key.
     */
    private long keyAt(final int slot) {
      final int base = baseOf(slot);
      return words[base + CHECK] ^ words[base + DATA];
    }

    /**
     * Returns the data word of the given slot.
     *
     * @param slot The index of the slot.
     * @return The slot's data word.
     */
    private long dataAt(final int slot) {
      return words[baseOf(slot) + DATA];
    }

    /**
     * Writes the given key and data word into the given slot.
     *
     * @param slot The index of the slot.
     * @param key The Zobrist hash of the position.
     * @param data The packed data word.
     */
    private void write(final int slot, final long key, final long data) {
      final int base = baseOf(slot);
      words[base + CHECK] = key ^ data;
      words[base + DATA] = data;
    }

    /**
     * Increments the age counter for entry replacement decisions.
     */
    public synchronized void incrementAge() {
      currentAge = (byte) ((currentAge + 1) & AGE_MASK);
      if (currentAge == 0) {
        currentAge = 1;
      }
    }

    /**
     * Retrieves a transposition table entry for the given board hash.
     *
     * @param zobristHash The Zobrist hash of the board position.
     * @return A new entry holding the values of the matching slot, or {@code null} if no slot
     *     matches.
     */
    public TranspositionTable.Entry get(long zobristHash) {
      int index = (int) (zobristHash & mask) & ~1;

      final TranspositionTable.Entry entry = entryAt(index, zobristHash);
      return entry != null ? entry : entryAt(index + 1, zobristHash);
    }

    /**
     * Returns a new entry holding the values of the given slot if the slot holds the given key.
     *
     * @param slot The index of the slot to read.
     * @param zobristHash The Zobrist hash of the board position.
     * @return A new entry holding the slot's values, or {@code null} if the slot does not hold the
     *         key or the key is zero.
     */
    private TranspositionTable.Entry entryAt(final int slot, final long zobristHash) {
      final int base = baseOf(slot);
      final long data = words[base + DATA];
      if ((words[base + CHECK] ^ data) != zobristHash || zobristHash == 0) {
        return null;
      }
      TranspositionTable.Entry entry = new TranspositionTable.Entry();
      entry.score = Float.intBitsToFloat(scoreBitsOf(data));
      entry.depth = depthOf(data);
      entry.nodeType = nodeTypeOf(data);
      entry.moveCode = moveCodeOf(data);
      return entry;
    }

    /**
     * Stores a transposition table entry for the given board position. A store for a position a
     * slot of the bucket already holds updates that slot; a bound searched shallower than the
     * entry already in that slot leaves its score, depth and node type in place.
     *
     * @param zobristHash The Zobrist hash of the board position.
     * @param score The evaluation score for the position.
     * @param depth The search depth for the evaluation.
     * @param nodeType The type of node (exact, lower bound, upper bound).
     * @param moveCode The {@link MoveCode#tableCode code} of the best move found at the
     *                 position, or {@link TranspositionTable#NO_MOVE} if none was found.
     */
    public void store(long zobristHash, double score, int depth, byte nodeType, short moveCode) {
      int index = (int) (zobristHash & mask) & ~1;

      final byte age = currentAge;
      final int target = replacementSlot(index, zobristHash);

      final int base = baseOf(target);
      final long heldData = words[base + DATA];
      if ((words[base + CHECK] ^ heldData) == zobristHash
              && depthOf(heldData) > depth && nodeType != TranspositionTable.EXACT) {
        write(target, zobristHash, pack(scoreBitsOf(heldData), depthOf(heldData),
                nodeTypeOf(heldData), age, moveCodeOf(heldData)));
        return;
      }

      write(target, zobristHash,
              pack(Float.floatToRawIntBits((float) score), depth, nodeType, age, moveCode));
    }

    /**
     * Determines which slot of a bucket a store should be written to. A slot already holding the
     * key is taken over any other, so a key occupies at most one slot of its bucket. Otherwise an
     * empty slot is taken, then a slot left by an earlier search, then the shallower slot, an
     * exact entry being kept over a bound of the same depth.
     *
     * @param first The index of the bucket's first slot; the second slot follows it.
     * @param key The Zobrist hash of the new entry.
     * @return The index of the slot the store should be written to.
     */
    private int replacementSlot(final int first, final long key) {
      final int second = first + 1;
      final long firstKey = keyAt(first);
      final long secondKey = keyAt(second);
      if (firstKey == key) return first;
      if (secondKey == key) return second;
      if (firstKey == 0) return first;
      if (secondKey == 0) return second;

      final long firstData = dataAt(first);
      final long secondData = dataAt(second);
      final byte age = currentAge;
      final boolean firstIsStale = ageOf(firstData) != age;
      final boolean secondIsStale = ageOf(secondData) != age;
      if (firstIsStale != secondIsStale) {
        return firstIsStale ? first : second;
      }

      final short firstDepth = depthOf(firstData);
      final short secondDepth = depthOf(secondData);
      if (firstDepth != secondDepth) {
        return firstDepth < secondDepth ? first : second;
      }

      final boolean firstIsExact = nodeTypeOf(firstData) == TranspositionTable.EXACT;
      final boolean secondIsExact = nodeTypeOf(secondData) == TranspositionTable.EXACT;
      if (firstIsExact != secondIsExact) {
        return firstIsExact ? second : first;
      }

      return first;
    }
  }
}