package engine.uci;

import engine.board.Board;
import engine.board.BoardUtils;
import engine.board.FenParser;
import engine.board.Move;
import engine.board.MoveCode;
import engine.board.MoveGenerator;
import engine.network.VectorModule;
import engine.piece.Piece;
import engine.search.AlphaBeta;
import engine.search.SkillLevel;
import engine.search.TimeAllocation;

import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The engine as a Universal Chess Interface program: it reads commands from standard input, holds
 * the position they describe, and answers a search command with the move {@link AlphaBeta}
 * returns.
 * <p>
 * The commands are uci, isready, setoption for the Hash, Threads, Move Overhead, MultiPV, Ponder,
 * UCI_Chess960, UCI_LimitStrength and UCI_Elo options, ucinewgame, position, go with a node, move
 * time, depth or clock limit or infinite and with or without ponder and searchmoves, ponderhit,
 * stop, and quit. Any other command is ignored.
 * <p>
 * A search runs on a thread of its own, and commands are read while it runs. Stop ends the search,
 * ponderhit and isready are answered at once, and quit ends the search and then the program.
 * Uci, setoption, ucinewgame, position and go wait until the search has reported its move. A stop
 * or ponderhit that arrives when no search runs, or no search ponders, is ignored.
 * <p>
 * Standard output carries nothing but protocol lines. The report line {@link AlphaBeta} builds
 * after each finished iteration is written to standard error.
 * <p>
 * Moves are read and written in the long algebraic notation
 * {@link Move#toLongAlgebraicNotation(Board)} produces, except that while the UCI_Chess960 option
 * is on a castle is read and written as the king's origin square followed by the square of the
 * rook it castles with, as {@link Board#castlingRookSquare} gives it. While the option is off, a
 * castle that a king move between the same two squares could also be written as, as in some
 * Chess960 positions, is read as whichever of the two the move list gives first. A command that
 * names an illegal move
 * or a malformed position, or a number field that is not a number, is a protocol fault: it is
 * reported on standard error and the process exits with status {@value #PROTOCOL_FAULT_STATUS}.
 *
 * @author Aaron Ho
 */
public class UciEngine {

  /**
   * The name this engine reports in answer to the uci command, followed by the version
   * {@link #engineName} finds when there is one.
   */
  private static final String ENGINE_NAME = "capstone-chess";

  /** The author this engine reports in answer to the uci command. */
  private static final String ENGINE_AUTHOR = "Aaron Ho";

  /** The transposition table size in megabytes used until the Hash option sets another. */
  private static final int DEFAULT_TABLE_SIZE_MB = 256;

  /** The largest transposition table size in megabytes the Hash option accepts. */
  private static final int MAXIMUM_TABLE_SIZE_MB = 4096;

  /** The search thread count used until the Threads option sets another. */
  private static final int DEFAULT_THREAD_COUNT = 1;

  /** The largest search thread count the Threads option accepts. */
  private static final int MAXIMUM_THREAD_COUNT = 64;

  /** The depth of a search's last iteration when the go command names no depth. */
  private static final int LIMIT_DEPTH = 64;

  /** The node limit used by a go command that names no limit of its own. */
  private static final long DEFAULT_NODE_LIMIT = 100_000;

  /**
   * The milliseconds of the remaining clock a search never plans to spend, used until the Move
   * Overhead option sets another.
   */
  private static final int DEFAULT_MOVE_OVERHEAD_MILLIS = 50;

  /** The largest value in milliseconds the Move Overhead option accepts. */
  private static final int MAXIMUM_MOVE_OVERHEAD_MILLIS = 5000;

  /** The number of lines a search reports until the MultiPV option sets another. */
  private static final int DEFAULT_MULTI_PV = 1;

  /** The largest number of lines the MultiPV option accepts. */
  private static final int MAXIMUM_MULTI_PV = 256;

  /** The words of a go command that end the list of moves after searchmoves. */
  private static final Set<String> GO_KEYWORDS = Set.of("searchmoves", "ponder", "wtime", "btime",
          "winc", "binc", "movestogo", "depth", "nodes", "mate", "movetime", "infinite");

  /** The file a king castling on the king side arrives on (g). */
  private static final int KING_SIDE_CASTLE_FILE = 6;

  /** The long algebraic notation reported when a search returns no move. */
  private static final String NULL_MOVE_NOTATION = "0000";

  /** The exit status used when a command names an illegal move or a malformed position. */
  private static final int PROTOCOL_FAULT_STATUS = 2;

  /** The exit status used when a search fails with an exception or error. */
  private static final int SEARCH_FAULT_STATUS = 1;

  /** The channel protocol lines are written to, held separately from {@link System#out}. */
  private final PrintStream protocol;

  /**
   * The single thread every search runs on, so that the search state {@link AlphaBeta} keeps for
   * each thread lasts from one search to the next.
   */
  private final ExecutorService searchThread = Executors.newSingleThreadExecutor(task -> {
    final Thread thread = new Thread(task, "uci-search");
    thread.setDaemon(true);
    return thread;
  });

  /**
   * The lock that guards {@link #searching}, {@link #stopReceived} and {@link #pondering},
   * notified when any of them changes.
   */
  private final Object searchLock = new Object();

  /** Whether a search has been started and has not yet reported its move. */
  private boolean searching;

  /** Whether the stop command has arrived during the current search. */
  private boolean stopReceived;

  /** Whether the current search ponders and the ponderhit command has not arrived. */
  private boolean pondering;

  /** The position the next search runs from. */
  private Board board = Board.createStandardBoard();

  /**
   * The engine the next search runs on, created on first use and replaced by a new game or a
   * changed Hash or Threads value.
   */
  private AlphaBeta engine;

  /** The transposition table size in megabytes every engine is created with. */
  private int tableSizeMB = DEFAULT_TABLE_SIZE_MB;

  /** The search thread count every engine is created with. */
  private int threadCount = DEFAULT_THREAD_COUNT;

  /** The milliseconds of the remaining clock a search never plans to spend. */
  private int moveOverheadMillis = DEFAULT_MOVE_OVERHEAD_MILLIS;

  /** The number of lines the next search finds and reports. */
  private int multiPv = DEFAULT_MULTI_PV;

  /** Whether castles are read and written as the king's move onto the rook it castles with. */
  private boolean chess960;

  /** Whether the engine plays at the strength {@link #rating} gives rather than at its full one. */
  private boolean strengthLimited;

  /** The rating the engine plays at while its strength is limited. */
  private int rating = SkillLevel.MAXIMUM_RATING;

  /**
   * The records of every line of the latest finished iteration of the current search, best first.
   * They are used only on the search thread.
   */
  private final List<AlphaBeta.Iteration> finishedLines = new ArrayList<>();

  /**
   * Creates an engine that writes its protocol lines to the given stream. {@link #main} creates
   * it with standard output; anything else the engine writes goes to {@link System#err}.
   *
   * @param protocol The channel protocol lines are written to.
   */
  public UciEngine(final PrintStream protocol) {
    this.protocol = protocol;
  }

  /**
   * Runs the command loop on standard input, with standard output as the protocol channel.
   * Started without the module {@value VectorModule#NAME}, it runs the engine in a new Java process
   * that has it, as {@link VectorModule#relaunchIfMissing} describes.
   * <p>
   * Given {@value Bench#COMMAND} as its only argument, it instead runs {@link Bench#run} with
   * standard output as the result channel, reads no command, and exits with status 0, or with
   * status 1 if the bench's runs entered different node counts.
   *
   * @param args The command line arguments: {@value Bench#COMMAND} alone, or anything else, which
   *             is ignored.
   * @throws IOException If standard input cannot be read.
   */
  public static void main(final String[] args) throws IOException {
    VectorModule.relaunchIfMissing(UciEngine.class, args);
    final PrintStream protocol = new PrintStream(new FileOutputStream(FileDescriptor.out), true);
    if (args.length == 1 && Bench.COMMAND.equals(args[0])) {
      System.exit(Bench.run(protocol) ? 0 : 1);
    }
    try (BufferedReader input = new BufferedReader(new InputStreamReader(System.in))) {
      new UciEngine(protocol).run(input);
    }
  }

  /**
   * Reads and answers commands until the quit command arrives or the input ends, then stops any
   * search running, waits for it to report its move, and shuts the engine down. A protocol fault is
   * written to {@link System#err} with the command that caused it, and the process exits with
   * status {@value #PROTOCOL_FAULT_STATUS}.
   *
   * @param input The channel commands are read from.
   * @throws IOException If the input cannot be read.
   */
  public void run(final BufferedReader input) throws IOException {
    String line;
    while ((line = input.readLine()) != null) {
      final String command = line.trim();
      if (command.isEmpty()) {
        continue;
      }
      try {
        if (!handle(command.split("\\s+"))) {
          break;
        }
      } catch (final IllegalArgumentException exception) {
        System.err.println("Protocol fault: " + exception.getMessage());
        System.err.println("Command: " + command);
        shutdown();
        System.exit(PROTOCOL_FAULT_STATUS);
      }
    }
    stopSearch();
    awaitSearch();
    shutdown();
    this.searchThread.shutdown();
  }

  /**
   * Answers one command. A command that changes the engine or its position, or starts a search,
   * first waits for any search running to report its move.
   *
   * @param tokens The whitespace separated tokens of the command.
   * @return {@code true} to keep reading commands, {@code false} to stop.
   * @throws IllegalArgumentException If the command names an illegal move or a malformed position,
   *                                  or a number field holds something else.
   */
  private boolean handle(final String[] tokens) {
    switch (tokens[0]) {
      case "isready" -> this.protocol.println("readyok");
      case "stop" -> stopSearch();
      case "ponderhit" -> ponderHit();
      case "quit" -> {
        return false;
      }
      case "uci", "setoption", "ucinewgame", "position", "go" -> {
        awaitSearch();
        switch (tokens[0]) {
          case "uci" -> identify();
          case "setoption" -> setOption(tokens);
          case "ucinewgame" -> newGame();
          case "position" -> setPosition(tokens);
          default -> go(tokens);
        }
      }
      default -> {
      }
    }
    return true;
  }

  /**
   * Asks the running search to stop, if one runs. Does nothing otherwise.
   */
  private void stopSearch() {
    synchronized (this.searchLock) {
      if (this.searching) {
        this.stopReceived = true;
        this.engine.requestStop();
        this.searchLock.notifyAll();
      }
    }
  }

  /**
   * Waits until no search is running, returning early only if the calling thread is interrupted.
   */
  private void awaitSearch() {
    synchronized (this.searchLock) {
      while (this.searching) {
        try {
          this.searchLock.wait();
        } catch (final InterruptedException exception) {
          Thread.currentThread().interrupt();
          return;
        }
      }
    }
  }

  /**
   * Lets the limits of the pondering search apply and its move be reported, as {@link #go}
   * describes. Does nothing if no search ponders.
   */
  private void ponderHit() {
    synchronized (this.searchLock) {
      if (this.searching && this.pondering) {
        this.pondering = false;
        this.engine.setPondering(false);
        this.searchLock.notifyAll();
      }
    }
  }

  /**
   * Waits until the ponderhit or the stop command has arrived during the current search,
   * returning early only if the calling thread is interrupted.
   */
  private void awaitPonderEnd() {
    synchronized (this.searchLock) {
      while (this.pondering && !this.stopReceived) {
        try {
          this.searchLock.wait();
        } catch (final InterruptedException exception) {
          Thread.currentThread().interrupt();
          return;
        }
      }
    }
  }

  /**
   * Waits until the stop command has arrived during the current search, returning early only if
   * the calling thread is interrupted.
   */
  private void awaitStop() {
    synchronized (this.searchLock) {
      while (!this.stopReceived) {
        try {
          this.searchLock.wait();
        } catch (final InterruptedException exception) {
          Thread.currentThread().interrupt();
          return;
        }
      }
    }
  }

  /**
   * Reports the engine identity and the supported options.
   */
  private void identify() {
    this.protocol.println("id name " + engineName());
    this.protocol.println("id author " + ENGINE_AUTHOR);
    this.protocol.println("option name Hash type spin default " + DEFAULT_TABLE_SIZE_MB +
            " min 1 max " + MAXIMUM_TABLE_SIZE_MB);
    this.protocol.println("option name Threads type spin default " + DEFAULT_THREAD_COUNT +
            " min 1 max " + MAXIMUM_THREAD_COUNT);
    this.protocol.println("option name Move Overhead type spin default " +
            DEFAULT_MOVE_OVERHEAD_MILLIS + " min 0 max " + MAXIMUM_MOVE_OVERHEAD_MILLIS);
    this.protocol.println("option name MultiPV type spin default " + DEFAULT_MULTI_PV +
            " min 1 max " + MAXIMUM_MULTI_PV);
    this.protocol.println("option name Ponder type check default false");
    this.protocol.println("option name UCI_Chess960 type check default false");
    this.protocol.println("option name UCI_LimitStrength type check default false");
    this.protocol.println("option name UCI_Elo type spin default " + SkillLevel.MAXIMUM_RATING +
            " min " + SkillLevel.MINIMUM_RATING + " max " + SkillLevel.MAXIMUM_RATING);
    this.protocol.println("uciok");
  }

  /**
   * Returns {@value #ENGINE_NAME} followed by a space and the version recorded as the
   * {@code Implementation-Version} of the manifest of the jar this class was loaded from, or
   * {@value #ENGINE_NAME} alone when there is no such version, as when the class is loaded from a
   * directory.
   *
   * @return The name reported in answer to the uci command.
   */
  private static String engineName() {
    final String version = UciEngine.class.getPackage().getImplementationVersion();
    return version == null ? ENGINE_NAME : ENGINE_NAME + " " + version;
  }

  /**
   * Records an option value. A Hash, Threads, Move Overhead, MultiPV, UCI_LimitStrength or UCI_Elo
   * value applies from the next search. A Hash or Threads value that differs from the current one
   * replaces an engine already created, as {@link #newGame} does, before this method returns.
   * Values outside an option's range are clamped to it. The Ponder option, which tells the
   * interface it may send go ponder, changes nothing in the engine. The UCI_Chess960 and
   * UCI_LimitStrength options are on for the value true, in any case, and off for any other.
   * UCI_Chess960 sets how castles are read and written from the next command on. Unrecognised
   * options are ignored.
   *
   * @param tokens The whitespace separated tokens of the command.
   * @throws IllegalArgumentException If the value of a Hash, Threads, Move Overhead, MultiPV or
   *                                  UCI_Elo option is not a whole number.
   */
  private void setOption(final String[] tokens) {
    final int nameIndex = indexOf(tokens, "name");
    final int valueIndex = indexOf(tokens, "value");
    if (nameIndex < 0 || valueIndex < nameIndex + 2 || valueIndex + 1 >= tokens.length) {
      return;
    }
    final String name = String.join(" ",
            Arrays.copyOfRange(tokens, nameIndex + 1, valueIndex));
    final String value = tokens[valueIndex + 1];
    if ("Hash".equalsIgnoreCase(name)) {
      resizeEngine(clamp(parseNumber(value, name), 1, MAXIMUM_TABLE_SIZE_MB), this.threadCount);
    } else if ("Threads".equalsIgnoreCase(name)) {
      resizeEngine(this.tableSizeMB, clamp(parseNumber(value, name), 1, MAXIMUM_THREAD_COUNT));
    } else if ("Move Overhead".equalsIgnoreCase(name)) {
      this.moveOverheadMillis = clamp(parseNumber(value, name), 0, MAXIMUM_MOVE_OVERHEAD_MILLIS);
    } else if ("MultiPV".equalsIgnoreCase(name)) {
      this.multiPv = clamp(parseNumber(value, name), 1, MAXIMUM_MULTI_PV);
    } else if ("UCI_Chess960".equalsIgnoreCase(name)) {
      this.chess960 = "true".equalsIgnoreCase(value);
    } else if ("UCI_LimitStrength".equalsIgnoreCase(name)) {
      this.strengthLimited = "true".equalsIgnoreCase(value);
    } else if ("UCI_Elo".equalsIgnoreCase(name)) {
      this.rating = clamp(parseNumber(value, name), SkillLevel.MINIMUM_RATING,
              SkillLevel.MAXIMUM_RATING);
    }
  }

  /**
   * Records the Hash and Threads values and, if either has changed and an engine exists, replaces
   * the engine as {@link #newGame} does. Without an engine none is created.
   *
   * @param newTableSizeMB The transposition table size in megabytes.
   * @param newThreadCount The search thread count.
   */
  private void resizeEngine(final int newTableSizeMB, final int newThreadCount) {
    final boolean changed = newTableSizeMB != this.tableSizeMB ||
            newThreadCount != this.threadCount;
    this.tableSizeMB = newTableSizeMB;
    this.threadCount = newThreadCount;
    if (changed && this.engine != null) {
      newGame();
    }
  }

  /**
   * Shuts the current engine down and creates a new one with the current Hash and Threads values,
   * which empties the transposition table and every table the search keeps between moves.
   */
  private void newGame() {
    shutdown();
    this.engine = createEngine();
  }

  /**
   * Returns a new engine with the current Hash and Threads values that passes each line of each
   * finished iteration to {@link #lineFinished} and writes its report line to {@link System#err}.
   *
   * @return The new engine.
   */
  private AlphaBeta createEngine() {
    final AlphaBeta created = new AlphaBeta(this.tableSizeMB, this.threadCount);
    created.setReportListener(System.err::println);
    created.setIterationListener(this::lineFinished);
    return created;
  }

  /**
   * Keeps a line of a finished iteration with the other lines of the iteration and, unless its
   * number is beyond those the MultiPV option asks for, reports it as an info line. Runs on the
   * search thread.
   *
   * @param line The record of the line.
   */
  private void lineFinished(final AlphaBeta.Iteration line) {
    if (line.line() == 1) {
      this.finishedLines.clear();
    }
    this.finishedLines.add(line);
    if (line.line() <= this.multiPv) {
      this.protocol.println(infoLine(this.board, line.depth(), line.selectiveDepth(), line.line(),
              line.score(), line.nodes(), this.engine.getTableUse(), line.millis(),
              line.principalVariation()));
    }
  }

  /**
   * Sets the position the next search runs from, either the standard starting position or a
   * position in Forsyth-Edwards Notation, followed by the moves given after the moves keyword.
   *
   * @param tokens The whitespace separated tokens of the command.
   * @throws IllegalArgumentException If the notation is malformed or a move is not legal in the
   *                                  position it is played from.
   */
  private void setPosition(final String[] tokens) {
    final int movesIndex = indexOf(tokens, "moves");
    final int end = movesIndex < 0 ? tokens.length : movesIndex;
    if (tokens.length < 2) {
      throw new IllegalArgumentException("A position command names no position");
    }
    if ("startpos".equals(tokens[1])) {
      this.board = Board.createStandardBoard();
    } else if ("fen".equals(tokens[1])) {
      this.board = FenParser.parse(String.join(" ",
              Arrays.copyOfRange(tokens, 2, end)));
    } else {
      throw new IllegalArgumentException("A position command names neither startpos nor fen");
    }
    for (int index = movesIndex + 1; movesIndex >= 0 && index < tokens.length; index++) {
      final Move move = resolve(tokens[index]);
      if (move == null) {
        throw new IllegalArgumentException("Move " + (index - movesIndex) + " is not legal: " +
                tokens[index]);
      }
      this.board.makeMove(move);
    }
  }

  /**
   * Searches the current position and reports the depth reached, the score, and the best move.
   * Every limit the command names holds, and the search is stopped by whichever is reached first:
   * nodes bounds the nodes the calling thread enters, as {@link AlphaBeta} counts them, movetime
   * bounds the milliseconds spent, and depth bounds the iterations. The clock of the side to move,
   * wtime or btime, gives the search two limits, using that side's increment, winc or binc, and
   * movestogo when the command names them: no iteration is started once the share
   * {@link TimeAllocation#clockAllocation(long, long, double, long)} gives, over
   * {@link TimeAllocation#DEFAULT_MOVES_TO_GO} moves when the command names no movestogo,
   * scaled by how settled the best move is and by the share of the search spent on it, or cut to a
   * tenth when the side to move has only one legal move, has passed, and the search is stopped
   * where it stands at {@link TimeAllocation#clockMaximum(long, long, long)}. Both hold back the
   * Move Overhead option's milliseconds of the remaining clock. The other side's clock is ignored.
   * Infinite adds no limit of its own, and the move is not reported until the stop command
   * arrives, even when the search has finished. A command naming neither a limit nor infinite
   * searches under a node limit of {@value #DEFAULT_NODE_LIMIT}.
   * <p>
   * Ponder searches the position, which holds the move the interface expects the opponent to play,
   * with every limit held, as {@link AlphaBeta#setPondering} describes, until the ponderhit command
   * arrives. The limits then apply as counted from the go command, so the time spent pondering
   * counts against them. The move is not reported before ponderhit or stop arrives, even when the
   * search has finished.
   * <p>
   * Searchmoves is followed by the moves the search chooses from, as
   * {@link AlphaBeta#setRootMoves} describes them, up to the next keyword of the command. Without
   * it, or with no move after it, the search chooses from every legal move.
   * <p>
   * The search finds as many lines as the MultiPV option asks for, as
   * {@link AlphaBeta#execute(Board, int, long, long, long)} describes them, and the move reported
   * is the first line's. The search runs on the search thread and this method returns once it has
   * started. Each line of each finished iteration is reported in an info line, as
   * {@link #infoLine} gives it. A search that returns no move, as one from a position with no
   * legal move does, is reported as the null move with no further info line. Otherwise a last info
   * line gives the depth of the deepest iteration finished and the score and line of the move
   * returned, as the first line, before the move itself. The move is followed by the second move
   * of that line, as the move to ponder on, when the line has one.
   * <p>
   * While the UCI_LimitStrength option is on, the {@link SkillLevel} that
   * {@link SkillLevel#forRating} gives for the UCI_Elo option plays the move: the search finds a
   * line for every move it chooses from, no deeper than the level searches, and the move reported,
   * with its own score and line, is the one the level chooses from them. In a position where
   * {@link SkillLevel#choosesLine} is {@code false} it is the best move found to that depth.
   *
   * @param tokens The whitespace separated tokens of the command.
   * @throws IllegalArgumentException If a limit is not a number, or a move after searchmoves is
   *                                  not legal in the current position.
   */
  private void go(final String[] tokens) {
    final boolean white = this.board.currentPlayer().getAlliance().isWhite();
    final int nodesIndex = indexOf(tokens, "nodes");
    final int moveTimeIndex = indexOf(tokens, "movetime");
    final int depthIndex = indexOf(tokens, "depth");
    final int clockIndex = indexOf(tokens, white ? "wtime" : "btime");
    final int incrementIndex = indexOf(tokens, white ? "winc" : "binc");
    final int movesToGoIndex = indexOf(tokens, "movestogo");
    long nodeLimit = AlphaBeta.UNLIMITED_NODES;
    long softTimeLimitMillis = AlphaBeta.UNLIMITED_TIME;
    long timeLimitMillis = AlphaBeta.UNLIMITED_TIME;
    int searchDepth = LIMIT_DEPTH;
    boolean limited = depthIndex >= 0;
    if (nodesIndex >= 0 && nodesIndex + 1 < tokens.length) {
      nodeLimit = parseLimit(tokens[nodesIndex + 1], "nodes");
      limited = true;
    }
    if (moveTimeIndex >= 0 && moveTimeIndex + 1 < tokens.length) {
      timeLimitMillis = parseLimit(tokens[moveTimeIndex + 1], "movetime");
      softTimeLimitMillis = timeLimitMillis;
      limited = true;
    }
    if (depthIndex >= 0 && depthIndex + 1 < tokens.length) {
      searchDepth = parseNumber(tokens[depthIndex + 1], "depth");
    }
    if (clockIndex >= 0 && clockIndex + 1 < tokens.length) {
      final long remainingMillis = parseLimit(tokens[clockIndex + 1], tokens[clockIndex]);
      long incrementMillis = 0;
      if (incrementIndex >= 0 && incrementIndex + 1 < tokens.length) {
        incrementMillis = parseLimit(tokens[incrementIndex + 1], tokens[incrementIndex]);
      }
      double movesToGo = TimeAllocation.DEFAULT_MOVES_TO_GO;
      if (movesToGoIndex >= 0 && movesToGoIndex + 1 < tokens.length) {
        movesToGo = Math.max(1, parseNumber(tokens[movesToGoIndex + 1], "movestogo"));
      }
      final long allocationMillis = TimeAllocation.clockAllocation(remainingMillis,
              incrementMillis, movesToGo, this.moveOverheadMillis);
      softTimeLimitMillis = Math.min(softTimeLimitMillis, allocationMillis);
      timeLimitMillis = Math.min(timeLimitMillis,
              TimeAllocation.clockMaximum(remainingMillis, allocationMillis,
                      this.moveOverheadMillis));
      limited = true;
    }
    final boolean infinite = indexOf(tokens, "infinite") >= 0;
    if (!limited && !infinite) {
      nodeLimit = DEFAULT_NODE_LIMIT;
    }

    final SkillLevel level = this.strengthLimited ?
            SkillLevel.forRating(this.rating, ThreadLocalRandom.current()) :
            SkillLevel.FULL_STRENGTH;
    final List<Move> searchMoves = searchMovesOf(tokens);
    final AlphaBeta searchEngine = engine();
    searchEngine.setRootMoves(searchMoves);
    searchEngine.setMultiPv(level.choosesLine(this.board) ? MoveGenerator.MAX_MOVES : this.multiPv);
    final boolean ponder = indexOf(tokens, "ponder") >= 0;
    searchEngine.setPondering(ponder);
    final Board position = this.board;
    final int depth = Math.min(searchDepth, level.getDepth(position));
    final long nodes = nodeLimit;
    final long softMillis = softTimeLimitMillis;
    final long hardMillis = timeLimitMillis;
    synchronized (this.searchLock) {
      this.searching = true;
      this.pondering = ponder;
    }
    this.searchThread.execute(() -> search(searchEngine, level, position, white, depth, nodes,
            softMillis, hardMillis, infinite, ponder));
  }

  /**
   * Returns the moves a go command lists after searchmoves.
   *
   * @param tokens The whitespace separated tokens of the command.
   * @return The moves, empty if the command lists none.
   * @throws IllegalArgumentException If a move is not legal in the current position.
   */
  private List<Move> searchMovesOf(final String[] tokens) {
    final List<Move> moves = new ArrayList<>();
    final int keywordIndex = indexOf(tokens, "searchmoves");
    if (keywordIndex < 0) {
      return moves;
    }
    for (int index = keywordIndex + 1;
         index < tokens.length && !GO_KEYWORDS.contains(tokens[index]); index++) {
      final Move move = resolve(tokens[index]);
      if (move == null) {
        throw new IllegalArgumentException("A move after searchmoves is not legal: " +
                tokens[index]);
      }
      moves.add(move);
    }
    return moves;
  }

  /**
   * Runs one search on the search thread and reports it, as {@link #go} describes, then marks the
   * search finished and withdraws any stop request it received. A search that fails with an
   * exception or error is written to {@link System#err} and the process exits with status
   * {@value #SEARCH_FAULT_STATUS}.
   *
   * @param searchEngine The engine to search on.
   * @param level The strength to choose the move at.
   * @param position The position to search, which no other thread may change until the search is
   *                 marked finished.
   * @param white Whether White is to move in the position.
   * @param searchDepth The depth of the last iteration.
   * @param nodeLimit The node limit, as {@link AlphaBeta#execute(Board, int, long, long, long)}
   *                  takes it.
   * @param softTimeLimitMillis The soft time limit, as that method takes it.
   * @param timeLimitMillis The time limit, as that method takes it.
   * @param infinite Whether to hold the move back until the stop command arrives.
   * @param ponder Whether to hold the move back until the ponderhit or stop command arrives.
   */
  private void search(final AlphaBeta searchEngine, final SkillLevel level, final Board position,
                      final boolean white, final int searchDepth, final long nodeLimit,
                      final long softTimeLimitMillis, final long timeLimitMillis,
                      final boolean infinite, final boolean ponder) {
    try {
      this.finishedLines.clear();
      final long start = System.nanoTime();
      final Move bestMove = searchEngine.execute(position, searchDepth, nodeLimit,
              softTimeLimitMillis, timeLimitMillis);
      final long millis = (System.nanoTime() - start) / 1_000_000L;
      if (ponder) {
        awaitPonderEnd();
      }
      if (infinite) {
        awaitStop();
      }
      final AlphaBeta.Iteration chosen =
              level.choosesLine(position) && !this.finishedLines.isEmpty() ?
                      level.chooseLine(this.finishedLines, ThreadLocalRandom.current()) : null;
      final int[] variation = chosen == null ? searchEngine.getLastPrincipalVariation() :
              chosen.principalVariation();
      final String notation = chosen == null ? notationOf(position, bestMove) :
              notationOf(position, variation[0]);
      if (NULL_MOVE_NOTATION.equals(notation)) {
        this.protocol.println("bestmove " + notation);
      } else {
        final int bestScore = white ? searchEngine.getLastScore() : -searchEngine.getLastScore();
        this.protocol.println(infoLine(position, searchEngine.getLastDepth(),
                chosen == null ? searchEngine.getLastSelectiveDepth() : chosen.selectiveDepth(), 1,
                chosen == null ? bestScore : chosen.score(), searchEngine.getNodeCount(),
                searchEngine.getTableUse(), millis, variation));
        this.protocol.println(variation.length > 1 ?
                "bestmove " + notation + " ponder " + notationOf(position, variation[1]) :
                "bestmove " + notation);
      }
    } catch (final RuntimeException | Error failure) {
      System.err.println("Search fault: " + failure);
      failure.printStackTrace(System.err);
      System.exit(SEARCH_FAULT_STATUS);
    } finally {
      synchronized (this.searchLock) {
        searchEngine.clearStopRequest();
        this.searching = false;
        this.stopReceived = false;
        this.pondering = false;
        this.searchLock.notifyAll();
      }
    }
  }

  /**
   * Returns an info line giving a search's depth and selective depth, the number of the line
   * reported, its score, the node count, speed, share of the transposition table in use, elapsed
   * time, and the line's principal variation. A score holding a checkmate is given as a distance to
   * mate rather than in centipawns. The pv field is left out when the variation is empty.
   *
   * @param position The position the search runs from.
   * @param depth The depth of the iteration reported.
   * @param selectiveDepth The {@link AlphaBeta.Iteration#selectiveDepth selective depth} of the
   *                       line.
   * @param line The number of the line reported, counted from one.
   * @param relativeScore The root score of the line from the point of view of the side to move.
   * @param nodes The nodes the search has entered.
   * @param tableUse The share of the transposition table in use, in thousandths, as
   *                 {@link AlphaBeta#getTableUse} gives it.
   * @param millis The milliseconds the search has run for.
   * @param variation The packed moves of the principal variation, from the root position.
   * @return The info line.
   */
  private String infoLine(final Board position, final int depth, final int selectiveDepth,
                          final int line, final int relativeScore, final long nodes,
                          final int tableUse, final long millis, final int[] variation) {
    final StringBuilder info = new StringBuilder("info depth ").append(depth)
            .append(" seldepth ").append(selectiveDepth)
            .append(" multipv ").append(line)
            .append(" score ").append(scoreOf(relativeScore))
            .append(" nodes ").append(nodes)
            .append(" nps ").append(nodes * 1000 / Math.max(1, millis))
            .append(" hashfull ").append(tableUse)
            .append(" time ").append(millis);
    if (variation.length > 0) {
      info.append(" pv");
      for (final int move : variation) {
        info.append(' ').append(notationOf(position, move));
      }
    }
    return info.toString();
  }

  /**
   * Returns a root score as the score field of an info line. A score at or beyond the mate
   * threshold is reported as the number of moves to the mate, positive when the side to move
   * delivers it and negative when the side to move is mated. Any other score is reported in
   * centipawns.
   *
   * @param relativeScore The root score from the point of view of the side to move.
   * @return The score field, holding either a distance to mate or a score in centipawns.
   */
  private static String scoreOf(final int relativeScore) {
    final int magnitude = Math.abs(relativeScore);
    if (magnitude < AlphaBeta.MATE_THRESHOLD) {
      return "cp " + relativeScore;
    }
    final int plies = AlphaBeta.MATE_VALUE - magnitude;
    final int moves = (plies + 1) / 2;
    return "mate " + (relativeScore < 0 ? -moves : moves);
  }

  /**
   * Returns the engine the next search runs on, creating one if there is none.
   *
   * @return The engine the next search runs on.
   */
  private AlphaBeta engine() {
    if (this.engine == null) {
      this.engine = createEngine();
    }
    return this.engine;
  }

  /**
   * Shuts the current engine down and discards it. Does nothing if there is none.
   */
  private void shutdown() {
    if (this.engine != null) {
      this.engine.shutdown();
      this.engine = null;
    }
  }

  /**
   * Returns the legal move the given notation names in the current position, in the notation the
   * class description gives. Each legal move is made and unmade to read its notation, and the board
   * is left as it was.
   *
   * @param notation The notation naming the move.
   * @return The move the notation names, or {@code null} if no legal move in this position carries
   *     it.
   */
  private Move resolve(final String notation) {
    for (final Move move : this.board.currentPlayer().getPseudoLegalMoves()) {
      if (!this.board.isLegal(move)) {
        continue;
      }
      this.board.makeMove(move);
      final boolean matches;
      try {
        matches = notationAfter(this.board, move).equals(notation);
      } finally {
        this.board.unmakeMove();
      }
      if (matches) {
        return move;
      }
    }
    return null;
  }

  /**
   * Returns a move of the given position in the notation the class description gives. The move is
   * made and unmade to read its notation, and the board is left as it was.
   *
   * @param position The position the move is played from.
   * @param move The move to render.
   * @return The notation of the move, or the null move notation if there is none.
   */
  private String notationOf(final Board position, final Move move) {
    if (move == null || move == Move.nullMove()) {
      return NULL_MOVE_NOTATION;
    }
    position.makeMove(move);
    try {
      return notationAfter(position, move);
    } finally {
      position.unmakeMove();
    }
  }

  /**
   * Returns a move in the notation the class description gives, read from the board it produced.
   *
   * @param resultingBoard The board produced by executing the move.
   * @param move The move to render.
   * @return The notation of the move.
   */
  private String notationAfter(final Board resultingBoard, final Move move) {
    if (this.chess960 && move.isCastlingMove()) {
      return castleNotation(resultingBoard, move.getCurrentCoordinate(),
              move.getDestinationCoordinate());
    }
    return move.toLongAlgebraicNotation(resultingBoard);
  }

  /**
   * Returns a packed move of the given position, or of a position reached from it, in the notation
   * the class description gives: its origin and destination squares, followed by the lower case
   * letter of the piece a promotion makes.
   *
   * @param position The position the search runs from.
   * @param move The packed move.
   * @return The notation of the move.
   */
  private String notationOf(final Board position, final int move) {
    if (this.chess960 && MoveCode.isCastle(move)) {
      return castleNotation(position, MoveCode.origin(move), MoveCode.destination(move));
    }
    final String notation = BoardUtils.squareName(MoveCode.origin(move)) +
            BoardUtils.squareName(MoveCode.destination(move));
    final Piece.PieceType promotion = MoveCode.promotionType(move);
    return promotion == null ? notation : notation + promotion.toString().toLowerCase();
  }

  /**
   * Returns a castle as the king's origin square followed by the square of the rook it castles
   * with.
   *
   * @param position A board of the game the castle is played in, whose
   *                 {@link Board#castlingRookSquare castling rook squares} it uses.
   * @param origin The king's origin square.
   * @param destination The king's destination square, on the g-file or the c-file.
   * @return The notation of the castle.
   */
  private static String castleNotation(final Board position, final int origin,
                                       final int destination) {
    final boolean white = destination >= BoardUtils.NUM_TILES - BoardUtils.NUM_TILES_PER_ROW;
    final boolean kingSide = destination % BoardUtils.NUM_TILES_PER_ROW == KING_SIDE_CASTLE_FILE;
    return BoardUtils.squareName(origin) +
            BoardUtils.squareName(position.castlingRookSquare(white, kingSide));
  }

  /**
   * Returns the index of a keyword among the tokens of a command.
   *
   * @param tokens The whitespace separated tokens of the command.
   * @param keyword The keyword to find.
   * @return The index of the first occurrence of the keyword, or minus one if it is absent.
   */
  private static int indexOf(final String[] tokens, final String keyword) {
    for (int index = 0; index < tokens.length; index++) {
      if (keyword.equals(tokens[index])) {
        return index;
      }
    }
    return -1;
  }

  /**
   * Reads a whole number from a command token, allowing values beyond the range of an int.
   *
   * @param token The token to read.
   * @param field The name of the field the token belongs to, used in the fault message.
   * @return The number the token holds.
   * @throws IllegalArgumentException If the token is not a whole number.
   */
  private static long parseLimit(final String token, final String field) {
    try {
      return Long.parseLong(token);
    } catch (final NumberFormatException exception) {
      throw new IllegalArgumentException("The " + field + " field is not a number: " + token);
    }
  }

  /**
   * Reads a whole number from a command token.
   *
   * @param token The token to read.
   * @param field The name of the field the token belongs to, used in the fault message.
   * @return The number the token holds.
   * @throws IllegalArgumentException If the token is not a whole number.
   */
  private static int parseNumber(final String token, final String field) {
    try {
      return Integer.parseInt(token);
    } catch (final NumberFormatException exception) {
      throw new IllegalArgumentException("The " + field + " field is not a number: " + token);
    }
  }

  /**
   * Returns a value brought within the given range.
   *
   * @param value The value to bring within range.
   * @param minimum The smallest value allowed.
   * @param maximum The largest value allowed.
   * @return The value, or the nearer bound if it lies outside the range.
   */
  private static int clamp(final int value, final int minimum, final int maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }
}