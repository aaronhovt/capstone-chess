package engine.uci;

import engine.board.Board;
import engine.board.Move;
import engine.network.VectorModule;
import engine.search.AlphaBeta;
import engine.testing.FenParser;
import engine.testing.Perft;

import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.util.Arrays;

/**
 * The engine as a Universal Chess Interface program: it reads commands from standard input, holds
 * the position they describe, and answers a search command with the move {@link AlphaBeta}
 * returns.
 * <p>
 * The commands are uci, isready, setoption for the Hash, Threads and Move Overhead options,
 * ucinewgame, position, go with a node, move time, depth or clock limit, and quit. Any other
 * command is ignored. There is no stop command and no infinite search: commands are not read
 * while a search runs.
 * <p>
 * Standard output carries nothing but protocol lines. {@link #main} keeps its own handle to it and
 * redirects {@link System#out} to standard error before any command is read, so the report lines
 * {@link AlphaBeta} prints, and anything else written to {@link System#out}, go to standard error.
 * <p>
 * Moves are read and written in the long algebraic notation
 * {@link Perft#longAlgebraicNotation(Move, Board)} produces. A command that names an illegal move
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

  /** The moves a clock is divided over when the go command names no movestogo. */
  private static final int DEFAULT_MOVES_TO_GO = 30;

  /**
   * The milliseconds of the remaining clock a search never plans to spend, used until the Move
   * Overhead option sets another.
   */
  private static final int DEFAULT_MOVE_OVERHEAD_MILLIS = 50;

  /** The largest value in milliseconds the Move Overhead option accepts. */
  private static final int MAXIMUM_MOVE_OVERHEAD_MILLIS = 5000;

  /** The multiple of a move's clock allocation a search under a clock may run for at most. */
  private static final long CLOCK_MAXIMUM_FACTOR = 3;

  /** The long algebraic notation reported when a search returns no move. */
  private static final String NULL_MOVE_NOTATION = "0000";

  /** The exit status used when a command names an illegal move or a malformed position. */
  private static final int PROTOCOL_FAULT_STATUS = 2;

  /** The channel protocol lines are written to, held separately from {@link System#out}. */
  private final PrintStream protocol;

  /** The position the next search runs from. */
  private Board board = Board.createStandardBoard();

  /** The engine the next search runs on, created on first use and replaced by a new game. */
  private AlphaBeta engine;

  /** The transposition table size in megabytes the next engine is created with. */
  private int tableSizeMB = DEFAULT_TABLE_SIZE_MB;

  /** The search thread count the next engine is created with. */
  private int threadCount = DEFAULT_THREAD_COUNT;

  /** The milliseconds of the remaining clock a search never plans to spend. */
  private int moveOverheadMillis = DEFAULT_MOVE_OVERHEAD_MILLIS;

  /**
   * Creates an engine that writes its protocol lines to the given stream. {@link #main} creates
   * it with standard output; anything else the engine writes goes to {@link System#out}.
   *
   * @param protocol The channel protocol lines are written to.
   */
  public UciEngine(final PrintStream protocol) {
    this.protocol = protocol;
  }

  /**
   * Runs the command loop on standard input. Standard output is kept as the protocol channel and
   * {@link System#out} is redirected to standard error before any command is read. Started without
   * the module {@value VectorModule#NAME}, it runs the engine in a new Java process that has it, as
   * {@link VectorModule#relaunchIfMissing} describes.
   *
   * @param args The command line arguments, which are ignored.
   * @throws IOException If standard input cannot be read.
   */
  public static void main(final String[] args) throws IOException {
    VectorModule.relaunchIfMissing(UciEngine.class, args);
    final PrintStream protocol = new PrintStream(new FileOutputStream(FileDescriptor.out), true);
    System.setOut(System.err);
    try (BufferedReader input = new BufferedReader(new InputStreamReader(System.in))) {
      new UciEngine(protocol).run(input);
    }
  }

  /**
   * Reads and answers commands until the quit command arrives or the input ends, then shuts the
   * engine down. A protocol fault is written to {@link System#out} with the command that caused it,
   * and the process exits with status {@value #PROTOCOL_FAULT_STATUS}.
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
        System.out.println("Protocol fault: " + exception.getMessage());
        System.out.println("Command: " + command);
        shutdown();
        System.exit(PROTOCOL_FAULT_STATUS);
      }
    }
    shutdown();
  }

  /**
   * Answers one command.
   *
   * @param tokens The whitespace separated tokens of the command.
   * @return {@code true} to keep reading commands, {@code false} to stop.
   * @throws IllegalArgumentException If the command names an illegal move or a malformed position,
   *                                  or a number field holds something else.
   */
  private boolean handle(final String[] tokens) {
    switch (tokens[0]) {
      case "uci" -> identify();
      case "isready" -> this.protocol.println("readyok");
      case "setoption" -> setOption(tokens);
      case "ucinewgame" -> newGame();
      case "position" -> setPosition(tokens);
      case "go" -> go(tokens);
      case "quit" -> {
        return false;
      }
      default -> {
      }
    }
    return true;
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
   * Records an option value. A Hash or Threads value is applied to the engine created by the next
   * new game, or by the first search when no engine exists, not to an engine already created. A
   * Move Overhead value applies from the next search. Values outside an option's range are
   * clamped to it. Unrecognised options are ignored.
   *
   * @param tokens The whitespace separated tokens of the command.
   * @throws IllegalArgumentException If the value is not a whole number.
   */
  private void setOption(final String[] tokens) {
    final int nameIndex = indexOf(tokens, "name");
    final int valueIndex = indexOf(tokens, "value");
    if (nameIndex < 0 || valueIndex < nameIndex + 2 || valueIndex + 1 >= tokens.length) {
      return;
    }
    final String name = String.join(" ",
            Arrays.copyOfRange(tokens, nameIndex + 1, valueIndex));
    final int value = parseNumber(tokens[valueIndex + 1], name);
    if ("Hash".equalsIgnoreCase(name)) {
      this.tableSizeMB = clamp(value, 1, MAXIMUM_TABLE_SIZE_MB);
    } else if ("Threads".equalsIgnoreCase(name)) {
      this.threadCount = clamp(value, 1, MAXIMUM_THREAD_COUNT);
    } else if ("Move Overhead".equalsIgnoreCase(name)) {
      this.moveOverheadMillis = clamp(value, 0, MAXIMUM_MOVE_OVERHEAD_MILLIS);
    }
  }

  /**
   * Shuts the current engine down and creates a new one with the current Hash and Threads values,
   * which empties the transposition table and every table the search keeps between moves.
   */
  private void newGame() {
    shutdown();
    this.engine = new AlphaBeta(LIMIT_DEPTH, this.tableSizeMB, this.threadCount);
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
   * {@link #clockAllocation(long, long, int, long)} gives,
   * scaled by how settled the best move is and by the share of the search spent on it, or cut to a
   * tenth when the side to move has only one legal move, has passed, and the search is stopped
   * where it stands at {@link #clockMaximum(long, long, long)}. Both hold back the Move Overhead
   * option's milliseconds of the remaining clock. The other side's clock is ignored. A command
   * naming no limit searches under a node limit of {@value #DEFAULT_NODE_LIMIT}. A search that
   * returns no move, as one from a position with no legal move does, is reported as the null move
   * with no info line. Otherwise an info line gives the depth reached and the score, a score
   * holding a checkmate being reported as a distance to mate rather than in centipawns.
   *
   * @param tokens The whitespace separated tokens of the command.
   * @throws IllegalArgumentException If a limit is not a number.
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
      int movesToGo = DEFAULT_MOVES_TO_GO;
      if (movesToGoIndex >= 0 && movesToGoIndex + 1 < tokens.length) {
        movesToGo = Math.max(1, parseNumber(tokens[movesToGoIndex + 1], "movestogo"));
      }
      final long allocationMillis = clockAllocation(remainingMillis, incrementMillis, movesToGo,
              this.moveOverheadMillis);
      softTimeLimitMillis = Math.min(softTimeLimitMillis, allocationMillis);
      timeLimitMillis = Math.min(timeLimitMillis,
              clockMaximum(remainingMillis, allocationMillis, this.moveOverheadMillis));
      limited = true;
    }
    if (!limited) {
      nodeLimit = DEFAULT_NODE_LIMIT;
    }

    final Move bestMove = engine().execute(this.board, searchDepth, nodeLimit,
            softTimeLimitMillis, timeLimitMillis);
    final String notation = notationOf(bestMove);
    if (!NULL_MOVE_NOTATION.equals(notation)) {
      final double score = engine().getLastScore();
      final double relativeScore = white ? score : -score;
      this.protocol.println("info depth " + engine().getLastDepth() + " score " +
              scoreOf(relativeScore));
    }
    this.protocol.println("bestmove " + notation);
  }

  /**
   * Returns the milliseconds a search under a game clock plans to spend on this move: an even share
   * of the remaining time over the moves left to play, plus three quarters of the increment. The
   * result never exceeds the remaining time less the move overhead, and is at least one
   * millisecond even when the clock is empty or negative.
   *
   * @param remainingMillis The milliseconds left on the clock of the side to move.
   * @param incrementMillis The milliseconds added to that clock after each move.
   * @param movesToGo The moves left to play before the clock is next replenished, at least one.
   * @param overheadMillis The milliseconds of the remaining clock the search never plans to spend.
   * @return The time limit for this move in milliseconds.
   */
  private static long clockAllocation(final long remainingMillis, final long incrementMillis,
                                      final int movesToGo, final long overheadMillis) {
    final long share = remainingMillis / movesToGo + incrementMillis * 3 / 4;
    return Math.max(1, Math.min(share, remainingMillis - overheadMillis));
  }

  /**
   * Returns the most milliseconds a search under a game clock may spend on this move:
   * {@link #CLOCK_MAXIMUM_FACTOR} times its allocation. The result never exceeds the remaining
   * time less the move overhead, and is at least one millisecond.
   *
   * @param remainingMillis The milliseconds left on the clock of the side to move.
   * @param allocationMillis The milliseconds {@link #clockAllocation(long, long, int, long)} gave
   *                         the move.
   * @param overheadMillis The milliseconds of the remaining clock the search never plans to spend.
   * @return The time limit at which the search is stopped, in milliseconds.
   */
  private static long clockMaximum(final long remainingMillis, final long allocationMillis,
                                   final long overheadMillis) {
    return Math.max(1, Math.min(allocationMillis * CLOCK_MAXIMUM_FACTOR,
            remainingMillis - overheadMillis));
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
  private static String scoreOf(final double relativeScore) {
    final double magnitude = Math.abs(relativeScore);
    if (magnitude < AlphaBeta.MATE_THRESHOLD) {
      return "cp " + Math.round(relativeScore);
    }
    final long plies = Math.round(AlphaBeta.MATE_VALUE - magnitude);
    final long moves = (plies + 1) / 2;
    return "mate " + (relativeScore < 0 ? -moves : moves);
  }

  /**
   * Returns the engine the next search runs on, creating one if there is none.
   *
   * @return The engine the next search runs on.
   */
  private AlphaBeta engine() {
    if (this.engine == null) {
      this.engine = new AlphaBeta(LIMIT_DEPTH, this.tableSizeMB, this.threadCount);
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
   * Returns the legal move the given long algebraic notation names in the current position. Each
   * legal move is made and unmade to read its notation, and the board is left as it was.
   *
   * @param notation The long algebraic notation naming the move.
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
        matches = Perft.longAlgebraicNotation(move, this.board).equals(notation);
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
   * Returns a move of the current position in long algebraic notation. The move is made and
   * unmade to read its notation, and the board is left as it was.
   *
   * @param move The move to render.
   * @return The long algebraic notation of the move, or the null move notation if there is none.
   */
  private String notationOf(final Move move) {
    if (move == null || move == Move.nullMove()) {
      return NULL_MOVE_NOTATION;
    }
    this.board.makeMove(move);
    try {
      return Perft.longAlgebraicNotation(move, this.board);
    } finally {
      this.board.unmakeMove();
    }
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