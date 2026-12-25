package engine.search;

import engine.Alliance;
import engine.board.AttackDetector;
import engine.board.Board;
import engine.board.Move;
import engine.board.MoveCode;
import engine.board.MoveGenerator;
import engine.piece.Piece;
import engine.player.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;


/**
 * The search: an iterative deepening principal variation search with aspiration windows and a
 * quiescence search at its leaves, run on one or more threads that share a transposition table.
 * Every thread searches its own copy of the position. The calling thread's result is the one
 * returned, and the helper threads contribute only the entries they store in the table.
 * <p>
 * An engine keeps its transposition table and evaluation cache from one search to the next, and
 * each search thread keeps its own killer moves and {@link MoveHistory} tables from one search it
 * runs to the next; a thread ages its history tables at the start of each search. An engine
 * runs one search at a time, and {@link #shutdown()} ends it.
 * <p>
 * A position is scored zero when {@link Evaluation#isDrawnByMaterial}, by
 * {@link Evaluation#mopUpScore} when one side has a bare king against mating material, and
 * otherwise by the evaluation network. The search constants read through {@link Tunable} can be
 * set by system properties.
 *
 * @author Aaron Ho
 */
public class AlphaBeta {

  /**
   * The nodes the finished main search and helper iterations of the current search entered, as
   * {@link #getNodeCount()} returns them.
   */
  private final AtomicLong nodes = new AtomicLong(0);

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
   * The receiver of the report line built after each completed iteration of the main search,
   * which discards it unless {@link #setReportListener} has replaced it. It is called on the thread
   * running {@link #execute}.
   */
  private volatile Consumer<String> reportListener = report -> { };

  /**
   * The receiver of the {@link Iteration} record passed after each completed iteration of the main
   * search, or {@code null} if there is none. It is called on the thread running {@link #execute}.
   */
  private volatile Consumer<Iteration> iterationListener;

  /** The root score of the most recent search, from White's point of view. */
  private volatile int lastScore;

  /** The depth of the deepest iteration the most recent search finished. */
  private volatile int lastDepth;

  /** The selective depth of the best move's line in that iteration. */
  private volatile int lastSelectiveDepth;

  /** The principal variation of the move the most recent search returned, as packed moves. */
  private volatile int[] lastPrincipalVariation = NO_VARIATION;

  /** Whether {@link #requestStop()} has been called since {@link #clearStopRequest()} last was. */
  private volatile boolean stopRequested;

  /** Whether the running search has finished its first iteration. */
  private volatile boolean firstIterationFinished;

  /** The number of best root moves each iteration of the main search finds and reports. */
  private int multiPv = 1;

  /** The packed root moves a search chooses from, or none to choose from every legal move. */
  private int[] rootMoves = NO_EXCLUDED_MOVES;

  /**
   * Whether the search, the running one or the next, holds its limits, as {@link #setPondering}
   * describes.
   */
  private volatile boolean pondering;

  /**
   * The search state of each thread that searches for this engine. A thread's state is created on
   * its first search and kept for the life of the engine.
   */
  private final ThreadLocal<ThreadState> threadStates = ThreadLocal.withInitial(ThreadState::new);

  /** The number of search threads, including the thread that calls the search. */
  private final int threadCount;

  /**
   * Whether the current search has been stopped, by a limit or by {@link #shutdown()}. Every
   * search thread reads it.
   */
  private volatile boolean searchStopped;

  /** The pool of this engine's helper search threads. */
  private final ExecutorService searchThreadPool;

  /** The transposition table every search thread of this engine shares. */
  private final TranspositionTable transpositionTable;

  /** The cache of static evaluations every search thread of this engine shares. */
  private final EvaluationCache evaluationCache = new EvaluationCache();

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
     * or {@link AlphaBeta#NO_SCORE} for a node in check. A ply's entry is meaningful only for the
     * node on the current search path at that ply, which writes it before it searches any move.
     */
    final int[] staticEvals = new int[MAX_SEARCH_DEPTH];

    /**
     * The principal variation found below each ply as packed moves, starting with the move played
     * at that ply. Only nodes searched with an open window write a ply's row, and its entries are
     * meaningful only up to the length held for that ply in {@link #principalVariationLengths}.
     */
    final int[][] principalVariations = new int[MAX_SEARCH_DEPTH][MAX_SEARCH_DEPTH];

    /**
     * The number of moves held in each ply's row of {@link #principalVariations}. A node searched
     * with an open window sets the next ply's length to zero before it searches each move.
     */
    final int[] principalVariationLengths = new int[MAX_SEARCH_DEPTH];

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
     * The {@link MoveCode#tableCode codes} of the two most recent distinct moves that failed high
     * without capturing at each ply, the most recent first, with
     * {@link TranspositionTable#NO_MOVE} where none is held. They are kept from one search to the
     * next.
     */
    final short[][] killers = new short[2][MAX_SEARCH_DEPTH];

    /**
     * The history, continuation history and countermove tables the thread orders and reduces its
     * quiet moves by. They are kept from one search to the next and aged at the start of each.
     */
    final MoveHistory history = new MoveHistory();

    /** The move ordering the thread orders its moves with, which reads {@link #history}. */
    final MoveOrdering ordering = new MoveOrdering(history);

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
     * The {@link MoveHistory#pieceDestinationOf piece and destination} of the move made at each
     * ply of the current search path, or {@link MoveHistory#NO_PIECE_DESTINATION} where that ply
     * made a null move. A node writes its ply's entry before it makes each move or its null move.
     */
    final int[] movedPieces = new int[MAX_SEARCH_DEPTH];

    /** The depth of the root search the thread is running. */
    int rootDepth;

    /**
     * The nodes searched under each root move since the table was last cleared, indexed by
     * {@link #rootMoveSlot}. Only the main search clears it, at its start.
     */
    final long[] rootMoveNodes = new long[ROOT_MOVE_SLOTS];

    /** The nodes searched under all root moves since {@link #rootMoveNodes} was last cleared. */
    long rootNodes;

    /** Creates the state of a thread that has not searched yet. */
    private ThreadState() {
    }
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

  /** The node limit that lets a search run to the depth it was asked for. */
  public static final long UNLIMITED_NODES = Long.MAX_VALUE;

  /** The time limit in milliseconds that lets a search run to the depth it was asked for. */
  public static final long UNLIMITED_TIME = Long.MAX_VALUE;

  /** The deadline held by a search that is not under a time limit. */
  private static final long NO_DEADLINE = Long.MAX_VALUE;

  /** The principal variation of a search that found no move. */
  private static final int[] NO_VARIATION = new int[0];

  /** The root moves a search that leaves none out is given as left out. */
  private static final int[] NO_EXCLUDED_MOVES = new int[0];

  /** The order of an iteration's lines: highest score first, equal scores in search order. */
  private static final Comparator<RootResult> LINE_ORDER =
          Comparator.comparingInt(RootResult::score).reversed();

  /** The mask a node count is tested against to decide whether the clock is read. */
  private static final long TIME_CHECK_MASK = 1023;

  /**
   * The factors a soft time limit is multiplied by, indexed by the number of finished iterations
   * in a row that returned the same best move as the iteration before them. The last factor holds
   * for any longer run.
   */
  private static final double[] SOFT_TIME_SCALES = {
          1.5,
          Tunable.doubleValue("SOFT_TIME_SCALE_1", 1.2),
          Tunable.doubleValue("SOFT_TIME_SCALE_2", 1.0),
          Tunable.doubleValue("SOFT_TIME_SCALE_3", 0.85),
          Tunable.doubleValue("SOFT_TIME_SCALE_4", 0.75)
  };

  /**
   * The value the share of root nodes spent on the best move is subtracted from to give the factor
   * a soft time limit is multiplied by, before {@link #NODE_SHARE_FACTOR}.
   */
  private static final double NODE_SHARE_BASE = Tunable.doubleValue("NODE_SHARE_BASE", 1.5);

  /** The multiplier of the soft time limit factor computed from the best move's share of nodes. */
  private static final double NODE_SHARE_FACTOR = 1.0;

  /**
   * The factor a soft time limit is multiplied by, in place of every other factor, when the side
   * to move has only one legal move.
   */
  private static final double SINGLE_MOVE_SOFT_SCALE = 0.1;

  /** The number of distinct move table codes, the size of a root move node table. */
  private static final int ROOT_MOVE_SLOTS = 1 << 16;

  /** The number of plies the per ply arrays of a search thread hold. */
  private static final int MAX_SEARCH_DEPTH = 100;

  /** The ply at which a node is evaluated rather than searched, bounding search recursion. */
  private static final int MAX_PLY = MAX_SEARCH_DEPTH - 2;

  /** The transposition table size in megabytes used when a caller does not specify one. */
  private static final int DEFAULT_TABLE_SIZE_MB = 256;

  /** The greatest remaining depth at which a node is pruned by reverse futility. */
  private static final int FUTILITY_PRUNING_DEPTH = Tunable.intValue("FUTILITY_PRUNING_DEPTH", 6);

  /** The futility pruning margin per ply of remaining depth. */
  private static final int FUTILITY_MARGIN = Tunable.intValue("FUTILITY_MARGIN", 54);

  /** The number of parts a coefficient given in sixteenths divides one unit into. */
  private static final int SIXTEENTHS = 16;

  /** The amount the futility pruning margin of an improving node is lowered by. */
  private static final int FUTILITY_IMPROVING_MARGIN =
          Tunable.intValue("FUTILITY_IMPROVING_MARGIN", 54);

  /** The greatest remaining depth at which quiet moves late in the move order are pruned. */
  private static final int LATE_MOVE_PRUNING_DEPTH = Tunable.intValue("LATE_MOVE_PRUNING_DEPTH", 4);

  /**
   * The number of moves searched at a node, beyond {@link #LATE_MOVE_PRUNING_SCALE} times the
   * square of its remaining depth, after which late move pruning skips its quiet moves.
   */
  private static final int LATE_MOVE_PRUNING_BASE = Tunable.intValue("LATE_MOVE_PRUNING_BASE", 2);

  /**
   * The coefficient of the square of the remaining depth in the number of moves a node searches
   * before late move pruning skips its quiet moves, in sixteenths.
   */
  private static final int LATE_MOVE_PRUNING_SCALE =
          Tunable.intValue("LATE_MOVE_PRUNING_SCALE", 16);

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
  private static final int PROBCUT_MARGIN = Tunable.intValue("PROBCUT_MARGIN", 216);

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
  private static final int DOUBLE_EXTENSION_MARGIN =
          Tunable.intValue("DOUBLE_EXTENSION_MARGIN", 27);

  /** The most moves on one search path that may be searched two plies deeper. */
  private static final int MAX_DOUBLE_EXTENSIONS = Tunable.intValue("MAX_DOUBLE_EXTENSIONS", 5);

  /**
   * Whether the search counts what it does into the {@link SearchStatistics} of its thread, read
   * once from the system property {@value SearchStatistics#PROPERTY} when this class is loaded.
   */
  static final boolean COLLECT_STATISTICS = Boolean.getBoolean(SearchStatistics.PROPERTY);

  /** The width of a zero window, being the smallest score separation the search distinguishes. */
  private static final int ZERO_WINDOW = 1;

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

  /**
   * The quiet score above which a late quiet move is reduced by {@link #LMR_GOOD_HISTORY} less.
   */
  private static final int LATE_MOVE_REDUCTION_HISTORY_THRESHOLD =
          Tunable.intValue("LATE_MOVE_REDUCTION_HISTORY_THRESHOLD", 28);

  /** The number of parts of a ply a late move reduction is counted in. */
  private static final int LMR_UNITS = 1024;

  /**
   * The reduction added to a late quiet move at a node whose table move is a singular quiet move,
   * in {@link #LMR_UNITS} parts of a ply.
   */
  private static final int LMR_SINGULAR_QUIET = Tunable.intValue("LMR_SINGULAR_QUIET", 1024);

  /**
   * The reduction taken from a late quiet move whose quiet score is above
   * {@link #LATE_MOVE_REDUCTION_HISTORY_THRESHOLD}, in {@link #LMR_UNITS} parts of a ply.
   */
  private static final int LMR_GOOD_HISTORY = Tunable.intValue("LMR_GOOD_HISTORY", 1024);

  /**
   * The reduction taken from a late quiet move at an open-window node, in {@link #LMR_UNITS}
   * parts of a ply.
   */
  private static final int LMR_OPEN_WINDOW = Tunable.intValue("LMR_OPEN_WINDOW", 1024);

  /**
   * The late move reduction in {@link #LMR_UNITS} parts of a ply, rounded down, indexed by
   * remaining depth and then by move number, each counted from one and capped at the last index.
   */
  private static final int[][] LATE_MOVE_REDUCTIONS = new int[64][64];

  static {
    for (int depth = 1; depth < LATE_MOVE_REDUCTIONS.length; depth++) {
      for (int moveNumber = 1; moveNumber < LATE_MOVE_REDUCTIONS[depth].length; moveNumber++) {
        LATE_MOVE_REDUCTIONS[depth][moveNumber] = (int) Math.floor(LMR_UNITS
                * (LMR_BASE + Math.log(depth) * Math.log(moveNumber) / LMR_DIVISOR));
      }
    }
  }

  /**
   * The margin added to the static exchange score of a pawn capture when testing whether the
   * capture can raise the score of a quiescence node past its bound.
   */
  private static final int PAWN_CAPTURE_DELTA_MARGIN =
          Tunable.intValue("PAWN_CAPTURE_DELTA_MARGIN", 45);

  /**
   * The margin added to the static exchange score of a knight or bishop capture when testing
   * whether the capture can raise the score of a quiescence node past its bound.
   */
  private static final int MINOR_CAPTURE_DELTA_MARGIN =
          Tunable.intValue("MINOR_CAPTURE_DELTA_MARGIN", -23);

  /**
   * The margin added to the static exchange score of a rook capture when testing whether the
   * capture can raise the score of a quiescence node past its bound.
   */
  private static final int ROOK_CAPTURE_DELTA_MARGIN =
          Tunable.intValue("ROOK_CAPTURE_DELTA_MARGIN", -40);

  /** The greatest remaining depth at which a node is razored. */
  private static final int RAZOR_DEPTH = Tunable.intValue("RAZOR_DEPTH", 1);

  /**
   * The margin per ply of remaining depth by which the static evaluation of a node must fall below
   * alpha for the node to be razored.
   */
  private static final int RAZOR_MARGIN = Tunable.intValue("RAZOR_MARGIN", 159);

  /** The starting half-width of the aspiration window at the root. */
  private static final int ASPIRATION_WINDOW = Tunable.intValue("ASPIRATION_WINDOW", 42);

  /**
   * The static exchange score below which a capture is pruned, at shallow main search nodes and in
   * quiescence search.
   */
  private static final int SEE_PRUNING_THRESHOLD = Tunable.intValue("SEE_PRUNING_THRESHOLD", -96);

  /** The greatest remaining depth at which bad captures are pruned by static exchange score. */
  private static final int SEE_PRUNING_DEPTH = Tunable.intValue("SEE_PRUNING_DEPTH", 3);

  /**
   * The number of moves a node searches before it prunes the bad captures after them by static
   * exchange score.
   */
  private static final int SEE_PRUNING_MOVES = Tunable.intValue("SEE_PRUNING_MOVES", 0);

  /** The score of a checkmate delivered at the root, reduced by one for each ply to the mate. */
  public static final int MATE_VALUE = 1000000;

  /** A bound beyond every score, for a window that is open on that side. */
  private static final int INFINITE_SCORE = 1 << 29;

  /** A value that is never a score, standing for one that does not exist. */
  private static final int NO_SCORE = Integer.MIN_VALUE;

  /** The lowest magnitude at which a score is a checkmate score rather than an evaluation. */
  public static final int MATE_THRESHOLD = MATE_VALUE - MAX_SEARCH_DEPTH;

  /** The static exchange evaluator. */
  private final StaticExchangeEvaluator seeEvaluator = StaticExchangeEvaluator.get();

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
   * Returns the piece and destination of the move made the given number of plies before the node
   * at the given ply.
   *
   * @param state The state of the calling thread.
   * @param ply The ply of the node.
   * @param back How many plies earlier the move was made, one for the move that produced the node.
   * @return The piece and destination, or {@link MoveHistory#NO_PIECE_DESTINATION} if that ply
   *         made a null move or lies before the root.
   */
  private static int earlierMovedPiece(final ThreadState state, final int ply, final int back) {
    return ply >= back ? state.movedPieces[ply - back] : MoveHistory.NO_PIECE_DESTINATION;
  }

  /**
   * Creates an engine with a transposition table of the default size and one search thread per
   * available processor.
   */
  public AlphaBeta() {
    this(DEFAULT_TABLE_SIZE_MB, Runtime.getRuntime().availableProcessors());
  }

  /**
   * Creates an engine with the given transposition table size and search thread count. The count
   * includes the thread that calls {@link #execute}, so a count of one searches on the calling
   * thread alone; only then does a search of a position give the same result every time. The
   * table is allocated here and serves every search this engine runs.
   *
   * @param tableSizeMB The size of the transposition table in megabytes, at least one.
   * @param threadCount The number of search threads, at least one.
   * @throws IllegalArgumentException If the requested table size or thread count is less than one.
   */
  public AlphaBeta(final int tableSizeMB, final int threadCount) {
    if (tableSizeMB < 1) {
      throw new IllegalArgumentException(
              "The transposition table needs at least one megabyte, requested " + tableSizeMB);
    }
    if (threadCount < 1) {
      throw new IllegalArgumentException(
              "The search needs at least one thread, requested " + threadCount);
    }
    this.threadCount = threadCount;
    this.searchThreadPool = Executors.newFixedThreadPool(Math.max(1, threadCount - 1));
    this.transpositionTable = new TranspositionTable(tableSizeMB);
  }

  /**
   * Returns the engine's name.
   *
   * @return "StockAB with Lazy SMP".
   */
  @Override
  public String toString() {
    return "StockAB with Lazy SMP";
  }

  /**
   * Searches the given position to the given depth with no node or time limit, as
   * {@link #execute(Board, int, long, long, long)} does.
   *
   * @param board The position to search, which is left unchanged.
   * @param searchDepth The depth of the last iteration.
   * @return The best move found, or the null move if the side to move has no legal move.
   */
  public Move execute(final Board board, final int searchDepth) {
    return execute(board, searchDepth, UNLIMITED_NODES);
  }

  /**
   * Searches the given position to the given depth under a node limit and no time limit, as
   * {@link #execute(Board, int, long, long, long)} does.
   *
   * @param board The position to search, which is left unchanged.
   * @param searchDepth The depth of the last iteration.
   * @param nodeLimit The number of nodes the calling thread may enter before the search is
   *                  stopped, or {@link #UNLIMITED_NODES}.
   * @return The best move found, or the null move if the side to move has no legal move.
   */
  public Move execute(final Board board, final int searchDepth, final long nodeLimit) {
    return execute(board, searchDepth, nodeLimit, UNLIMITED_TIME);
  }

  /**
   * Searches the given position to the given depth under a node limit and one time limit, as
   * {@link #execute(Board, int, long, long, long)} does with both of its time limits equal.
   *
   * @param board The position to search, which is left unchanged.
   * @param searchDepth The depth of the last iteration.
   * @param nodeLimit The number of nodes the calling thread may enter before the search is
   *                  stopped, or {@link #UNLIMITED_NODES}.
   * @param timeLimitMillis The milliseconds to search for before the search is stopped, or
   *                        {@link #UNLIMITED_TIME}.
   * @return The best move found, or the null move if the side to move has no legal move.
   */
  public Move execute(final Board board, final int searchDepth, final long nodeLimit,
                      final long timeLimitMillis) {
    return execute(board, searchDepth, nodeLimit, timeLimitMillis, timeLimitMillis);
  }

  /**
   * Searches the given position by iterative deepening, from depth one to the given depth, and
   * returns the best move found. The board is left unchanged: every thread searches a copy.
   * <p>
   * The calling thread is the main search thread and its result is the one returned. Every other
   * search thread runs its own iterative deepening over its own copy of the position and its
   * results are discarded, so those threads contribute only the entries they leave in the shared
   * transposition table. They are stopped as soon as the main search finishes, and this method
   * does not return until they have. It must not be called while another call on the same engine
   * is running.
   * <p>
   * The node limit counts the nodes the calling thread enters, main search and quiescence, so the
   * helper threads search further nodes beyond it. A search that reaches the node limit or the
   * time limit is stopped where it stands. If the
   * iteration it was in the middle of finished searching a root move whose score landed inside
   * that iteration's window, the move and score returned are that iteration's best so far;
   * otherwise they are those of the deepest iteration that finished. The first iteration is held
   * to neither limit nor to {@link #requestStop()}, so a finished iteration always exists. A stop
   * request ends the search as a limit does. When the soft time limit is shorter
   * than the time limit, no further iteration is started once the soft time limit, multiplied by a
   * factor from {@link #SOFT_TIME_SCALES} and by {@link #NODE_SHARE_BASE} less the best move's
   * share of the root nodes searched so far, times {@link #NODE_SHARE_FACTOR}, has passed. The
   * first factor shrinks as more finished iterations in a row return the same best move, and the
   * second as more of the search is spent on that move. When the search has only one legal move to
   * choose from, the soft time limit is multiplied by {@link #SINGLE_MOVE_SOFT_SCALE} alone.
   * <p>
   * The clock is not read at every node, so a search under a time limit runs somewhat past its
   * deadline rather than stopping on it.
   * <p>
   * While {@link #setPondering} holds the search, neither the node limit nor either time limit
   * stops it, and it ends only at the last iteration or on a stop request. Once the hold is lifted
   * the limits apply as they would have from the start of the search: one already reached stops
   * the search where it stands as soon as the main search next reads the clock, and so does a soft
   * time limit that passed at the end of an iteration while the search was held.
   * <p>
   * When {@link #setRootMoves} has named moves, every thread searches only those moves at the root.
   * The positions below the root are searched in full.
   * <p>
   * When {@link #setMultiPv} has set more than one line, each iteration of the main search, once
   * it has found its best move, searches the root again for each further line, leaving out the
   * moves the iteration's earlier lines chose. There are no more lines than the search has legal
   * moves to choose from. From depth four a further line is searched with an aspiration window
   * centred on the score of the line in the same place in the previous iteration. The finished
   * lines are then ordered by score, highest first and equal scores in the order they were
   * searched, so a further line that outscores the first takes its place. The move and score
   * returned, the time management and the move history follow the first line after ordering, though
   * the best move's share of the root nodes counts the nodes of every line. An iteration stopped
   * during a further line is not counted as finished, and the move it found first is returned as
   * the best so far.
   * <p>
   * After each finished iteration the main search passes a report line to the
   * {@link #setReportListener report listener} and an {@link Iteration} record for each line, in
   * order, to the {@link #setIterationListener iteration listener} if one is set.
   *
   * @param board The position to search, which is left unchanged.
   * @param searchDepth The depth of the last iteration.
   * @param nodeLimit The number of nodes the calling thread may enter before the search is
   *                  stopped, or {@link #UNLIMITED_NODES}.
   * @param softTimeLimitMillis The milliseconds after which no further iteration is started,
   *                            before it is scaled by the stability of the best move, or
   *                            {@link #UNLIMITED_TIME} to start iterations until another limit
   *                            ends the search.
   * @param timeLimitMillis The milliseconds to search for before the search is stopped, or
   *                        {@link #UNLIMITED_TIME}.
   * @return The best move found, or the null move if the search has no legal move to choose from.
   */
  public Move execute(final Board board, final int searchDepth, final long nodeLimit,
                      final long softTimeLimitMillis, final long timeLimitMillis) {
    final long startTime = System.currentTimeMillis();
    final long searchStart = System.nanoTime();
    final long deadline = deadlineOf(timeLimitMillis);
    final boolean softLimited = softTimeLimitMillis < timeLimitMillis;
    final int[] unlistedMoves = unlistedRootMoves(board);
    final int unlistedCount = unlistedMoves.length;
    final boolean singleMove = softLimited && legalMoveCount(board, unlistedMoves) == 1;
    int bestMove = MoveCode.NONE;
    int[] bestVariation = NO_VARIATION;
    int bestScore = 0;
    int bestDepth = 0;
    int bestSelectiveDepth = 0;
    int stableIterations = 0;
    final int lines = this.multiPv == 1 ? 1 : Math.max(1,
            Math.min(this.multiPv, legalMoveCount(board, unlistedMoves)));
    final RootResult[] lineResults = new RootResult[lines];
    final int[] excludedMoves = Arrays.copyOf(unlistedMoves, unlistedCount + lines);

    this.searchStopped = false;
    this.nodes.set(0);
    this.transpositionTable.incrementAge();

    this.cacheHits.set(0);
    this.cacheMisses.set(0);

    final Board mainBoard = board.copy();
    final long rootHash = mainBoard.getZobristHash();
    final List<Future<?>> helpers = startHelperSearches(board, searchDepth, unlistedMoves);

    final SearchStats stats = new SearchStats();
    final ThreadState mainState = this.threadStates.get();
    mainState.history.age();
    mainState.stats = stats;
    Arrays.fill(mainState.rootMoveNodes, 0L);
    mainState.rootNodes = 0;

    try {
      for (int currentDepth = 1; currentDepth <= searchDepth && !searchStopped; currentDepth++) {
        stats.nodeLimit = currentDepth == 1 ? UNLIMITED_NODES : nodeLimit;
        stats.deadline = currentDepth == 1 ? NO_DEADLINE : deadline;

        final long iterationStart = stats.nodes;
        final RootResult result = currentDepth >= 4 ?
                searchRootAspirationWindow(mainBoard, currentDepth, bestMove, bestScore,
                        excludedMoves, unlistedCount) :
                searchRoot(mainBoard, currentDepth, -INFINITE_SCORE, INFINITE_SCORE, bestMove,
                        excludedMoves, unlistedCount);
        if (COLLECT_STATISTICS) {
          final long iterationNodes = stats.nodes - iterationStart;
          if (searchStopped) {
            statistics().iterationStopped(iterationNodes);
          } else {
            statistics().iterationFinished(currentDepth, iterationNodes);
          }
        }

        if (result.move() == MoveCode.NONE) {
          break;
        }

        lineResults[0] = result;
        for (int line = 1; line < lines && !this.searchStopped; line++) {
          excludedMoves[unlistedCount + line - 1] = lineResults[line - 1].move();
          final RootResult previous = lineResults[line];
          final int previousMove = previous == null ? MoveCode.NONE : previous.move();
          final RootResult lineResult = currentDepth >= 4 && previous != null ?
                  searchRootAspirationWindow(mainBoard, currentDepth, previousMove,
                          previous.score(), excludedMoves, unlistedCount + line) :
                  searchRoot(mainBoard, currentDepth, -INFINITE_SCORE, INFINITE_SCORE,
                          previousMove, excludedMoves, unlistedCount + line);
          if (!this.searchStopped) {
            lineResults[line] = lineResult;
          }
        }
        if (lines > 1 && !this.searchStopped) {
          Arrays.sort(lineResults, 0, lines, LINE_ORDER);
        }

        final RootResult best = lineResults[0];
        final boolean sameMove = best.move() == bestMove;
        bestMove = best.move();
        bestVariation = best.principalVariation();
        bestScore = best.score();

        if (searchStopped) {
          break;
        }

        bestDepth = currentDepth;
        bestSelectiveDepth = best.selectiveDepth();
        stableIterations = sameMove ? stableIterations + 1 : 0;

        if (currentDepth == 1) {
          this.firstIterationFinished = true;
          if (this.stopRequested) {
            this.searchStopped = true;
          }
        }

        mainState.history.recordHistory(mainBoard, bestMove, currentDepth);

        final long totalNodes = this.nodes.get() + stats.nodes;
        final long executionTime = System.currentTimeMillis() - startTime;
        final String report = String.format(
                "%s | depth = %d | nodes = %d | time = %.2f sec | nps = %.2f | %s",
                toMove(mainBoard, bestMove), currentDepth, totalNodes,
                executionTime / 1000.0,
                totalNodes / (executionTime / 1000.0),
                EvaluationCache.describe(this.cacheHits.get() + stats.cacheHits,
                        this.cacheMisses.get() + stats.cacheMisses));

        this.reportListener.accept(report);

        final Consumer<Iteration> listener = this.iterationListener;
        if (listener != null) {
          listener.accept(new Iteration(currentDepth, bestSelectiveDepth, 1, bestScore, totalNodes,
                  executionTime, extendedVariation(mainBoard, bestVariation, currentDepth)));
          for (int line = 1; line < lines; line++) {
            listener.accept(new Iteration(currentDepth, lineResults[line].selectiveDepth(),
                    line + 1, lineResults[line].score(), totalNodes, executionTime,
                    extendedVariation(mainBoard, lineResults[line].principalVariation(),
                            currentDepth)));
          }
        }

        if (softLimited) {
          final double bestMoveShare =
                  (double) mainState.rootMoveNodes[rootMoveSlot(bestMove)] /
                  Math.max(1, mainState.rootNodes);
          final double scale = singleMove ? SINGLE_MOVE_SOFT_SCALE :
                  SOFT_TIME_SCALES[Math.min(stableIterations, SOFT_TIME_SCALES.length - 1)] *
                  (NODE_SHARE_BASE - bestMoveShare) * NODE_SHARE_FACTOR;
          final long softLimitNanos = (long) (softTimeLimitMillis * 1_000_000L * scale);
          if (System.nanoTime() - searchStart >= softLimitNanos) {
            if (!this.pondering) {
              break;
            }
            stats.softLimitPassed = true;
          }
        }
      }
    } finally {
      this.firstIterationFinished = false;
      stopHelperSearches(helpers);
      addCounts(stats);
    }

    assert mainBoard.getZobristHash() == rootHash :
            "The main search left its board somewhere other than the root position.";

    this.lastScore = mainBoard.currentPlayer().getAlliance().isWhite() ? bestScore : -bestScore;
    this.lastDepth = bestDepth;
    this.lastSelectiveDepth = bestSelectiveDepth;
    this.lastPrincipalVariation =
            extendedVariation(mainBoard, bestVariation, Math.max(1, bestDepth));

    if (COLLECT_STATISTICS) {
      statistics().searchFinished(bestDepth, System.currentTimeMillis() - startTime,
              stats.nodes);
    }

    return toMove(board, bestMove);
  }

  /**
   * Returns the moves of the side to move that {@link #setRootMoves} did not name.
   *
   * @param board The root position. It is left unchanged.
   * @return The packed moves, which may leave the mover in check, or none if no moves were named.
   */
  private int[] unlistedRootMoves(final Board board) {
    if (this.rootMoves.length == 0) {
      return NO_EXCLUDED_MOVES;
    }
    final int[] moves = new int[MoveGenerator.MAX_MOVES];
    final int count = MoveGenerator.generate(board, board.currentPlayer().getAlliance(), moves);
    return Arrays.stream(moves, 0, count)
            .filter(move -> Arrays.stream(this.rootMoves).noneMatch(listed -> listed == move))
            .toArray();
  }

  /**
   * Returns the number of legal moves the side to move has, apart from the given ones.
   *
   * @param board The position to count the moves of. It is left unchanged.
   * @param excludedMoves The packed moves not to count.
   * @return The number of legal moves.
   */
  private static int legalMoveCount(final Board board, final int[] excludedMoves) {
    final int[] moves = new int[MoveGenerator.MAX_MOVES];
    final int count = MoveGenerator.generate(board, board.currentPlayer().getAlliance(), moves);
    int legal = 0;
    for (int i = 0; i < count; i++) {
      if (board.isLegal(moves[i]) && !isExcluded(moves[i], excludedMoves, excludedMoves.length)) {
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
    for (final Move candidate : board.currentPlayer().getPseudoLegalMoves()) {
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
   * under, or has passed the soft time limit while the search was held, and the search is no longer
   * held by {@link #setPondering}. The clock and the soft time limit are read only on the node
   * counts the check mask selects, so a deadline is noticed a little after it passes.
   *
   * @param stats The statistics of the calling thread, holding its limits and its node count.
   * @return {@code true} if the search should be stopped.
   */
  private boolean limitReached(final SearchStats stats) {
    if (stats.nodes >= stats.nodeLimit) {
      return !this.pondering;
    }
    if ((stats.nodes & TIME_CHECK_MASK) != 0) {
      return false;
    }
    return (stats.softLimitPassed || System.nanoTime() >= stats.deadline) && !this.pondering;
  }

  /**
   * Starts a search thread for every search thread this engine owns beyond the calling one. Each
   * is given its own copy of the position, taken here on the calling thread.
   *
   * @param board The root board position.
   * @param searchDepth The maximum depth for iterative deepening on this search.
   * @param excludedMoves The packed root moves to leave out, which must not change while the
   *                      searches run.
   * @return The futures of the started searches, empty if this engine searches on one thread.
   */
  private List<Future<?>> startHelperSearches(final Board board, final int searchDepth,
                                              final int[] excludedMoves) {
    final List<Future<?>> helpers = new ArrayList<>();
    for (int helperId = 1; helperId < this.threadCount; helperId++) {
      final int id = helperId;
      final Board helperBoard = board.copy();
      helpers.add(this.searchThreadPool.submit(
              () -> runHelperSearch(helperBoard, searchDepth, id, excludedMoves)));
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
   * Ages the calling thread's history tables, then runs one helper's iterative deepening over
   * its own copy of the position with a full window at every depth, discarding the moves it finds.
   * Odd-numbered helpers start at depth two and the others at depth one, and no helper searches
   * past the depth the main search was asked for.
   *
   * @param board The helper's private copy of the root position.
   * @param searchDepth The maximum depth for iterative deepening on this search.
   * @param helperId The helper's number, counted from one.
   * @param excludedMoves The packed root moves to leave out.
   */
  private void runHelperSearch(final Board board, final int searchDepth, final int helperId,
                               final int[] excludedMoves) {
    final long rootHash = board.getZobristHash();
    int bestMove = MoveCode.NONE;
    this.threadStates.get().history.age();

    for (int depth = 1 + (helperId % 2); depth <= searchDepth && !searchStopped; depth++) {
      final SearchStats stats = new SearchStats();
      this.threadStates.get().stats = stats;
      try {
        bestMove = searchRoot(board, depth, -INFINITE_SCORE, INFINITE_SCORE, bestMove,
                excludedMoves, excludedMoves.length).move();
      } finally {
        addCounts(stats);
      }
    }

    assert board.getZobristHash() == rootHash :
            "Helper search left its board somewhere other than the root position.";
  }

  /**
   * Stops any search running and shuts down this engine's helper search threads. The engine must
   * not search after this is called.
   */
  public void shutdown() {
    this.searchStopped = true;
    this.searchThreadPool.shutdown();
  }

  /**
   * Asks the running search, or the next one if none is running, to stop. A search that has
   * finished its first iteration is stopped where it stands, as a limit stops it; one that has not
   * is stopped as soon as its first iteration finishes, so the search still returns a move. The
   * request holds, for every search started after it, until {@link #clearStopRequest()} is called.
   * It may be called from any thread.
   */
  public void requestStop() {
    this.stopRequested = true;
    if (this.firstIterationFinished) {
      this.searchStopped = true;
    }
  }

  /**
   * Withdraws a stop requested through {@link #requestStop()}. Calling it while a search runs does
   * not restart a search already stopped.
   */
  public void clearStopRequest() {
    this.stopRequested = false;
  }

  /**
   * Sets the receiver of the {@link Iteration} record passed after each completed iteration of the
   * main search, replacing any receiver set before. It is called on the thread running
   * {@link #execute}, after the {@link #setReportListener report listener}.
   *
   * @param listener The receiver of the iteration records.
   */
  public void setIterationListener(final Consumer<Iteration> listener) {
    this.iterationListener = Objects.requireNonNull(listener);
  }

  /**
   * Sets the number of lines each iteration of the main search finds, as
   * {@link #execute(Board, int, long, long, long)} describes them, from the next search on. It must
   * not be called while a search runs.
   *
   * @param lines The number of lines, at least one. One is the default and searches for the best
   *              move alone.
   * @throws IllegalArgumentException If the number is less than one.
   */
  public void setMultiPv(final int lines) {
    if (lines < 1) {
      throw new IllegalArgumentException("A search needs at least one line, requested " + lines);
    }
    this.multiPv = lines;
  }

  /**
   * Sets the root moves a search chooses from, as
   * {@link #execute(Board, int, long, long, long)} describes them, from the next search on. It must
   * not be called while a search runs.
   *
   * @param moves The moves, each a legal move of every position searched until this is called
   *              again, or none, the default, to choose from every legal move.
   */
  public void setRootMoves(final List<Move> moves) {
    this.rootMoves = moves.stream().mapToInt(MoveCode::of).toArray();
  }

  /**
   * Holds the search's limits, or lifts the hold. While a search is held, as one that ponders on
   * the opponent's expected reply is, its node and time limits do not stop it, as
   * {@link #execute(Board, int, long, long, long)} describes; lifting the hold lets them apply,
   * counted from the start of the search. The setting holds for the running search and for every
   * search after it until it is changed. It may be called from any thread.
   *
   * @param hold {@code true} to hold the limits, {@code false} to let them apply.
   */
  public void setPondering(final boolean hold) {
    this.pondering = hold;
  }

  /**
   * Returns the principal variation of the move the most recent search returned, starting with
   * that move: the line the main search found below it at the open window searches that gave it
   * its score. Where that line ends before the depth the search finished, as at a transposition
   * table cutoff or the quiescence search, it is continued from the transposition table up to
   * that depth, as far as the table holds legal moves.
   *
   * @return The packed moves of the variation, empty if the search returned no move.
   */
  public int[] getLastPrincipalVariation() {
    return this.lastPrincipalVariation.clone();
  }

  /**
   * Returns a principal variation continued from the transposition table: the given line,
   * followed, while the result holds fewer than the given number of moves, by the move stored for
   * the position the result reaches, for as long as that move is legal there. The continuation
   * ends at a position with no stored move or a stored move that is not legal, or at a position
   * already reached on the line. A line that already holds that many moves, or none, is returned
   * as a copy.
   *
   * @param board The root position, which is left unchanged.
   * @param variation The packed moves of a legal line from the root position.
   * @param length The number of moves up to which the line is continued.
   * @return The packed moves of the line and its continuation, in a new array.
   */
  private int[] extendedVariation(final Board board, final int[] variation, final int length) {
    if (variation.length == 0 || variation.length >= length) {
      return variation.clone();
    }
    final Board line = board.copy();
    final int[] extended = Arrays.copyOf(variation, length);
    final long[] reached = new long[length + 1];
    final int[] moves = new int[MoveGenerator.MAX_MOVES];
    reached[0] = line.getZobristHash();
    for (int i = 0; i < variation.length; i++) {
      line.makeMove(variation[i]);
      reached[i + 1] = line.getZobristHash();
    }
    int count = variation.length;
    while (count < length && indexOfHash(reached, count, reached[count]) < 0) {
      final TranspositionTable.Entry entry = this.transpositionTable.get(reached[count]);
      if (entry == null || entry.moveCode == TranspositionTable.NO_MOVE) {
        break;
      }
      final int generated = MoveGenerator.generate(line, line.currentPlayer().getAlliance(),
              moves);
      final int index = MoveOrdering.indexOfMoveCode(moves, generated, entry.moveCode);
      if (index < 0 || !line.isLegal(moves[index])) {
        break;
      }
      line.makeMove(moves[index]);
      extended[count++] = moves[index];
      reached[count] = line.getZobristHash();
    }
    return Arrays.copyOf(extended, count);
  }

  /**
   * Returns the index of a hash among the first entries of an array.
   *
   * @param hashes The hashes to search.
   * @param count The number of leading entries to search.
   * @param hash The hash to find.
   * @return The index of the hash, or -1 if none of those entries holds it.
   */
  private static int indexOfHash(final long[] hashes, final int count, final long hash) {
    for (int i = 0; i < count; i++) {
      if (hashes[i] == hash) {
        return i;
      }
    }
    return -1;
  }

  /**
   * The outcome of one completed iteration of the main search, as passed to the
   * {@link #setIterationListener iteration listener}.
   *
   * @param depth The depth of the iteration.
   * @param selectiveDepth The greatest number of plies from the root at which the calling thread
   *                       entered a node in the last root search for the line. It can be less than
   *                       the depth.
   * @param line The line the record reports, counted from one, as
   *             {@link #execute(Board, int, long, long, long)} describes the lines. The first line
   *             holds the iteration's best move.
   * @param score The root score of the line from the point of view of the side to move.
   * @param nodes The nodes the search has entered so far, counting every thread that took part.
   * @param millis The milliseconds since the search started.
   * @param principalVariation The packed moves of the line, starting with its root move, as
   *                           {@link #getLastPrincipalVariation()} describes such a line. The
   *                           receiver owns the array.
   */
  public record Iteration(int depth, int selectiveDepth, int line, int score, long nodes,
                          long millis, int[] principalVariation) {
  }

  /**
   * Sets the receiver of the report line built after each completed iteration of the main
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
  public int getLastScore() {
    return this.lastScore;
  }

  /**
   * Returns the depth of the deepest iteration the most recent search finished. An iteration a
   * limit stopped is not counted, and the depth is the one the calling thread reached rather than
   * the one any helper thread reached.
   *
   * @return The depth the last search finished, or zero if it finished no iteration.
   */
  public int getLastDepth() {
    return this.lastDepth;
  }

  /**
   * Returns the {@link Iteration#selectiveDepth selective depth} of the best move's line in the
   * deepest iteration the most recent search finished.
   *
   * @return The selective depth, or zero if the last search finished no iteration.
   */
  public int getLastSelectiveDepth() {
    return this.lastSelectiveDepth;
  }

  /**
   * Returns the number of nodes the most recent search entered, main search and quiescence,
   * counting every thread that took part in it. The count is reset at the start of each search.
   *
   * @return The number of nodes the last search entered.
   */
  public long getNodeCount() {
    return this.nodes.get();
  }

  /**
   * Returns how much of the transposition table holds entries stored by the current search, or by
   * the last one if none is running, estimated from a sample of the table. Entries left by earlier
   * searches are not counted. It may be called while a search runs.
   *
   * @return The share of the table, in thousandths.
   */
  public int getTableUse() {
    return this.transpositionTable.permilleUsed();
  }

  /**
   * Adds the node count and evaluation cache counts of a finished search or helper iteration to
   * the counts of the current search.
   *
   * @param stats The statistics of the finished search or iteration.
   */
  private void addCounts(final SearchStats stats) {
    this.nodes.addAndGet(stats.nodes);
    this.cacheHits.addAndGet(stats.cacheHits);
    this.cacheMisses.addAndGet(stats.cacheMisses);
  }

  /**
   * Returns the static evaluation of a position, from the evaluation cache if it holds the
   * position and otherwise computed and stored there: zero for a position
   * {@link Evaluation#isDrawnByMaterial}, the {@link Evaluation#mopUpScore} of a bare king ending,
   * and otherwise the evaluation network's score. The lookup is counted as a hit or a miss in the
   * given statistics.
   *
   * @param stats The statistics of the calling thread's search.
   * @param board The board position to evaluate.
   * @return The evaluation score for the board position, from White's point of view.
   */
  private int getCachedEvaluation(final SearchStats stats, final Board board) {
    final long zobristHash = board.getZobristHash();
    final int cachedScore = this.evaluationCache.probe(zobristHash);
    if (cachedScore != EvaluationCache.MISS) {
      stats.cacheHits++;
      return cachedScore;
    }
    stats.cacheMisses++;

    int score = 0;
    if (!Evaluation.isDrawnByMaterial(board)) {
      score = Evaluation.mopUpScore(board);
      if (score == Evaluation.NO_MOP_UP) {
        final int networkScore = board.evaluateNetwork();
        score = board.currentPlayer().getAlliance().isWhite() ? networkScore : -networkScore;
      }
    }
    this.evaluationCache.store(zobristHash, score);
    return score;
  }

  /**
   * Searches the root with a narrow window centered on the score of the previous iteration. A
   * search whose score reaches or passes a bound is discarded and repeated with that bound moved
   * to infinity. If the repeated search fails on the other bound, the root is searched again with
   * a full window. A checkmate score from the previous iteration is never narrowed. Scores are from
   * the point of view of the side to move at the root. Every search leaves out the given moves, as
   * {@link #searchRoot} does.
   *
   * @param board The board this search thread owns, in the root position.
   * @param depth The current search depth.
   * @param previousBestMove The packed best move from the previous iteration.
   * @param previousScore The root score from the previous iteration.
   * @param excludedMoves The packed root moves to leave out, in the leading entries.
   * @param excludedCount The number of leading entries of the excluded moves to read.
   * @return The best move found and its score. If the search was stopped, this is the best move of
   *         the attempt that was stopped, which is {@link MoveCode#NONE} if no root move searched
   *         in that attempt scored inside its window.
   */
  private RootResult searchRootAspirationWindow(final Board board, final int depth,
                                                final int previousBestMove,
                                                final int previousScore,
                                                final int[] excludedMoves,
                                                final int excludedCount) {
    if (Math.abs(previousScore) >= MATE_THRESHOLD) {
      return searchRoot(board, depth, -INFINITE_SCORE, INFINITE_SCORE, previousBestMove,
              excludedMoves, excludedCount);
    }

    int alpha = previousScore - ASPIRATION_WINDOW;
    int beta = previousScore + ASPIRATION_WINDOW;

    if (COLLECT_STATISTICS) {
      statistics().aspirationStarted();
    }
    for (int attempt = 0; attempt < 2; attempt++) {
      final long attemptStart = COLLECT_STATISTICS ? threadStates.get().stats.nodes : 0;
      final RootResult result = searchRoot(board, depth, alpha, beta, previousBestMove,
              excludedMoves, excludedCount);
      if (COLLECT_STATISTICS) {
        final boolean settled = this.searchStopped;
        statistics().aspirationAttempt(threadStates.get().stats.nodes - attemptStart,
                !settled && result.score() <= alpha, !settled && result.score() >= beta);
      }

      if (this.searchStopped) {
        return result;
      } if (result.score() > alpha && result.score() < beta) {
        return result;
      }

      if (result.score() <= alpha) {
        alpha = -INFINITE_SCORE;
      } else {
        beta = INFINITE_SCORE;
      }
    }

    if (COLLECT_STATISTICS) {
      statistics().aspirationFullWindow();
      final long attemptStart = threadStates.get().stats.nodes;
      final RootResult result =
              searchRoot(board, depth, -INFINITE_SCORE, INFINITE_SCORE, previousBestMove,
                      excludedMoves, excludedCount);
      statistics().aspirationAttempt(threadStates.get().stats.nodes - attemptStart,
              false, false);
      return result;
    }
    return searchRoot(board, depth, -INFINITE_SCORE, INFINITE_SCORE, previousBestMove,
            excludedMoves, excludedCount);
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
   * to move at the root. The given root moves are left out, as if they were not legal.
   *
   * @param board The board this search thread owns, in the root position. It is left in that
   *              position when this method returns.
   * @param depth The current search depth.
   * @param alpha The alpha bound for alpha-beta search.
   * @param beta The beta bound for alpha-beta search.
   * @param previousBestMove The packed best move from the previous iteration, or
   *                         {@link MoveCode#NONE}.
   * @param excludedMoves The packed root moves to leave out, in the leading entries.
   * @param excludedCount The number of leading entries of the excluded moves to read.
   * @return The best move found and its score.
   */
  private RootResult searchRoot(final Board board, final int depth, final int alpha,
                                final int beta, final int previousBestMove,
                                final int[] excludedMoves, final int excludedCount) {
    final ThreadState state = threadStates.get();
    final int[] rootMoves = state.ordering.orderRootMoves(board);

    if (rootMoves.length == 0) {
      return new RootResult(MoveCode.NONE, 0, NO_VARIATION, 0);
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

    state.rootDepth = depth;
    state.stats.selectiveDepth = 0;
    state.staticEvals[0] = board.currentPlayer().isInCheck() ? NO_SCORE :
            evaluateForSideToMove(state.stats, board);

    int bestMove = MoveCode.NONE;
    int bestScore = alpha;
    int[] bestVariation = NO_VARIATION;
    boolean firstMove = true;

    for (final int move : rootMoves) {
      if (searchStopped) {
        break;
      }
      if (isExcluded(move, excludedMoves, excludedCount)) {
        continue;
      }

      state.principalVariationLengths[1] = 0;
      state.movedPieces[0] = MoveHistory.pieceDestinationOf(board, move);
      board.makeMove(move);
      if (board.currentPlayer().getOpponent().isInCheck()) {
        board.unmakeMove(move);
        continue;
      }

      final long nodesBefore = state.stats.nodes;
      int score;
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
      final long moveNodes = state.stats.nodes - nodesBefore;
      state.rootMoveNodes[rootMoveSlot(move)] += moveNodes;
      state.rootNodes += moveNodes;
      firstMove = false;

      if (searchStopped) {
        break;
      }

      if (score > bestScore) {
        bestScore = score;
        bestMove = move;
        final int childLength = state.principalVariationLengths[1];
        bestVariation = new int[childLength + 1];
        bestVariation[0] = move;
        System.arraycopy(state.principalVariations[1], 0, bestVariation, 1, childLength);

        if (bestScore >= beta) {
          state.history.recordCounterMove(board, move);
          break;
        }
      }
    }

    return new RootResult(bestMove, bestScore, bestVariation, state.stats.selectiveDepth);
  }

  /**
   * The move a root search chose, the score it was given, and the line it leads.
   *
   * @param move The packed best root move found, or {@link MoveCode#NONE}.
   * @param score The score of that move, from the point of view of the side to move at the root.
   * @param principalVariation The packed moves of the line the search found best, starting with
   *                           the move, or empty if the move is {@link MoveCode#NONE}. A move
   *                           that reached the far bound without a search against the open
   *                           window carries no more of the line than itself.
   * @param selectiveDepth The greatest ply at which the search entered a node.
   */
  private record RootResult(int move, int score, int[] principalVariation, int selectiveDepth) {
  }

  /**
   * Returns the slot of a root move's node count: its transposition table code read as an unsigned
   * number, below {@link #ROOT_MOVE_SLOTS}.
   *
   * @param move The packed root move.
   * @return The slot.
   */
  private static int rootMoveSlot(final int move) {
    return MoveCode.tableCode(move) & 0xFFFF;
  }

  /**
   * Returns whether a packed move is among the leading entries of an array.
   *
   * @param move The packed move.
   * @param excludedMoves The packed moves to look among.
   * @param excludedCount The number of leading entries to read.
   * @return {@code true} if one of those entries equals the move.
   */
  private static boolean isExcluded(final int move, final int[] excludedMoves,
                                    final int excludedCount) {
    for (int i = 0; i < excludedCount; i++) {
      if (excludedMoves[i] == move) {
        return true;
      }
    }
    return false;
  }

  /**
   * Returns whether the position at a node below the root is to be scored as a draw without
   * being searched. A position that has already been reached once on the path to this node, or
   * that has reached the fifty-move limit without the side to move being checkmated, is drawn.
   * The position just after a null move is never drawn, and no position is drawn by repetition
   * while a null move is applied, since {@link Board#repetitionCount()} then returns one.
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
   * Returns the score of a position in which the side to move has no legal move. A checkmate
   * scores {@link #MATE_VALUE} less the ply at which it occurs, against the mated side, and a
   * stalemate scores zero. The caller must already know that the side to move has no legal move.
   *
   * @param inCheck Whether the side to move is in check.
   * @param ply The current search ply, counted from the root.
   * @return The terminal score from the point of view of the side to move, negative when it is
   *         mated.
   */
  private static int terminalScore(final boolean inCheck, final int ply) {
    return inCheck ? -(MATE_VALUE - ply) : 0;
  }

  /**
   * Converts a score into the form the transposition table stores. A checkmate score, which
   * counts plies from the root, is rewritten to count plies from this node.
   *
   * @param score The score as the search produced it.
   * @param ply The current search ply, counted from the root.
   * @return The score to store against the position's key.
   */
  private static int scoreToTable(final int score, final int ply) {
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
  private static int scoreFromTable(final int score, final int ply) {
    if (score >= MATE_THRESHOLD) {
      return score - ply;
    }
    if (score <= -MATE_THRESHOLD) {
      return score + ply;
    }
    return score;
  }

  /**
   * Returns the reduction of the search of a move in {@link #LMR_UNITS} parts of a ply, from the
   * remaining depth at the node and the move's place in the order of moves searched there. Depths
   * and move numbers past the end of the table read its last entry.
   *
   * @param depth The remaining search depth at the node, at least one.
   * @param moveNumber The move's number among the legal moves searched at the node, counted from
   *                   one.
   * @return The reduction in {@link #LMR_UNITS} parts of a ply.
   */
  private static int lateMoveReduction(final int depth, final int moveNumber) {
    final int lastIndex = LATE_MOVE_REDUCTIONS.length - 1;
    return LATE_MOVE_REDUCTIONS[Math.min(depth, lastIndex)][Math.min(moveNumber, lastIndex)];
  }

  /**
   * Returns the number of legal moves a node searches before late move pruning skips its quiet
   * moves: {@link #LATE_MOVE_PRUNING_BASE} plus {@link #LATE_MOVE_PRUNING_SCALE} sixteenths of the
   * square of the remaining depth, rounded down.
   *
   * @param depth The remaining search depth at the node.
   * @return The number of moves.
   */
  private static int lateMovePruningMoves(final int depth) {
    return LATE_MOVE_PRUNING_BASE + LATE_MOVE_PRUNING_SCALE * depth * depth / SIXTEENTHS;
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
            && movesSearched >= lateMovePruningMoves(depth)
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
                                           final int shortfall) {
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
                                                  final boolean inCheckAtNode, final int alpha,
                                                  final int beta, final int currentAlpha,
                                                  final int staticEval) {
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
                                      final int currentAlpha, final int staticEval) {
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
                                               final int alpha) {
    return depth <= LATE_MOVE_PRUNING_DEPTH
            && movesSearched >= lateMovePruningMoves(depth)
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
      final int move = generated[MoveOrdering.moveIndexOf(keys[i])];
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
   * @param evals The static evaluations of the nodes on the search path, indexed by ply,
   *              {@link #NO_SCORE} for a node in check.
   * @param ply The ply of the node.
   * @param staticEval The static evaluation of the node, not {@link #NO_SCORE}.
   * @return {@code true} if the node is improving.
   */
  private static boolean isImproving(final int[] evals, final int ply,
                                     final int staticEval) {
    int earlier = ply >= 2 ? evals[ply - 2] : NO_SCORE;
    if (earlier == NO_SCORE && ply >= 4) {
      earlier = evals[ply - 4];
    }
    return earlier == NO_SCORE || staticEval > earlier;
  }

  /**
   * Stores an entry in the transposition table unless the search has been stopped.
   *
   * @param zobristHash The Zobrist hash of the board position.
   * @param score The score to store, already converted by {@link #scoreToTable}.
   * @param depth The search depth the score was produced at.
   * @param nodeType The type of node (exact, lower bound, upper bound).
   * @param moveCode The {@link MoveCode#tableCode code} of the best move found at this
   *                 node, or {@link TranspositionTable#NO_MOVE}.
   */
  private void storeIfSearching(final long zobristHash, final int score, final int depth,
                                final byte nodeType, final short moveCode) {
    if (!searchStopped) {
      transpositionTable.store(zobristHash, score, depth, nodeType, moveCode);
    }
  }

  /**
   * Returns the origins from which a move of the side to move can leave that side's own king in
   * check: the king's square and the squares of the side's pinned pieces. An en passant capture
   * can as well, from any origin. When the side is in check, this holds only for the moves
   * {@link MoveOrdering#answersCheck} keeps.
   *
   * @param board The board in the position before the move.
   * @return The origins, as one bit per square.
   */
  private static long testedOrigins(final Board board) {
    final Alliance side = board.currentPlayer().getAlliance();
    return AttackDetector.pinnedPieces(board, side) |
            board.getPieces(side, Piece.PieceType.KING);
  }

  /**
   * Returns whether the move just made left the side that made it in check. A move that is not an
   * en passant capture and whose origin is not among the given origins cannot, so it is recorded
   * as legal without testing.
   *
   * @param board The board in the position after the move.
   * @param move The packed move just made.
   * @param testedOrigins The origins {@link #testedOrigins} returned before the move.
   * @return {@code true} if the side that made the move is in check.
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
  private int evaluateForSideToMove(final SearchStats stats, final Board board) {
    final int score = getCachedEvaluation(stats, board);
    return board.currentPlayer().getAlliance().isWhite() ? score : -score;
  }

  /**
   * Searches a position to the given remaining depth and returns its score. Scores, bounds and
   * the returned value are all from the point of view of the side to move. A returned score at or
   * below alpha is an upper bound on the score of the position and one at or above beta a lower
   * bound, and either may lie outside the window. A window wider than {@link #ZERO_WINDOW} is
   * open, and one that wide is a zero window.
   * <p>
   * A node below the root that {@link #isDrawnByRule} scores zero. At depth zero or below the node
   * is a quiescence search, and at {@link #MAX_PLY}, or once the search has been stopped, it
   * returns its static evaluation. Otherwise the window is narrowed to the scores a mate from the
   * node can reach, no lower than being mated at the node and no higher than mating with the next
   * move, and a node left with no window returns alpha. It then takes these steps in order, of
   * which the second to the fifth are skipped when the side to move is in check:
   * <ol>
   *   <li>A transposition table entry at least as deep as the node returns its score if exact, and
   *       narrows the window if a bound. The node's returned score is kept within the bounds the
   *       entry proves.
   *   <li>At {@link #RAZOR_DEPTH} or less, unless alpha is a winning mate score, a static
   *       evaluation more than {@link #RAZOR_MARGIN} per ply of depth below alpha sends the node to
   *       quiescence search. At depth one the node returns the quiescence score; deeper, it
   *       returns that score only when the score is below alpha, and is searched as usual
   *       otherwise.
   *   <li>A zero-window node at {@link #FUTILITY_PRUNING_DEPTH} or less whose static evaluation is
   *       at least {@link #FUTILITY_MARGIN} per ply of depth above beta, less
   *       {@link #FUTILITY_IMPROVING_MARGIN} when the node {@link #isImproving is improving},
   *       returns that evaluation, unless beta is a mate score against the side to move.
   *   <li>A zero-window node at {@link #NULL_MOVE_DEPTH} or more whose static evaluation reaches
   *       beta, whose beta is not a winning mate score, and whose side to move has a piece other
   *       than pawns and its king, searches a null move to a reduced depth. If that reaches beta,
   *       and a reduced search of the node confirms it from {@link #NULL_MOVE_VERIFICATION_DEPTH}
   *       on, the node returns the null move's score, or beta in place of a winning mate score.
   *   <li>A zero-window node at {@link #PROBCUT_DEPTH} or more whose beta is not a mate score
   *       tries {@link #probCut}, unless a table entry at most {@link #PROBCUT_TABLE_DEPTH_MARGIN}
   *       plies shallower than the node scores below ProbCut's bound.
   *   <li>A node with no table move is searched one ply shallower from
   *       {@link #INTERNAL_REDUCTION_DEPTH} on, or {@link #ZERO_WINDOW_INTERNAL_REDUCTION_DEPTH} on
   *       at a zero-window node.
   *   <li>At {@link #SINGULAR_DEPTH} or more, below twice the root depth in plies, a node whose
   *       table entry is not an upper bound, has a move, scores no mate, and is at most
   *       {@link #SINGULAR_TABLE_DEPTH_MARGIN} plies shallower than the node, tests whether the
   *       table move is singular: every other move is searched to half the depth against a zero
   *       window at the table score less {@link #SINGULAR_MARGIN} per ply, rounded down. If every
   *       other move fails low, the table move is singular and is extended one ply; at a
   *       zero-window node it is extended two plies instead when a second such test against a
   *       bound {@link #DOUBLE_EXTENSION_MARGIN} lower also fails low and fewer than
   *       {@link #MAX_DOUBLE_EXTENSIONS} moves on the path were extended two plies. If the test
   *       fails high and its bound is at or above beta, the node returns the test's score, or the
   *       bound in place of a winning mate score. If it fails high below beta and the table score
   *       is at or above beta, the table move is searched one ply shallower. Neither of those two
   *       is done when beta is a mate score against the side to move.
   * </ol>
   * <p>
   * The table move is searched first and the other moves after it in the order
   * {@link MoveOrdering#writeOrderKeys} gives them. When the side to move is in check, only the
   * moves {@link MoveOrdering#answersCheck} keeps are searched. Before it is made, a move is
   * skipped if it is:
   * <ul>
   *   <li>a capture at {@link #SEE_PRUNING_DEPTH} or less, after more than
   *       {@link #SEE_PRUNING_MOVES} legal moves, whose static exchange score is below
   *       {@link #SEE_PRUNING_THRESHOLD};
   *   <li>a quiet move that does not give check and that late move pruning skips
   *       ({@link #isLateMovePrunable}, unless alpha is a losing mate score) or quiet move futility
   *       skips ({@link #isFutileQuietMove}, unless the best score so far is a winning mate score);
   *       a move futility skips counts toward the node's score as the static evaluation plus
   *       {@link #QUIET_FUTILITY_MARGIN} per ply;
   *   <li>a move that neither captures nor gives check, other than the first legal move, at a
   *       node not in check at {@link #QUIET_EXCHANGE_PRUNING_DEPTH} or less, whose
   *       {@link StaticExchangeEvaluator#evaluateQuiet} is below minus
   *       {@link #QUIET_EXCHANGE_MARGIN} per ply, unless alpha is a losing mate score.
   * </ul>
   * <p>
   * A move is extended one ply when it is the singular table move or gives check at a node not in
   * check, two plies when it is the table move the second singular test extended, and searched one
   * ply shallower when it is the table move the singular test shortened. The first legal move is
   * searched against the node's window, and every later one against a zero window at alpha. A
   * later move that does not capture, at a node not in check at
   * {@link #LATE_MOVE_REDUCTION_DEPTH} or more, after {@link #LATE_MOVE_REDUCTION_MOVES} legal
   * moves, is reduced by {@link #lateMoveReduction}, counted in parts of a ply: by
   * {@link #LMR_SINGULAR_QUIET} more when the node's table move is a singular quiet move, then by
   * {@link #LMR_GOOD_HISTORY} less when its quiet score is above
   * {@link #LATE_MOVE_REDUCTION_HISTORY_THRESHOLD}, then by {@link #LMR_OPEN_WINDOW} less at an
   * open-window node. Each of the two cuts applies only while the reduction is above zero, and the
   * result is rounded down to whole plies, no fewer than none. A reduced search that raises alpha
   * is searched again unreduced, and a zero-window search that lands inside the window is searched
   * again against the window.
   * <p>
   * A node whose move reaches beta stores its score in the table as a lower bound and returns it.
   * When that move does not capture, it becomes a killer move and the countermove of the move
   * before the node, its history and continuation history are raised, and those of the quiet moves
   * searched before it are lowered. A node with no legal move returns the {@link #terminalScore}.
   * Otherwise
   * the node stores its score, raised to the lower bound the table entry proves, as exact or as a
   * bound, with its best move.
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
  private int negamax(final ThreadState state, final Board board, int depth, int alpha,
                      int beta, int ply, boolean nullMoveAllowed) {
    SearchStats stats = state.stats;
    stats.nodes++;
    if (ply > stats.selectiveDepth) {
      stats.selectiveDepth = ply;
    }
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

    alpha = Math.max(alpha, -(MATE_VALUE - ply));
    beta = Math.min(beta, MATE_VALUE - ply - 1);
    if (alpha >= beta) {
      return alpha;
    }

    final boolean openWindow = beta - alpha > ZERO_WINDOW;
    final short excludedMove = state.excludedMoves[ply];
    final boolean excluding = excludedMove != TranspositionTable.NO_MOVE;

    long zobristHash = board.getZobristHash();
    TranspositionTable.Entry entry = excluding ? null : transpositionTable.get(zobristHash);
    int tableLower = -INFINITE_SCORE;
    int tableUpper = INFINITE_SCORE;
    if (entry != null && entry.depth >= depth) {
      final int entryScore = scoreFromTable(entry.score, ply);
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
    final int staticEval = inCheckAtNode ? NO_SCORE : evaluateForSideToMove(stats, board);
    final int[] evals = state.staticEvals;
    evals[ply] = staticEval;
    final boolean improving = !inCheckAtNode && isImproving(evals, ply, staticEval);

    if (depth <= RAZOR_DEPTH && !inCheckAtNode && !excluding && alpha < MATE_THRESHOLD) {
      if (staticEval + depth * RAZOR_MARGIN < alpha) {
        final int razorScore = quiescenceSearch(state, board, alpha, beta, ply);
        if (depth == 1 || razorScore < alpha) {
          if (COLLECT_STATISTICS) {
            statistics().razored();
          }
          return razorScore;
        }
      }
    }

    if (depth <= FUTILITY_PRUNING_DEPTH && !openWindow && !inCheckAtNode && !excluding
            && beta > -MATE_THRESHOLD) {
      if (staticEval >= beta + depth * FUTILITY_MARGIN
              - (improving ? FUTILITY_IMPROVING_MARGIN : 0)) {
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
      int nullMoveScore;
      if (COLLECT_STATISTICS) {
        statistics().nullMoveTried();
      }
      state.doubleExtensions[ply + 1] = state.doubleExtensions[ply];
      state.movedPieces[ply] = MoveHistory.NO_PIECE_DESTINATION;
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
        if (verified) {
          if (COLLECT_STATISTICS) {
            statistics().nullMoveCutoff();
          }
          return nullMoveScore >= MATE_THRESHOLD ? beta : nullMoveScore;
        }
      }
    }

    if (depth >= PROBCUT_DEPTH && !openWindow && !inCheckAtNode && !excluding
            && Math.abs(beta) < MATE_THRESHOLD) {
      final int probCutBeta = beta + PROBCUT_MARGIN;
      if (entry == null || entry.depth < depth - PROBCUT_TABLE_DEPTH_MARGIN
              || scoreFromTable(entry.score, ply) >= probCutBeta) {
        final int probCutScore = probCut(state, board, depth, probCutBeta, ply, staticEval,
                tableUpper);
        if (probCutScore != NO_SCORE) {
          return probCutScore;
        }
      }
    }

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

    boolean singularMove = false;
    boolean doubleExtended = false;
    boolean tableMoveShortened = false;
    if (!excluding && depth >= SINGULAR_DEPTH && ply < 2 * state.rootDepth
            && ttMoveCode != TranspositionTable.NO_MOVE
            && entry.depth >= depth - SINGULAR_TABLE_DEPTH_MARGIN
            && entry.nodeType != TranspositionTable.UPPERBOUND) {
      final int tableScore = scoreFromTable(entry.score, ply);
      if (Math.abs(tableScore) < MATE_THRESHOLD) {
        final int singularBeta = tableScore - (int) (SINGULAR_MARGIN * depth);
        final long nodesBefore = stats.nodes;
        final int singularScore;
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
          statistics().singularTest(singularMove, multiCut, stats.nodes - nodesBefore);
        }
        if (multiCut) {
          return singularScore >= MATE_THRESHOLD ? singularBeta : singularScore;
        }
        if (singularMove && !openWindow
                && state.doubleExtensions[ply] < MAX_DOUBLE_EXTENSIONS) {
          final int doubleBeta = singularBeta - DOUBLE_EXTENSION_MARGIN;
          final long doubleNodesBefore = stats.nodes;
          final int doubleScore;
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
                    stats.nodes - doubleNodesBefore);
          }
        }
        tableMoveShortened = !singularMove && tableScore >= beta && beta > -MATE_THRESHOLD;
      }
    }

    int currentAlpha = alpha;
    int bestScore = -INFINITE_SCORE;
    boolean firstMove = true;
    boolean singularQuietTableMove = false;
    int bestFoundMove = MoveCode.NONE;
    final short[][] killers = state.killers;
    final MoveHistory history = state.history;
    final MoveOrdering ordering = state.ordering;
    int movesSearched = 0;
    final short[] quietsSearched = state.searchedQuiets[ply];
    int quietCount = 0;

    final NegamaxBuffers buffers = state.negamaxBuffers;
    final int[] generatedMoves = buffers.generated()[ply];
    final long[] orderKeys = buffers.orderKeys()[ply];
    final int historySide = MoveHistory.historySideOf(board);
    final int previous = earlierMovedPiece(state, ply, 1);
    final int ownPrevious = earlierMovedPiece(state, ply, 2);
    final long testedOrigins = testedOrigins(board);
    final long evasionTargets = inCheckAtNode ?
            AttackDetector.evasionTargets(board, board.currentPlayer().getAlliance()) :
            MoveOrdering.ANY_SQUARE;
    final long[] checkSquares = state.checkSquares[ply];
    AttackDetector.writeCheckSquares(board, checkSquares);

    final boolean ttMoveFirst = ttMoveCode != TranspositionTable.NO_MOVE &&
            MoveOrdering.placeTableMove(board, ttMoveCode, generatedMoves, orderKeys,
                    evasionTargets);
    int moveCount = ttMoveFirst ? 1 : ordering.writeOrderKeys(board, generatedMoves, orderKeys,
            evasionTargets, killers[0][ply], killers[1][ply], previous, ownPrevious);
    boolean othersKeyed = !ttMoveFirst;
    final boolean quietPruning = !inCheckAtNode
            && (depth <= LATE_MOVE_PRUNING_DEPTH || depth <= QUIET_FUTILITY_DEPTH);
    boolean keysSorted = false;
    boolean quietsDropped = false;

    for (int moveIndex = 0; moveIndex < moveCount || !othersKeyed; moveIndex++) {
      if (!othersKeyed && moveIndex == 1) {
        moveCount = ordering.writeOrderKeys(board, generatedMoves, orderKeys, evasionTargets,
                killers[0][ply], killers[1][ply], previous, ownPrevious);
        othersKeyed = true;
        final int ttIndex = MoveOrdering.indexOfMoveCode(generatedMoves, moveCount, ttMoveCode);
        final long ttKey = orderKeys[ttIndex];
        orderKeys[ttIndex] = orderKeys[0];
        orderKeys[0] = ttKey;
        if (moveIndex == moveCount) {
          break;
        }
      }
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
        if (moveIndex < MoveOrdering.SELECTED_MOVES) {
          if (moveIndex > 0 || !ttMoveFirst) {
            MoveOrdering.selectSmallestKey(orderKeys, moveIndex, moveCount);
          }
        } else {
          Arrays.sort(orderKeys, moveIndex, moveCount);
          keysSorted = true;
        }
      }
      final long orderKey = orderKeys[moveIndex];
      final int move = generatedMoves[MoveOrdering.moveIndexOf(orderKey)];
      if (excluding && MoveCode.tableCode(move) == excludedMove) {
        continue;
      }
      final boolean capture = MoveCode.isCapture(move);
      if (capture && depth <= SEE_PRUNING_DEPTH && movesSearched > SEE_PRUNING_MOVES &&
              MoveOrdering.exchangeScoreOf(orderKey) < SEE_PRUNING_THRESHOLD) {
        if (COLLECT_STATISTICS) {
          statistics().exchangeSkip();
        }
        continue;
      }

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

      if (depth <= QUIET_EXCHANGE_PRUNING_DEPTH && movesSearched > 0 && !inCheckAtNode
              && !capture && !givesCheck && alpha > -MATE_THRESHOLD
              && seeEvaluator.evaluateQuiet(board, move) < -depth * QUIET_EXCHANGE_MARGIN) {
        if (COLLECT_STATISTICS) {
          statistics().quietExchangeSkip();
        }
        continue;
      }

      final int movedPiece = MoveHistory.pieceDestinationOf(board, move);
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

      int currentValue;
      try {
        int newDepth = depth - 1;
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
        if (openWindow) {
          state.principalVariationLengths[ply + 1] = 0;
        }

        if (firstMove) {
          currentValue = -negamax(state, board, newDepth, -beta, -currentAlpha, ply + 1, true);
        } else {
          int reduction = 0;
          if (depth >= LATE_MOVE_REDUCTION_DEPTH && movesSearched >= LATE_MOVE_REDUCTION_MOVES
                  && !capture && !inCheckAtNode) {
            int units = lateMoveReduction(depth, movesSearched + 1);
            if (singularQuietTableMove) {
              units += LMR_SINGULAR_QUIET;
              if (COLLECT_STATISTICS) {
                statistics().singularReductionIncreased();
              }
            }
            if (units > 0 && history.quietScore(move, historySide, movedPiece, previous,
                    ownPrevious) > LATE_MOVE_REDUCTION_HISTORY_THRESHOLD) {
              units -= LMR_GOOD_HISTORY;
            }
            if (units > 0 && openWindow) {
              units -= LMR_OPEN_WINDOW;
            }
            reduction = Math.max(0, units) / LMR_UNITS;
          }

          if (COLLECT_STATISTICS) {
            statistics().zeroWindowSearch(reduction > 0);
          }
          currentValue = -negamax(state, board, newDepth - reduction,
                  -(currentAlpha + ZERO_WINDOW), -currentAlpha, ply + 1, true);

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
        if (openWindow) {
          final int childLength = state.principalVariationLengths[ply + 1];
          state.principalVariations[ply][0] = move;
          System.arraycopy(state.principalVariations[ply + 1], 0,
                  state.principalVariations[ply], 1, childLength);
          state.principalVariationLengths[ply] = childLength + 1;
        }

        if (currentAlpha >= beta) {
          if (COLLECT_STATISTICS) {
            statistics().failHigh(depth, movesSearched,
                    MoveOrdering.cutClassOf(orderKey, moveIndex == 0 && ttMoveFirst));
          }
          if (!capture) {
            final short code = MoveCode.tableCode(move);
            if (code != killers[0][ply]) {
              killers[1][ply] = killers[0][ply];
              killers[0][ply] = code;
            }
            history.recordHistory(board, move, depth);
            history.addContinuations(previous, ownPrevious, movedPiece,
                    MoveHistory.historyBonus(depth));
            history.penalizeSearchedQuiets(board, quietsSearched, quietCount, depth, previous,
                    ownPrevious);
          }

          history.recordCounterMove(board, move);

          final int cutScore = Math.min(bestScore, tableUpper);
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

    if (movesSearched == 0) {
      return excluding ? alpha : terminalScore(inCheckAtNode, ply);
    }

    final int score = Math.max(bestScore, tableLower);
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
   * @return The score of the first move that reaches the bound, or {@link #NO_SCORE} when none
   *         does.
   */
  private int probCut(final ThreadState state, final Board board, final int depth,
                      final int probCutBeta, final int ply, final int staticEval,
                      final int tableUpper) {
    final QuiescenceBuffers buffers = state.quiescenceBuffers;
    final int[] captures = buffers.moves()[ply];
    final long[] orderKeys = buffers.orderKeys()[ply];
    final int captureCount = MoveGenerator.generateQuiescence(board,
            board.currentPlayer().getAlliance(), captures);
    final int exchangeFloor = probCutBeta - staticEval;
    int candidateCount = 0;
    for (int i = 0; i < captureCount; i++) {
      final int seeScore = seeEvaluator.evaluate(board, captures[i]);
      if (seeScore >= exchangeFloor) {
        orderKeys[candidateCount++] = MoveOrdering.captureKey(seeScore, i);
      }
    }
    if (candidateCount == 0) {
      return NO_SCORE;
    }
    Arrays.sort(orderKeys, 0, candidateCount);

    final long testedOrigins = testedOrigins(board);
    final long[] checkSquares = state.checkSquares[ply];
    AttackDetector.writeCheckSquares(board, checkSquares);
    final long zobristHash = board.getZobristHash();
    final int probCutAlpha = probCutBeta - ZERO_WINDOW;
    for (int order = 0; order < candidateCount; order++) {
      final int move = captures[MoveOrdering.captureIndexOf(orderKeys[order])];
      final boolean givesCheck = AttackDetector.givesCheck(board, move, checkSquares);
      state.movedPieces[ply] = MoveHistory.pieceDestinationOf(board, move);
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
      int score;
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
        final int cutScore = Math.min(score, tableUpper);
        if (COLLECT_STATISTICS) {
          statistics().probCutCutoff();
        }
        storeIfSearching(zobristHash, scoreToTable(cutScore, ply), depth - PROBCUT_REDUCTION,
                TranspositionTable.LOWERBOUND, MoveCode.tableCode(move));
        return cutScore;
      }
    }
    return NO_SCORE;
  }

  /**
   * Searches the captures and promotions of a position, those
   * {@link MoveGenerator#generateQuiescence} generates, and returns its score. Scores, bounds and
   * the returned value are all from the point of view of the side to move. A returned score at or
   * below alpha is an upper bound on the quiescence score and one at or above beta a lower bound,
   * and either may lie outside the window.
   * <p>
   * At {@link #MAX_PLY}, or once the search has been stopped, the node returns its static
   * evaluation. A transposition table entry of any depth returns its score if exact, and narrows
   * the window if a bound; the node's returned score is kept within the bounds the entry proves.
   * A node in check is searched by {@link #negamax} at depth one at the same ply, which scores a
   * checkmate as a mate. Otherwise the static evaluation is a lower bound on the node's score, and
   * the node returns it at once when it reaches beta. A stalemate is not detected and scores as the
   * static evaluation.
   * <p>
   * The moves are searched in descending order of static exchange score. Before it is made, a move
   * that does not give check is skipped when its static exchange score is below
   * {@link #SEE_PRUNING_THRESHOLD}, or when it neither promotes nor captures a queen and the static
   * evaluation plus its static exchange score and its {@link #deltaMarginOf delta margin} does not
   * exceed alpha; that sum then counts toward the node's score. The node stores its score in the
   * table at depth zero.
   *
   * @param state The state of the calling thread.
   * @param board The current board position.
   * @param alpha The alpha bound.
   * @param beta The beta bound.
   * @param ply The current search ply.
   * @return The quiescence search score of the position for the side to move.
   */
  private int quiescenceSearch(final ThreadState state, Board board, int alpha, int beta,
                               int ply) {
    SearchStats stats = state.stats;
    stats.nodes++;
    if (ply > stats.selectiveDepth) {
      stats.selectiveDepth = ply;
    }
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
    int tableLower = -INFINITE_SCORE;
    int tableUpper = INFINITE_SCORE;
    if (entry != null) {
      final int entryScore = scoreFromTable(entry.score, ply);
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

    if (board.currentPlayer().isInCheck()) {
      if (COLLECT_STATISTICS) {
        statistics().quiescenceInCheck();
      }
      return negamax(state, board, 1, alpha, beta, ply, true);
    }

    final int originalAlpha = alpha;
    final int originalBeta = beta;

    int standPat = evaluateForSideToMove(stats, board);

    if (standPat >= beta) {
      final int cutScore = Math.min(standPat, tableUpper);
      if (COLLECT_STATISTICS) {
        statistics().standPatCutoff();
        statistics().failSoftGap(SearchStatistics.QUIESCENCE_FAIL_HIGH, cutScore, beta);
      }
      storeIfSearching(zobristHash, scoreToTable(cutScore, ply), 0,
              TranspositionTable.LOWERBOUND, TranspositionTable.NO_MOVE);
      return cutScore;
    }
    int bestScore = standPat;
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

    for (int i = 0; i < captureCount; i++) {
      captureSeeScores[i] = seeEvaluator.evaluate(board, captures[i]);
      orderKeys[i] = MoveOrdering.captureKey(captureSeeScores[i], i);
    }
    Arrays.sort(orderKeys, 0, captureCount);

    for (int order = 0; order < captureCount; order++) {
      final int index = MoveOrdering.captureIndexOf(orderKeys[order]);
      final int move = captures[index];
      final int seeScore = captureSeeScores[index];
      final Piece.PieceType capturedType = MoveCode.promotionType(move) != null ? null :
              MoveCode.isEnPassant(move) ? Piece.PieceType.PAWN :
              board.getPiece(MoveCode.destination(move)).getPieceType();
      final boolean deltaPrunable = capturedType != null && capturedType != Piece.PieceType.QUEEN;

      final boolean prunedByExchange = seeScore < SEE_PRUNING_THRESHOLD;
      final int deltaScore = deltaPrunable ? standPat + seeScore + deltaMarginOf(capturedType) : 0;
      final boolean prunedByDelta = deltaPrunable && deltaScore <= alpha;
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

      state.movedPieces[ply] = MoveHistory.pieceDestinationOf(board, move);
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

      int score;
      try {
        score = -quiescenceSearch(state, board, -beta, -alpha, ply + 1);
      } finally {
        board.unmakeMove(move);
      }

      if (score > bestScore) bestScore = score;
      if (score > alpha) alpha = score;

      if (alpha >= beta) {
        final int cutScore = Math.min(bestScore, tableUpper);
        if (COLLECT_STATISTICS) {
          statistics().captureCutoff();
          statistics().failSoftGap(SearchStatistics.QUIESCENCE_FAIL_HIGH, cutScore, beta);
        }
        storeIfSearching(zobristHash, scoreToTable(cutScore, ply), 0,
                TranspositionTable.LOWERBOUND, TranspositionTable.NO_MOVE);
        return cutScore;
      }
    }

    final int finalScore = Math.max(bestScore, tableLower);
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
   * Returns the delta pruning margin for a capture of a pawn, a knight, a bishop or a rook, chosen
   * by the type of the piece it captures.
   *
   * @param capturedType The type of the piece the capture takes.
   * @return The margin added to the capture's static exchange score.
   * @throws IllegalArgumentException If the type is a queen or a king.
   */
  private static int deltaMarginOf(final Piece.PieceType capturedType) {
    return switch (capturedType) {
      case PAWN -> PAWN_CAPTURE_DELTA_MARGIN;
      case KNIGHT, BISHOP -> MINOR_CAPTURE_DELTA_MARGIN;
      case ROOK -> ROOK_CAPTURE_DELTA_MARGIN;
      default -> throw new IllegalArgumentException("No delta margin for " + capturedType);
    };
  }

  /**
   * Returns whether the given side has a piece other than its pawns and its king. A side without
   * one is not given a null move.
   *
   * @param board The board.
   * @param alliance The side.
   * @return {@code true} if the side has a knight, bishop, rook or queen.
   */
  private boolean hasNonPawnMaterial(final Board board, final Alliance alliance) {
    return (board.getOccupancy(alliance) & ~board.getPieces(alliance, Piece.PieceType.PAWN)
            & ~board.getPieces(alliance, Piece.PieceType.KING)) != 0L;
  }

  /**
   * The node and cache counts and the limits of one search thread's current search or helper
   * iteration.
   */
  private static class SearchStats {
    /** The nodes this thread has entered, main search and quiescence. */
    long nodes;
    /** The number of evaluation cache lookups by this thread that found the position. */
    long cacheHits;
    /** The number of evaluation cache lookups by this thread that did not find the position. */
    long cacheMisses;
    /** The node count at which this thread stops the search. */
    long nodeLimit = UNLIMITED_NODES;
    /** The reading of {@link System#nanoTime()} at which this thread stops the search. */
    long deadline = NO_DEADLINE;
    /**
     * Whether the soft time limit passed at the end of an iteration while the search was held by
     * {@link #setPondering}.
     */
    boolean softLimitPassed;
    /** The greatest ply at which this thread has entered a node in its current root search. */
    int selectiveDepth;

    /** Creates counts of zero, with no node limit and no deadline. */
    private SearchStats() {
    }
  }
}