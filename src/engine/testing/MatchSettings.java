package engine.testing;

import java.math.BigDecimal;
import java.nio.file.Path;

/**
 * What a match is played under.
 *
 * @param engineACommand The command line starting the first engine.
 * @param engineBCommand The command line starting the second engine.
 * @param limitA What stops a search by the first engine, or {@code null} under a time control.
 * @param limitB What stops a search by the second engine, or {@code null} under a time control.
 * @param timeControl The game clock both engines play on, or {@code null} if each search is held
 *                    to a limit instead.
 * @param tableSizeMB The transposition table size in megabytes given to each engine.
 * @param threadsA The number of search threads the first engine is given.
 * @param threadsB The number of search threads the second engine is given.
 * @param bookPath The path of the opening book.
 * @param pairs The number of openings played, each of them played twice.
 * @param seed The seed the book shuffle uses.
 * @param openingIndex The only book line to play, or minus one to draw lines from the shuffle.
 * @param useBook {@code false} to play every game from the standard starting position.
 * @param plyCap The largest number of plies a game may reach.
 * @param adjudicate {@code true} to end a game the engines agree is decided or is level.
 * @param resignScore The score a side must be ahead by for a ply to count towards a win.
 * @param resignPlies The number of consecutive plies at the resign score that win a game.
 * @param drawScore The score a position must be within for a ply to count towards a draw.
 * @param drawPlies The number of consecutive plies within the draw score that draw a game.
 * @param drawAfter The ply a game must have reached before it may be drawn on score.
 * @param sequentialTest The hypotheses the games are weighed between, or {@code null} to play
 *                       every pair asked for.
 * @param concurrency The number of pairs played at once.
 * @param timeoutSeconds The longest an engine may take to answer.
 * @param logDirectory The directory the engine logs are written to.
 * @param resultsPath The file every finished pair is appended to.
 * @param resume {@code true} to continue the match the results file records rather than start
 *     anew.
 * @param verbose {@code true} to report every move and the moves of every game.
 *
 * @author Aaron Ho
 */
public record MatchSettings(String engineACommand, String engineBCommand,
                            EngineProcess.Limit limitA, EngineProcess.Limit limitB,
                            TimeControl timeControl, int tableSizeMB, int threadsA, int threadsB,
                            String bookPath, int pairs,
                            long seed, int openingIndex, boolean useBook, int plyCap,
                            boolean adjudicate, int resignScore, int resignPlies, int drawScore,
                            int drawPlies, int drawAfter,
                            MatchStatistics.SequentialTest sequentialTest, int concurrency,
                            long timeoutSeconds, String logDirectory, String resultsPath,
                            boolean resume, boolean verbose) {

  /** The node limit used for each move when no other limit is given. */
  private static final long DEFAULT_NODE_LIMIT = 100_000;

  /** The transposition table size in megabytes given to each engine when no other size is given. */
  private static final int DEFAULT_TABLE_SIZE_MB = 64;

  /** The number of search threads given to each engine when no other number is given. */
  private static final int DEFAULT_THREADS = 1;

  /** The largest number of search threads an engine may be given, the UCI engine's limit. */
  private static final int MAXIMUM_THREADS = 64;

  /**
   * The largest number of plies a game may reach before it is stopped, when no other cap is given.
   */
  private static final int DEFAULT_PLY_CAP = 300;

  /** The score a side must be ahead by for a ply to count towards a win, by default. */
  private static final int DEFAULT_RESIGN_SCORE = 800;

  /** The number of consecutive plies at the resign score that win a game, by default. */
  private static final int DEFAULT_RESIGN_PLIES = 8;

  /** The score a position must be within for a ply to count towards a draw, by default. */
  private static final int DEFAULT_DRAW_SCORE = 10;

  /** The number of consecutive plies within the draw score that draw a game, by default. */
  private static final int DEFAULT_DRAW_PLIES = 8;

  /** The ply a game must have reached before it may be drawn on score, by default. */
  private static final int DEFAULT_DRAW_AFTER = 80;

  /** The Elo difference the null hypothesis holds when no other difference is given. */
  private static final double DEFAULT_NULL_ELO = 0.0;

  /** The Elo difference the alternative hypothesis holds when no other difference is given. */
  private static final double DEFAULT_GAIN_ELO = 5.0;

  /** The chance of accepting the alternative when the null holds, when no other rate is given. */
  private static final double DEFAULT_FALSE_POSITIVE_RATE = 0.05;

  /** The chance of accepting the null when the alternative holds, when no other rate is given. */
  private static final double DEFAULT_FALSE_NEGATIVE_RATE = 0.05;

  /** The time an engine is allowed to take to answer, in seconds, when no other time is given. */
  private static final long DEFAULT_TIMEOUT_SECONDS = 60;

  /** The directory the engine logs are written to when no other directory is given. */
  private static final String DEFAULT_LOG_DIRECTORY = "out/match-logs";

  /** The name of the results file, in the log directory, when no other file is given. */
  private static final String DEFAULT_RESULTS_FILE_NAME = "results.txt";

  /** The number of openings played when no other number is given. */
  private static final int DEFAULT_PAIRS = 1;

  /** The seed the book shuffle uses when no other seed is given. */
  private static final long DEFAULT_SEED = 1;

  /** The number of pairs played at once when no other number is given. */
  private static final int DEFAULT_CONCURRENCY = 1;

  /**
   * Reads settings from command line arguments. The argument --nodes sets the node limit of both
   * engines, and --nodes-a and --nodes-b each set the limit of one engine and override --nodes
   * whatever order they are given in. The argument --movetime and its two counterparts state a
   * move time the same way, in place of a node limit rather than alongside one, and --tc states
   * a time control for both engines in place of either. The argument --threads and its two
   * counterparts set the search thread counts the same way as --nodes. Adjudication is on unless
   * --no-adjudication is given, and the sequential test is off unless --sprt is given.
   *
   * @param args The command line arguments, as described by the usage text.
   * @return The settings the arguments describe, or {@code null} if they asked for the usage
   *     text.
   * @throws IllegalArgumentException If an argument is unrecognised, names no value, holds a
   *                                  value that is not a number, if either engine command line
   *                                  is missing, if fewer than one pair is asked for, if
   *                                  arguments naming different openings are given together, if
   *                                  a thread count is below one or above 64, if
   *                                  an adjudication value is out of range, if an adjudication
   *                                  value is given with --no-adjudication, if fewer than one
   *                                  pair is played at once, if a sequential
   *                                  test value is given without --sprt, if the sequential
   *                                  test values do not state a test, if more than one of node
   *                                  limits, move times and a time control are given, if a move
   *                                  time is given for one engine alone, if a time control is
   *                                  not written as one, or if a move time or the base time of
   *                                  a time control is not shorter than the timeout.
   */
  public static MatchSettings read(final String[] args) {
    String engineACommand = null;
    String engineBCommand = null;
    Long nodeLimitBoth = null;
    Long nodeLimitA = null;
    Long nodeLimitB = null;
    String nodeArgument = null;
    Long moveTimeBoth = null;
    Long moveTimeA = null;
    Long moveTimeB = null;
    String moveTimeArgument = null;
    TimeControl timeControl = null;
    int tableSizeMB = DEFAULT_TABLE_SIZE_MB;
    int threadsBoth = DEFAULT_THREADS;
    Integer threadsA = null;
    Integer threadsB = null;
    String bookPath = OpeningBook.DEFAULT_BOOK_PATH;
    int pairs = DEFAULT_PAIRS;
    boolean pairsGiven = false;
    long seed = DEFAULT_SEED;
    int openingIndex = -1;
    boolean useBook = true;
    int plyCap = DEFAULT_PLY_CAP;
    boolean adjudicate = true;
    int resignScore = DEFAULT_RESIGN_SCORE;
    int resignPlies = DEFAULT_RESIGN_PLIES;
    int drawScore = DEFAULT_DRAW_SCORE;
    int drawPlies = DEFAULT_DRAW_PLIES;
    int drawAfter = DEFAULT_DRAW_AFTER;
    String tuningArgument = null;
    boolean sprt = false;
    double nullElo = DEFAULT_NULL_ELO;
    double gainElo = DEFAULT_GAIN_ELO;
    double falsePositiveRate = DEFAULT_FALSE_POSITIVE_RATE;
    double falseNegativeRate = DEFAULT_FALSE_NEGATIVE_RATE;
    String testArgument = null;
    int concurrency = DEFAULT_CONCURRENCY;
    long timeoutSeconds = DEFAULT_TIMEOUT_SECONDS;
    String logDirectory = DEFAULT_LOG_DIRECTORY;
    String resultsPath = null;
    boolean resume = false;
    boolean verbose = false;

    for (int index = 0; index < args.length; index++) {
      final String argument = args[index];
      if ("--help".equals(argument)) {
        return null;
      }
      if ("--nobook".equals(argument)) {
        useBook = false;
        continue;
      }
      if ("--no-adjudication".equals(argument)) {
        adjudicate = false;
        continue;
      }
      if ("--sprt".equals(argument)) {
        sprt = true;
        continue;
      }
      if ("--verbose".equals(argument)) {
        verbose = true;
        continue;
      }
      if ("--resume".equals(argument)) {
        resume = true;
        continue;
      }
      final String value = valueOf(args, index, argument);
      switch (argument) {
        case "--engine-a" -> engineACommand = value;
        case "--engine-b" -> engineBCommand = value;
        case "--nodes" -> {
          nodeLimitBoth = number(value, argument);
          nodeArgument = argument;
        }
        case "--nodes-a" -> {
          nodeLimitA = number(value, argument);
          nodeArgument = argument;
        }
        case "--nodes-b" -> {
          nodeLimitB = number(value, argument);
          nodeArgument = argument;
        }
        case "--movetime" -> {
          moveTimeBoth = number(value, argument);
          moveTimeArgument = argument;
        }
        case "--movetime-a" -> {
          moveTimeA = number(value, argument);
          moveTimeArgument = argument;
        }
        case "--movetime-b" -> {
          moveTimeB = number(value, argument);
          moveTimeArgument = argument;
        }
        case "--tc" -> timeControl = TimeControl.parse(value, argument);
        case "--hash" -> tableSizeMB = (int) number(value, argument);
        case "--threads" -> threadsBoth = (int) number(value, argument);
        case "--threads-a" -> threadsA = (int) number(value, argument);
        case "--threads-b" -> threadsB = (int) number(value, argument);
        case "--book" -> bookPath = value;
        case "--pairs" -> {
          pairs = (int) number(value, argument);
          pairsGiven = true;
        }
        case "--seed" -> seed = number(value, argument);
        case "--opening" -> openingIndex = (int) number(value, argument);
        case "--plycap" -> plyCap = (int) number(value, argument);
        case "--resign-score" -> {
          resignScore = (int) number(value, argument);
          tuningArgument = argument;
        }
        case "--resign-plies" -> {
          resignPlies = (int) number(value, argument);
          tuningArgument = argument;
        }
        case "--draw-score" -> {
          drawScore = (int) number(value, argument);
          tuningArgument = argument;
        }
        case "--draw-plies" -> {
          drawPlies = (int) number(value, argument);
          tuningArgument = argument;
        }
        case "--draw-after" -> {
          drawAfter = (int) number(value, argument);
          tuningArgument = argument;
        }
        case "--elo0" -> {
          nullElo = decimal(value, argument);
          testArgument = argument;
        }
        case "--elo1" -> {
          gainElo = decimal(value, argument);
          testArgument = argument;
        }
        case "--alpha" -> {
          falsePositiveRate = decimal(value, argument);
          testArgument = argument;
        }
        case "--beta" -> {
          falseNegativeRate = decimal(value, argument);
          testArgument = argument;
        }
        case "--concurrency" -> concurrency = (int) number(value, argument);
        case "--timeout" -> timeoutSeconds = number(value, argument);
        case "--logs" -> logDirectory = value;
        case "--results" -> resultsPath = value;
        default -> throw new IllegalArgumentException("Unrecognised argument: " + argument);
      }
      index++;
    }

    if (engineACommand == null || engineBCommand == null) {
      throw new IllegalArgumentException("Both --engine-a and --engine-b must name a command " +
              "line");
    }
    if (pairs < 1) {
      throw new IllegalArgumentException("The value of --pairs must be at least one");
    }
    if (concurrency < 1) {
      throw new IllegalArgumentException("The value of --concurrency must be at least one");
    }
    if (threadsA == null) {
      threadsA = threadsBoth;
    }
    if (threadsB == null) {
      threadsB = threadsBoth;
    }
    if (Math.min(threadsA, threadsB) < 1 || Math.max(threadsA, threadsB) > MAXIMUM_THREADS) {
      throw new IllegalArgumentException("A search thread count must be from one to " +
              MAXIMUM_THREADS);
    }
    if (openingIndex >= 0) {
      if (!useBook) {
        throw new IllegalArgumentException("The argument --opening names a book line, so it " +
                "cannot be given with --nobook");
      }
      if (pairsGiven && pairs != 1) {
        throw new IllegalArgumentException("The argument --opening names the only line to " +
                "play, so it cannot be given with --pairs " + pairs);
      }
      pairs = 1;
    }
    if (!adjudicate && tuningArgument != null) {
      throw new IllegalArgumentException("The argument " + tuningArgument + " tunes " +
              "adjudication, so it cannot be given with --no-adjudication");
    }
    if (resignScore < 0 || drawScore < 0 || drawAfter < 0) {
      throw new IllegalArgumentException("The values of --resign-score, --draw-score and " +
              "--draw-after cannot be negative");
    }
    if (resignPlies < 1 || drawPlies < 1) {
      throw new IllegalArgumentException("The values of --resign-plies and --draw-plies must " +
              "be at least one");
    }
    if (!sprt && testArgument != null) {
      throw new IllegalArgumentException("The argument " + testArgument + " states the " +
              "sequential test, so it cannot be given without --sprt");
    }
    if (nodeArgument != null && moveTimeArgument != null) {
      throw new IllegalArgumentException("The arguments " + nodeArgument + " and " +
              moveTimeArgument + " measure effort differently, so they cannot be given " +
              "together");
    }
    if (timeControl != null && (nodeArgument != null || moveTimeArgument != null)) {
      throw new IllegalArgumentException("The arguments --tc and " +
              (nodeArgument != null ? nodeArgument : moveTimeArgument) + " measure effort " +
              "differently, so they cannot be given together");
    }
    if (moveTimeArgument != null && moveTimeBoth == null &&
            (moveTimeA == null || moveTimeB == null)) {
      throw new IllegalArgumentException("The arguments --movetime-a and --movetime-b each set " +
              "the move time of one engine, so either both of them or --movetime must be given");
    }
    final MatchStatistics.SequentialTest sequentialTest = sprt ?
            new MatchStatistics.SequentialTest(nullElo, gainElo, falsePositiveRate,
                    falseNegativeRate) : null;
    final EngineProcess.Limit limitA;
    final EngineProcess.Limit limitB;
    if (timeControl != null) {
      limitA = null;
      limitB = null;
      if (timeControl.baseMillis() >= timeoutSeconds * 1000) {
        throw new IllegalArgumentException("The base time of --tc must be shorter than the " +
                "value of --timeout, which is " + timeoutSeconds + " seconds");
      }
    } else if (moveTimeArgument == null) {
      final long shared = nodeLimitBoth == null ? DEFAULT_NODE_LIMIT : nodeLimitBoth;
      limitA = EngineProcess.Limit.ofNodes(nodeLimitA == null ? shared : nodeLimitA);
      limitB = EngineProcess.Limit.ofNodes(nodeLimitB == null ? shared : nodeLimitB);
    } else {
      limitA = EngineProcess.Limit.ofMoveTime(moveTimeA == null ? moveTimeBoth : moveTimeA);
      limitB = EngineProcess.Limit.ofMoveTime(moveTimeB == null ? moveTimeBoth : moveTimeB);
      if (Math.min(limitA.moveTimeMillis(), limitB.moveTimeMillis()) < 1) {
        throw new IllegalArgumentException("A move time must be at least one millisecond");
      }
      if (Math.max(limitA.moveTimeMillis(), limitB.moveTimeMillis()) >= timeoutSeconds * 1000) {
        throw new IllegalArgumentException("A move time must be shorter than the value of " +
                "--timeout, which is " + timeoutSeconds + " seconds");
      }
    }
    if (resultsPath == null) {
      resultsPath = Path.of(logDirectory, DEFAULT_RESULTS_FILE_NAME).toString();
    }
    return new MatchSettings(engineACommand, engineBCommand, limitA, limitB, timeControl,
            tableSizeMB, threadsA, threadsB, bookPath, pairs, seed, openingIndex, useBook, plyCap,
            adjudicate, resignScore, resignPlies, drawScore, drawPlies, drawAfter, sequentialTest,
            concurrency, timeoutSeconds, logDirectory, resultsPath, resume, verbose);
  }

  /**
   * Reads the value following an argument.
   *
   * @param args The command line arguments.
   * @param index The position of the argument the value follows.
   * @param argument The argument the value follows, used in the fault message.
   * @return The value following the argument.
   * @throws IllegalArgumentException If the argument is the last one.
   */
  private static String valueOf(final String[] args, final int index, final String argument) {
    if (index + 1 >= args.length) {
      throw new IllegalArgumentException("The argument " + argument + " names no value");
    }
    return args[index + 1];
  }

  /**
   * Reads a whole number from a command line value.
   *
   * @param value The value to read.
   * @param argument The argument the value follows, used in the fault message.
   * @return The number the value holds.
   * @throws IllegalArgumentException If the value is not a whole number.
   */
  private static long number(final String value, final String argument) {
    try {
      return Long.parseLong(value);
    } catch (final NumberFormatException exception) {
      throw new IllegalArgumentException("The value of " + argument + " is not a number: " +
              value);
    }
  }

  /**
   * Reads a decimal number from a command line value.
   *
   * @param value The value to read.
   * @param argument The argument the value follows, used in the fault message.
   * @return The number the value holds.
   * @throws IllegalArgumentException If the value is not a decimal number.
   */
  private static double decimal(final String value, final String argument) {
    try {
      return Double.parseDouble(value);
    } catch (final NumberFormatException exception) {
      throw new IllegalArgumentException("The value of " + argument + " is not a number: " +
              value);
    }
  }

  /**
   * Prints how SelfPlayMatch is run: its arguments and their defaults.
   */
  static void printUsage() {
    System.out.println("Usage: SelfPlayMatch --engine-a <command> --engine-b <command> [options]");
    System.out.println();
    System.out.println("  --engine-a <command> the command line starting the first engine");
    System.out.println("  --engine-b <command> the command line starting the second engine");
    System.out.println("  --pairs <count>      openings to play, each of them played twice with " +
            "the colours reversed, " + DEFAULT_PAIRS + " by default");
    System.out.println("  --seed <number>      the seed the book shuffle uses, " + DEFAULT_SEED +
            " by default");
    System.out.println("  --concurrency <n>    pairs played at once, " + DEFAULT_CONCURRENCY +
            " by default");
    System.out.println("  --opening <index>    play only this book line, as one pair");
    System.out.println("  --nobook             play from the standard starting position");
    System.out.println("  --nodes <count>      nodes per move for both engines, " +
            DEFAULT_NODE_LIMIT + " by default");
    System.out.println("  --nodes-a <count>    nodes per move for the first engine, overriding " +
            "--nodes");
    System.out.println("  --nodes-b <count>    nodes per move for the second engine, overriding " +
            "--nodes");
    System.out.println("  --movetime <ms>      milliseconds per move for both engines, in place " +
            "of --nodes");
    System.out.println("  --movetime-a <ms>    milliseconds per move for the first engine, " +
            "overriding --movetime");
    System.out.println("  --movetime-b <ms>    milliseconds per move for the second engine, " +
            "overriding --movetime");
    System.out.println("  --tc <base>[+<inc>]  a game clock for both engines, the base and " +
            "increment in seconds, such as 10+0.1, in place of --nodes");
    System.out.println("  --hash <megabytes>   transposition table size, " + DEFAULT_TABLE_SIZE_MB +
            " by default");
    System.out.println("  --threads <count>    search threads for both engines, " +
            DEFAULT_THREADS + " by default");
    System.out.println("  --threads-a <count>  search threads for the first engine, overriding " +
            "--threads");
    System.out.println("  --threads-b <count>  search threads for the second engine, overriding " +
            "--threads");
    System.out.println("  --book <path>        the opening book, " + OpeningBook.DEFAULT_BOOK_PATH +
            " by default");
    System.out.println("  --plycap <count>     the longest game allowed, " + DEFAULT_PLY_CAP +
            " by default");
    System.out.println("  --no-adjudication    play every game out on the board");
    System.out.println("  --resign-score <cp>  the lead a ply counts as decisive at, " +
            DEFAULT_RESIGN_SCORE + " by default");
    System.out.println("  --resign-plies <n>   decisive plies that win a game, " +
            DEFAULT_RESIGN_PLIES + " by default");
    System.out.println("  --draw-score <cp>    the score a ply counts as level within, " +
            DEFAULT_DRAW_SCORE + " by default");
    System.out.println("  --draw-plies <n>     level plies that draw a game, " +
            DEFAULT_DRAW_PLIES + " by default");
    System.out.println("  --draw-after <ply>   the ply a draw may first be given at, " +
            DEFAULT_DRAW_AFTER + " by default");
    System.out.println("  --sprt               stop the match once the sequential test settles " +
            "it, off by default");
    System.out.println("  --elo0 <elo>         the Elo difference the null hypothesis holds, " +
            DEFAULT_NULL_ELO + " by default");
    System.out.println("  --elo1 <elo>         the Elo difference the alternative holds, " +
            DEFAULT_GAIN_ELO + " by default");
    System.out.println("  --alpha <rate>       the chance of accepting the alternative when the " +
            "null holds, " + DEFAULT_FALSE_POSITIVE_RATE + " by default");
    System.out.println("  --beta <rate>        the chance of accepting the null when the " +
            "alternative holds, " + DEFAULT_FALSE_NEGATIVE_RATE + " by default");
    System.out.println("  --timeout <seconds>  the longest wait for an answer, " +
            DEFAULT_TIMEOUT_SECONDS + " by default");
    System.out.println("  --logs <directory>   where the engine logs are written, " +
            DEFAULT_LOG_DIRECTORY + " by default");
    System.out.println("  --results <file>     where every finished pair is recorded, " +
            DEFAULT_RESULTS_FILE_NAME + " in the log directory by default");
    System.out.println("  --resume             continue the match the results file records");
    System.out.println("  --verbose            report every move and the moves of every game");
    System.out.println("  --help               print this message");
    System.out.println();
    System.out.println("The sequential test is weighed at the end of a pair, so a match it stops");
    System.out.println("holds fewer pairs than --pairs asked for. The value of --pairs is the");
    System.out.println("budget the test is given rather than the number of pairs it will use.");
    System.out.println();
    System.out.println("A match is played under node limits, move times or a time control, and");
    System.out.println("only one of them. A move time or a clock is what an engine spends rather");
    System.out.println("than what it searches, so a match under one is only as repeatable as the");
    System.out.println("load on the machine is, and playing more pairs at once than the machine");
    System.out.println("has cores leaves every engine searching less than its time suggests.");
    System.out.println("An engine given several threads needs that many cores while it searches,");
    System.out.println("so --concurrency multiplies them as well.");
    System.out.println();
    System.out.println("Under a time control the arbiter keeps the clocks, and a side whose " +
            "search");
    System.out.println("takes longer than its clock held loses on time. The value of --timeout");
    System.out.println("must be longer than the base time.");
    System.out.println();
    System.out.println("A pair already being played when the match stops is played to the end and");
    System.out.println("counted, so a match on several workers may hold more pairs than the same");
    System.out.println("match on one. Each worker holds two engine processes and each process");
    System.out.println("holds its own hash, so --concurrency multiplies the memory a match needs.");
    System.out.println();
    System.out.println("A fresh match renames an existing results file to <name>.previous.<ext>");
    System.out.println("before writing its own. A resumed match must be given the same settings,");
    System.out.println("apart from --concurrency, --timeout, --logs and --verbose, and the same");
    System.out.println("engines: a working tree jar keeps its path when the tree changes.");
    System.out.println();
    System.out.println("Engine A plays White in the first game of every pair. An engine command");
    System.out.println("line is one argument. Whitespace inside it separates its arguments except");
    System.out.println("inside double quotes, so a path holding a space can be written as");
    System.out.println("\"--engine-a\" \"java -jar \"\"C:\\My Builds\\engine.jar\"\"\".");
  }

  /**
   * The game clock both engines play on: a base time each side
   * starts with and an increment added to a side's clock after each of its moves.
   *
   * @param baseMillis The time each side starts the game with, in milliseconds.
   * @param incrementMillis The time added to a side's clock after each of its moves, in
   *                        milliseconds.
   */
  public record TimeControl(long baseMillis, long incrementMillis) {

    /**
     * Reads a time control written as a base time in seconds, optionally followed by a plus sign
     * and an increment in seconds, such as 10+0.1. Times are rounded to the millisecond.
     *
     * @param value The time control as written on the command line.
     * @param argument The argument the value follows, used in the fault message.
     * @return The time control the value states.
     * @throws IllegalArgumentException If the value is not written that way, the base time is not
     *                                  at least one millisecond, or the increment is negative.
     */
    private static TimeControl parse(final String value, final String argument) {
      final int plus = value.indexOf('+');
      final String base = plus < 0 ? value : value.substring(0, plus);
      final String increment = plus < 0 ? "0" : value.substring(plus + 1);
      final long baseMillis;
      final long incrementMillis;
      try {
        baseMillis = Math.round(Double.parseDouble(base) * 1000);
        incrementMillis = Math.round(Double.parseDouble(increment) * 1000);
      } catch (final NumberFormatException exception) {
        throw new IllegalArgumentException("The value of " + argument + " is not a time " +
                "control such as 10+0.1: " + value);
      }
      if (baseMillis < 1 || incrementMillis < 0) {
        throw new IllegalArgumentException("The value of " + argument + " must hold a base " +
                "time of at least one millisecond and an increment that is not negative: " +
                value);
      }
      return new TimeControl(baseMillis, incrementMillis);
    }

    /**
     * Describes this time control as it is reported to a reader, in seconds.
     *
     * @return The base time and the increment, joined by a plus sign and followed by s.
     */
    public String description() {
      return seconds(this.baseMillis) + "+" + seconds(this.incrementMillis) + " s";
    }

    /**
     * Writes a number of milliseconds as seconds with no trailing zeros.
     *
     * @param millis The time in milliseconds.
     * @return The time in seconds.
     */
    private static String seconds(final long millis) {
      return BigDecimal.valueOf(millis, 3).stripTrailingZeros().toPlainString();
    }
  }
}
