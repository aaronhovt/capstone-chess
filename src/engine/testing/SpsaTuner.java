package engine.testing;

import engine.network.VectorModule;
import engine.search.Tunable;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tunes the constants that {@link Tunable} reads, by simultaneous perturbation stochastic
 * approximation over self-play games.
 * <p>
 * Each search is held to a node limit, or to a move time if one is given. If a time control is
 * given instead, every game is played on that clock.
 * <p>
 * Each iteration perturbs every parameter at once, up or down by its perturbation size, plays one
 * pair of games between an engine holding the values raised by the perturbation and an engine
 * holding the values lowered by it, and moves each parameter in the direction of the engine that
 * scored better. Both games of a pair start from the same opening, one with each engine as White.
 * The perturbation size of a parameter shrinks over the run from its starting size to the final
 * size the parameter file gives, and its step size shrinks in the same way, on the usual schedule
 * with exponents 0.101 and 0.602 and a stability constant of a tenth of the iterations.
 * <p>
 * Iterations are played on several workers at once. A worker reads the parameters when it starts
 * an iteration and applies its update as soon as the pair ends, so updates from iterations that
 * overlapped are applied in the order their pairs end.
 * <p>
 * The values reach the engines as system properties. Each engine is started anew for every pair,
 * with a {@code -Dtune.NAME=value} argument for each parameter placed after the first word of the
 * engine command, so the command must start with the Java launcher. An integer parameter is sent
 * rounded to the nearest integer.
 * <p>
 * The parameter file holds one parameter per line, as its name, the word int or double, its
 * starting value, its least and greatest values, its final perturbation size, and its final
 * learning rate. Blank lines and lines starting with # are skipped.
 * <p>
 * After every pair the parameters and the totals so far are written to the state file, and the
 * pair is appended to the history file next to it. The totals are the games each engine won, the
 * drawn games, and the games each engine lost on time. A run started with a state file that
 * already exists resumes from it, and must be given the same parameter file and number of
 * iterations. A state file with no count of games lost on time resumes with that count at zero.
 * Pairs being played when a run is stopped are not counted, and their iterations are played again
 * when it resumes.
 * <p>
 * Usage: {@code SpsaTuner --params path --iterations n [--engine command]
 * [--nodes n | --movetime ms | --tc base+inc] [--concurrency n] [--hash megabytes]
 * [--book path] [--seed n] [--state path] [--logs directory] [--timeout seconds]
 * [--report-interval n]}
 *
 * @author Aaron Ho
 */
public final class SpsaTuner {

  /** The engine command used when none is given. */
  private static final String DEFAULT_ENGINE =
          "java --add-modules jdk.incubator.vector -jar capstone-chess-uci.jar";

  /** The node limit of each search when none is given. */
  private static final long DEFAULT_NODES = 100_000;

  /** The number of iterations played at once when no number is given. */
  private static final int DEFAULT_CONCURRENCY = 1;

  /** The transposition table size of each engine in megabytes when none is given. */
  private static final int DEFAULT_TABLE_SIZE_MB = 64;

  /** The seed of the opening shuffle and the perturbations when none is given. */
  private static final long DEFAULT_SEED = 1;

  /** The state file used when none is given. */
  private static final String DEFAULT_STATE_PATH = "out/spsa/state.txt";

  /** The directory the engine logs are written to when none is given. */
  private static final String DEFAULT_LOG_DIRECTORY = "out/spsa-logs";

  /** The time an engine is allowed to take to answer, in seconds, when none is given. */
  private static final long DEFAULT_TIMEOUT_SECONDS = 60;

  /** The number of finished iterations between progress reports when none is given. */
  private static final int DEFAULT_REPORT_INTERVAL = 100;

  /** The exponent by which the perturbation size shrinks with the iteration number. */
  private static final double PERTURBATION_DECAY = 0.101;

  /** The exponent by which the step size shrinks with the iteration number. */
  private static final double STEP_DECAY = 0.602;

  /** The stability constant of the step size schedule, as a share of the iterations. */
  private static final double STABILITY_SHARE = 0.1;

  /** The name the engine holding the raised values is reported and logged under. */
  private static final String PLUS_NAME = "plus";

  /** The name the engine holding the lowered values is reported and logged under. */
  private static final String MINUS_NAME = "minus";

  /** The search thread count both engines are held to. */
  private static final int SEARCH_THREADS = 1;

  /** The exit status used when the run stopped in a failure. */
  private static final int FAILURE_STATUS = 1;

  /** The exit status used when the command line or an input file could not be read. */
  private static final int USAGE_STATUS = 2;

  /** Prevents instantiation of this entry point. */
  private SpsaTuner() {
  }

  /**
   * A constant being tuned, with the bounds it is held to and the schedule of its perturbation
   * and step sizes.
   *
   * @param name The name of the constant, as {@link Tunable} reads it.
   * @param integer Whether the constant is an integer, and is sent rounded.
   * @param start The value the run starts from.
   * @param min The least value the constant may take.
   * @param max The greatest value the constant may take.
   * @param finalPerturbation The perturbation size at the last iteration.
   * @param finalLearningRate The learning rate at the last iteration.
   */
  record Parameter(String name, boolean integer, double start, double min, double max,
                   double finalPerturbation, double finalLearningRate) {

    /**
     * Returns the perturbation size at an iteration.
     *
     * @param iteration The iteration, counting from zero.
     * @param iterations The number of iterations in the run.
     * @return The perturbation size.
     */
    double perturbation(final int iteration, final int iterations) {
      return finalPerturbation * Math.pow(iterations, PERTURBATION_DECAY) /
              Math.pow(iteration + 1, PERTURBATION_DECAY);
    }

    /**
     * Returns the step size at an iteration, which multiplies the score of a pair divided by the
     * perturbation size to give the change made to the parameter.
     *
     * @param iteration The iteration, counting from zero.
     * @param iterations The number of iterations in the run.
     * @return The step size.
     */
    double step(final int iteration, final int iterations) {
      final double stability = STABILITY_SHARE * iterations;
      return finalLearningRate * finalPerturbation * finalPerturbation *
              Math.pow(stability + iterations, STEP_DECAY) /
              Math.pow(stability + iteration + 1, STEP_DECAY);
    }

    /**
     * Returns a value held within this parameter's bounds.
     *
     * @param value The value.
     * @return The value, raised to the least value or lowered to the greatest if it lies outside.
     */
    double clamp(final double value) {
      return Math.max(min, Math.min(max, value));
    }

    /**
     * Returns the text of a value as it is sent to an engine.
     *
     * @param value The value.
     * @return The value rounded to an integer for an integer parameter, and in full otherwise.
     */
    String text(final double value) {
      return integer ? Long.toString(Math.round(value)) : Double.toString(value);
    }
  }

  /**
   * The settings a run is played under, other than those of the games themselves.
   *
   * @param parametersPath The parameter file.
   * @param iterations The number of iterations in the run.
   * @param engineCommand The command line starting an engine.
   * @param concurrency The number of iterations played at once.
   * @param seed The seed of the opening shuffle and the perturbations.
   * @param statePath The state file.
   * @param reportInterval The number of finished iterations between progress reports.
   * @param match The settings the games are played under.
   */
  private record Run(Path parametersPath, int iterations, String engineCommand, int concurrency,
                     long seed, Path statePath, int reportInterval, MatchSettings match) {
  }

  /**
   * The outcome of one pair of games.
   *
   * @param plusWins The games the engine holding the raised values won.
   * @param minusWins The games the engine holding the lowered values won.
   * @param plusTimeLosses The games the engine holding the raised values lost on time.
   * @param minusTimeLosses The games the engine holding the lowered values lost on time.
   */
  private record PairResult(int plusWins, int minusWins, int plusTimeLosses,
                            int minusTimeLosses) {
  }

  /**
   * Tunes the parameters the command line names and reports their final values.
   *
   * @param args The options listed in the class description.
   */
  public static void main(final String[] args) {
    VectorModule.relaunchIfMissing(SpsaTuner.class, args);
    final Run run;
    final List<Parameter> parameters;
    final List<OpeningBook.Opening> openings;
    final Tuning tuning;
    try {
      run = readRun(args);
      parameters = readParameters(run.parametersPath());
      openings = shuffledBook(run);
      tuning = Tuning.open(run, parameters);
      EngineProcess.tokenize(run.engineCommand());
    } catch (final IllegalArgumentException | IOException exception) {
      System.out.println(exception.getMessage());
      printUsage();
      System.exit(USAGE_STATUS);
      return;
    }

    final MatchSettings.TimeControl clock = run.match().timeControl();
    final String effort = clock == null ? run.match().limitA().description() + " per move" :
            "a clock of " + clock.description();
    System.out.printf("SPSA: %d parameters, %d iterations from %d, %s, %d at once%n",
            parameters.size(), run.iterations(), tuning.completed(), effort, run.concurrency());
    System.out.println("  " + tuning.valuesText());
    final List<String> command = EngineProcess.tokenize(run.engineCommand());
    final AtomicInteger next = new AtomicInteger(tuning.completed());
    final long start = System.nanoTime();
    try (ExecutorService pool = Executors.newFixedThreadPool(run.concurrency())) {
      for (int worker = 1; worker <= run.concurrency(); worker++) {
        final int number = worker;
        pool.execute(() -> runWorker(run, parameters, openings, command, number, next, tuning,
                start));
      }
    }

    System.out.println();
    System.out.println("Final values after " + tuning.completed() + " iterations:");
    for (int index = 0; index < parameters.size(); index++) {
      final Parameter parameter = parameters.get(index);
      System.out.printf("  %-28s %s%n", parameter.name(), parameter.text(tuning.value(index)));
    }
    if (tuning.failure() != null) {
      System.out.println();
      System.out.println("The run stopped: " + tuning.failure());
      System.exit(FAILURE_STATUS);
    }
  }

  /**
   * Plays iterations until the run has none left or has failed.
   *
   * @param run The settings of the run.
   * @param parameters The parameters being tuned.
   * @param openings The openings, in the order iterations take them.
   * @param command The command line starting an engine, already split.
   * @param worker The number of this worker, counting from one.
   * @param next The next iteration to hand out.
   * @param tuning The values and totals of the run.
   * @param start The time the run started, from {@link System#nanoTime()}.
   */
  private static void runWorker(final Run run, final List<Parameter> parameters,
                                final List<OpeningBook.Opening> openings,
                                final List<String> command, final int worker,
                                final AtomicInteger next, final Tuning tuning, final long start) {
    final Path logDirectory = Path.of(run.match().logDirectory());
    final long timeoutMillis = run.match().timeoutSeconds() * 1_000L;
    final EngineProcess.Limit limit = run.match().limitA();
    while (tuning.failure() == null) {
      final int iteration = next.getAndIncrement();
      if (iteration >= run.iterations()) {
        return;
      }
      final double[] values = tuning.values();
      final int[] signs = signs(run.seed(), iteration, parameters.size());
      final double[] plus = new double[values.length];
      final double[] minus = new double[values.length];
      for (int index = 0; index < values.length; index++) {
        final Parameter parameter = parameters.get(index);
        final double size = parameter.perturbation(iteration, run.iterations());
        plus[index] = parameter.clamp(values[index] + size * signs[index]);
        minus[index] = parameter.clamp(values[index] - size * signs[index]);
      }

      final OpeningBook.Opening opening = openings.get(iteration % openings.size());
      final PairResult pair;
      try (EngineProcess plusEngine = new EngineProcess(PLUS_NAME,
              withValues(command, parameters, plus),
              logDirectory.resolve("engine-plus-" + worker + ".log"), timeoutMillis);
           EngineProcess minusEngine = new EngineProcess(MINUS_NAME,
                   withValues(command, parameters, minus),
                   logDirectory.resolve("engine-minus-" + worker + ".log"), timeoutMillis)) {
        prepare(plusEngine, run);
        prepare(minusEngine, run);
        pair = playPair(run, opening, plusEngine, minusEngine, limit);
      } catch (final EngineProcess.Fault fault) {
        tuning.fail("iteration " + iteration + " on worker " + worker + ": " +
                fault.getMessage());
        return;
      }
      if (pair == null) {
        tuning.fail("a game of iteration " + iteration + " on worker " + worker + " failed");
        return;
      }

      final int score = pair.plusWins() - pair.minusWins();
      final double[] changes = new double[values.length];
      for (int index = 0; index < values.length; index++) {
        final Parameter parameter = parameters.get(index);
        changes[index] = parameter.step(iteration, run.iterations()) * score * signs[index] /
                parameter.perturbation(iteration, run.iterations());
      }
      final int finished = tuning.apply(iteration, pair, changes);
      if (finished % run.reportInterval() == 0) {
        final long seconds = (System.nanoTime() - start) / 1_000_000_000L;
        System.out.printf("%d of %d iterations, %d s: %s%n  %s%n", finished, run.iterations(),
                seconds, tuning.totalsText(), tuning.valuesText());
      }
    }
  }

  /**
   * Carries out the handshake with one engine and sets its options.
   *
   * @param engine The engine to prepare.
   * @param run The settings of the run.
   * @throws EngineProcess.Fault If the engine does not answer.
   */
  private static void prepare(final EngineProcess engine, final Run run) {
    engine.handshake();
    engine.setOption("Hash", run.match().tableSizeMB());
    engine.setOption("Threads", SEARCH_THREADS);
  }

  /**
   * Plays both games of one pair, the engine holding the raised values playing White first.
   *
   * @param run The settings of the run.
   * @param opening The opening both games start from.
   * @param plusEngine The engine holding the raised values.
   * @param minusEngine The engine holding the lowered values.
   * @param limit What stops each search, or {@code null} when the games are played on a clock.
   * @return The games each engine won and lost on time, or {@code null} if a game failed.
   */
  private static PairResult playPair(final Run run, final OpeningBook.Opening opening,
                                     final EngineProcess plusEngine,
                                     final EngineProcess minusEngine,
                                     final EngineProcess.Limit limit) {
    int plusWins = 0;
    int minusWins = 0;
    int plusTimeLosses = 0;
    int minusTimeLosses = 0;
    for (int game = 0; game < 2; game++) {
      final boolean plusIsWhite = game == 0;
      final MatchGame.Result result = MatchGame.play(run.match(), opening,
              plusIsWhite ? plusEngine : minusEngine, plusIsWhite ? minusEngine : plusEngine,
              limit, limit, new MatchGame.SearchTotals(), new MatchGame.SearchTotals(),
              new ArrayList<>());
      if (result.outcome() == MatchGame.Outcome.FAILURE) {
        return null;
      }
      if (result.outcome() == MatchGame.Outcome.DRAW) {
        continue;
      }
      final boolean plusWon = (result.outcome() == MatchGame.Outcome.WHITE_WINS) == plusIsWhite;
      if (plusWon) {
        plusWins++;
        minusTimeLosses += result.lostOnTime() ? 1 : 0;
      } else {
        minusWins++;
        plusTimeLosses += result.lostOnTime() ? 1 : 0;
      }
    }
    return new PairResult(plusWins, minusWins, plusTimeLosses, minusTimeLosses);
  }

  /**
   * Returns the direction each parameter is perturbed in at an iteration, the same for the same
   * seed and iteration.
   *
   * @param seed The seed of the run.
   * @param iteration The iteration, counting from zero.
   * @param count The number of parameters.
   * @return One or minus one for each parameter.
   */
  private static int[] signs(final long seed, final int iteration, final int count) {
    final Random random = new Random(seed * 0x9E3779B97F4A7C15L + iteration);
    final int[] signs = new int[count];
    for (int index = 0; index < count; index++) {
      signs[index] = random.nextBoolean() ? 1 : -1;
    }
    return signs;
  }

  /**
   * Returns the engine command with a system property for each parameter placed after its first
   * word.
   *
   * @param command The command line starting an engine, already split.
   * @param parameters The parameters being tuned.
   * @param values The value of each parameter.
   * @return The command line with the properties added.
   */
  private static List<String> withValues(final List<String> command,
                                         final List<Parameter> parameters,
                                         final double[] values) {
    final List<String> result = new ArrayList<>(command.size() + parameters.size());
    result.add(command.get(0));
    for (int index = 0; index < parameters.size(); index++) {
      final Parameter parameter = parameters.get(index);
      result.add("-D" + Tunable.PREFIX + parameter.name() + "=" + parameter.text(values[index]));
    }
    result.addAll(command.subList(1, command.size()));
    return result;
  }

  /**
   * Reads the settings of a run from the command line.
   *
   * @param args The command line arguments.
   * @return The settings.
   * @throws IllegalArgumentException If an argument is unrecognised or has no value, if a number
   *                                  or the time control cannot be read, if more than one of a
   *                                  node limit, a move time and a time control is given, or if
   *                                  the parameter file or the number of iterations is missing.
   */
  private static Run readRun(final String[] args) {
    Path parametersPath = null;
    int iterations = 0;
    String engineCommand = DEFAULT_ENGINE;
    long nodes = DEFAULT_NODES;
    boolean nodesGiven = false;
    String moveTime = null;
    String timeControl = null;
    int concurrency = DEFAULT_CONCURRENCY;
    int tableSizeMB = DEFAULT_TABLE_SIZE_MB;
    String bookPath = OpeningBook.DEFAULT_BOOK_PATH;
    long seed = DEFAULT_SEED;
    Path statePath = Path.of(DEFAULT_STATE_PATH);
    String logDirectory = DEFAULT_LOG_DIRECTORY;
    long timeoutSeconds = DEFAULT_TIMEOUT_SECONDS;
    int reportInterval = DEFAULT_REPORT_INTERVAL;
    try {
      for (int index = 0; index < args.length; index += 2) {
        if (index + 1 >= args.length) {
          throw new IllegalArgumentException("Option " + args[index] + " has no value");
        }
        final String value = args[index + 1];
        switch (args[index]) {
          case "--params" -> parametersPath = Path.of(value);
          case "--iterations" -> iterations = Integer.parseInt(value);
          case "--engine" -> engineCommand = value;
          case "--nodes" -> {
            nodes = Long.parseLong(value);
            nodesGiven = true;
          }
          case "--movetime" -> moveTime = value;
          case "--tc" -> timeControl = value;
          case "--concurrency" -> concurrency = Integer.parseInt(value);
          case "--hash" -> tableSizeMB = Integer.parseInt(value);
          case "--book" -> bookPath = value;
          case "--seed" -> seed = Long.parseLong(value);
          case "--state" -> statePath = Path.of(value);
          case "--logs" -> logDirectory = value;
          case "--timeout" -> timeoutSeconds = Long.parseLong(value);
          case "--report-interval" -> reportInterval = Integer.parseInt(value);
          default -> throw new IllegalArgumentException("Unknown option " + args[index]);
        }
      }
    } catch (final NumberFormatException exception) {
      throw new IllegalArgumentException("Not a number: " + exception.getMessage());
    }
    if (parametersPath == null) {
      throw new IllegalArgumentException("--params must name the parameter file");
    }
    if (iterations < 1) {
      throw new IllegalArgumentException("--iterations must be at least one");
    }
    if (concurrency < 1 || nodes < 1 || reportInterval < 1) {
      throw new IllegalArgumentException(
              "--concurrency, --nodes and --report-interval must be at least one");
    }
    final List<String> matchArguments = new ArrayList<>(List.of(
        "--engine-a", engineCommand, "--engine-b", engineCommand,
        "--hash", Integer.toString(tableSizeMB),
        "--book", bookPath, "--logs", logDirectory, "--timeout", Long.toString(timeoutSeconds)));
    if (nodesGiven || (moveTime == null && timeControl == null)) {
      matchArguments.addAll(List.of("--nodes", Long.toString(nodes)));
    }
    if (moveTime != null) {
      matchArguments.addAll(List.of("--movetime", moveTime));
    }
    if (timeControl != null) {
      matchArguments.addAll(List.of("--tc", timeControl));
    }
    final MatchSettings match = MatchSettings.read(matchArguments.toArray(new String[0]));
    return new Run(parametersPath, iterations, engineCommand, concurrency, seed, statePath,
            reportInterval, match);
  }

  /**
   * Reads the parameter file.
   *
   * @param path The parameter file.
   * @return The parameters, in the order the file lists them.
   * @throws IOException If the file cannot be read.
   * @throws IllegalArgumentException If a line does not describe a parameter, if a starting value
   *                                  lies outside its bounds, if a perturbation size or learning
   *                                  rate is not positive, if a name is repeated, or if the file
   *                                  names no parameter.
   */
  static List<Parameter> readParameters(final Path path) throws IOException {
    final List<Parameter> parameters = new ArrayList<>();
    final List<String> names = new ArrayList<>();
    for (final String raw : Files.readAllLines(path, StandardCharsets.UTF_8)) {
      final String line = raw.strip();
      if (line.isEmpty() || line.startsWith("#")) {
        continue;
      }
      final String[] fields = line.split("\\s+");
      if (fields.length != 7 || !(fields[1].equals("int") || fields[1].equals("double"))) {
        throw new IllegalArgumentException("Not a parameter line in " + path + ": " + line);
      }
      final Parameter parameter;
      try {
        parameter = new Parameter(fields[0], fields[1].equals("int"),
                Double.parseDouble(fields[2]), Double.parseDouble(fields[3]),
                Double.parseDouble(fields[4]), Double.parseDouble(fields[5]),
                Double.parseDouble(fields[6]));
      } catch (final NumberFormatException exception) {
        throw new IllegalArgumentException("Not a parameter line in " + path + ": " + line);
      }
      if (parameter.start() < parameter.min() || parameter.start() > parameter.max()) {
        throw new IllegalArgumentException("The start of " + parameter.name() +
                " lies outside its bounds");
      }
      if (parameter.finalPerturbation() <= 0 || parameter.finalLearningRate() <= 0) {
        throw new IllegalArgumentException("The perturbation size and learning rate of " +
                parameter.name() + " must be positive");
      }
      if (names.contains(parameter.name())) {
        throw new IllegalArgumentException(parameter.name() + " is listed twice in " + path);
      }
      names.add(parameter.name());
      parameters.add(parameter);
    }
    if (parameters.isEmpty()) {
      throw new IllegalArgumentException(path + " names no parameter");
    }
    return parameters;
  }

  /**
   * Reads the opening book and shuffles it with the seed of the run.
   *
   * @param run The settings of the run.
   * @return The openings, in the order iterations take them.
   * @throws IOException If the book cannot be read.
   * @throws IllegalArgumentException If the book holds no openings.
   */
  private static List<OpeningBook.Opening> shuffledBook(final Run run) throws IOException {
    final List<OpeningBook.Opening> openings =
            new ArrayList<>(OpeningBook.load(Path.of(run.match().bookPath())));
    if (openings.isEmpty()) {
      throw new IllegalArgumentException("The book at " + run.match().bookPath() +
              " holds no openings");
    }
    Collections.shuffle(openings, new Random(run.seed()));
    return openings;
  }

  /** Prints the usage text. */
  private static void printUsage() {
    System.out.println("Usage: SpsaTuner --params <path> --iterations <n> [options]");
    System.out.println("  --engine <command>    the engine command, which starts with java");
    System.out.println("                        (default: " + DEFAULT_ENGINE + ")");
    System.out.println("  --nodes <n>           the node limit of each search (default " +
            DEFAULT_NODES + ")");
    System.out.println("  --movetime <ms>       the time each search takes, in place of --nodes");
    System.out.println("  --tc <base+inc>       a game clock in seconds, such as 10+0.1, in place");
    System.out.println("                        of --nodes or --movetime");
    System.out.println("  --concurrency <n>     the iterations played at once (default " +
            DEFAULT_CONCURRENCY + ")");
    System.out.println("  --hash <megabytes>    each engine's table size (default " +
            DEFAULT_TABLE_SIZE_MB + ")");
    System.out.println("  --book <path>         the opening book (default " +
            OpeningBook.DEFAULT_BOOK_PATH + ")");
    System.out.println("  --seed <n>            the seed of openings and perturbations (default " +
            DEFAULT_SEED + ")");
    System.out.println("  --state <path>        the state file, resumed if it exists (default " +
            DEFAULT_STATE_PATH + ")");
    System.out.println("  --logs <directory>    the engine log directory (default " +
            DEFAULT_LOG_DIRECTORY + ")");
    System.out.println("  --timeout <seconds>   the time an engine may take to answer (default " +
            DEFAULT_TIMEOUT_SECONDS + ")");
    System.out.println("  --report-interval <n> the iterations between progress lines (default " +
            DEFAULT_REPORT_INTERVAL + ")");
  }

  /**
   * The values and totals of a run, shared by its workers, together with the state file and
   * history file they are written to.
   */
  private static final class Tuning {

    /** The first line of a state file. */
    private static final String STATE_TITLE = "# SpsaTuner state";

    /** The parameters being tuned. */
    private final List<Parameter> parameters;

    /** The current value of each parameter. */
    private final double[] values;

    /** The number of iterations in the run. */
    private final int iterations;

    /** The state file. */
    private final Path statePath;

    /** The history file. */
    private final Path historyPath;

    /** The number of iterations whose updates have been applied. */
    private int completed;

    /** The games the engine holding the raised values won. */
    private long plusWins;

    /** The games the engine holding the lowered values won. */
    private long minusWins;

    /** The drawn games. */
    private long draws;

    /** The games the engine holding the raised values lost on time. */
    private long plusTimeLosses;

    /** The games the engine holding the lowered values lost on time. */
    private long minusTimeLosses;

    /** What stopped the run, or {@code null} if nothing has. */
    private volatile String failure;

    /**
     * Creates the values and totals of a run.
     *
     * @param parameters The parameters being tuned.
     * @param iterations The number of iterations in the run.
     * @param statePath The state file.
     */
    private Tuning(final List<Parameter> parameters, final int iterations, final Path statePath) {
      this.parameters = parameters;
      this.iterations = iterations;
      this.statePath = statePath;
      this.historyPath = statePath.resolveSibling(historyName(statePath));
      this.values = new double[parameters.size()];
      for (int index = 0; index < values.length; index++) {
        this.values[index] = parameters.get(index).start();
      }
    }

    /**
     * Starts the values and totals of a run from the parameters' starting values, or from the
     * state file if it exists.
     *
     * @param run The settings of the run.
     * @param parameters The parameters being tuned.
     * @return The values and totals.
     * @throws IOException If the state file exists and cannot be read, or its directory cannot be
     *                     created.
     * @throws IllegalArgumentException If the state file was written for other parameters or
     *                                  another number of iterations, or cannot be read as one.
     */
    static Tuning open(final Run run, final List<Parameter> parameters) throws IOException {
      final Tuning tuning = new Tuning(parameters, run.iterations(), run.statePath());
      if (run.statePath().getParent() != null) {
        Files.createDirectories(run.statePath().getParent());
      }
      if (Files.exists(run.statePath())) {
        tuning.resume(Files.readAllLines(run.statePath(), StandardCharsets.UTF_8));
      }
      return tuning;
    }

    /**
     * Reads the values and totals from the lines of a state file.
     *
     * @param lines The lines of the state file.
     * @throws IllegalArgumentException If the file was written for other parameters or another
     *                                  number of iterations, or cannot be read as a state file.
     */
    private void resume(final List<String> lines) {
      final List<String> names = new ArrayList<>();
      try {
        for (final String line : lines) {
          if (line.isBlank() || line.startsWith("#")) {
            continue;
          }
          final String[] fields = line.strip().split("\\s+");
          switch (fields[0]) {
            case "iterations" -> {
              if (Integer.parseInt(fields[1]) != iterations) {
                throw new IllegalArgumentException("The state file " + statePath +
                        " was written for " + fields[1] + " iterations, not " + iterations);
              }
            }
            case "completed" -> completed = Integer.parseInt(fields[1]);
            case "games" -> {
              plusWins = Long.parseLong(fields[2]);
              minusWins = Long.parseLong(fields[4]);
              draws = Long.parseLong(fields[6]);
            }
            case "time-losses" -> {
              plusTimeLosses = Long.parseLong(fields[2]);
              minusTimeLosses = Long.parseLong(fields[4]);
            }
            case "value" -> {
              final int index = names.size();
              if (index >= parameters.size() || !parameters.get(index).name().equals(fields[1])) {
                throw new IllegalArgumentException("The state file " + statePath +
                        " was written for other parameters");
              }
              names.add(fields[1]);
              values[index] = Double.parseDouble(fields[2]);
            }
            default -> throw new IllegalArgumentException("The state file " + statePath +
                    " holds an unknown line: " + line);
          }
        }
      } catch (final NumberFormatException | ArrayIndexOutOfBoundsException exception) {
        throw new IllegalArgumentException("The state file " + statePath + " cannot be read");
      }
      if (names.size() != parameters.size()) {
        throw new IllegalArgumentException("The state file " + statePath +
                " was written for other parameters");
      }
    }

    /**
     * Returns the number of iterations whose updates have been applied.
     *
     * @return The number of iterations.
     */
    synchronized int completed() {
      return completed;
    }

    /**
     * Returns a copy of the current values.
     *
     * @return The value of each parameter.
     */
    synchronized double[] values() {
      return values.clone();
    }

    /**
     * Returns the current value of one parameter.
     *
     * @param index The position of the parameter in the parameter file.
     * @return The value.
     */
    synchronized double value(final int index) {
      return values[index];
    }

    /**
     * Applies the update of one finished iteration, holding each value within its bounds, and
     * writes the state file and the history file.
     *
     * @param iteration The iteration, counting from zero.
     * @param pair The outcome of the iteration's pair of games.
     * @param changes The change to make to each parameter.
     * @return The number of iterations whose updates have been applied, this one included.
     */
    synchronized int apply(final int iteration, final PairResult pair, final double[] changes) {
      for (int index = 0; index < values.length; index++) {
        values[index] = parameters.get(index).clamp(values[index] + changes[index]);
      }
      completed++;
      plusWins += pair.plusWins();
      minusWins += pair.minusWins();
      draws += 2 - pair.plusWins() - pair.minusWins();
      plusTimeLosses += pair.plusTimeLosses();
      minusTimeLosses += pair.minusTimeLosses();
      try {
        writeState();
        appendHistory(iteration, pair.plusWins() - pair.minusWins());
      } catch (final IOException exception) {
        fail("the state could not be written: " + exception.getMessage());
      }
      return completed;
    }

    /**
     * Records what stopped the run, keeping the first reason given.
     *
     * @param reason What stopped the run.
     */
    synchronized void fail(final String reason) {
      if (failure == null) {
        failure = reason;
      }
    }

    /**
     * Returns what stopped the run.
     *
     * @return The reason, or {@code null} if nothing has stopped it.
     */
    String failure() {
      return failure;
    }

    /**
     * Returns the totals as text.
     *
     * @return The games each engine won, the drawn games, and the games each engine lost on time.
     */
    synchronized String totalsText() {
      return String.format(Locale.ROOT,
              "plus won %d, minus won %d, drawn %d; lost on time: plus %d, minus %d", plusWins,
              minusWins, draws, plusTimeLosses, minusTimeLosses);
    }

    /**
     * Returns the current values as text.
     *
     * @return Each parameter's name and value.
     */
    synchronized String valuesText() {
      final StringBuilder text = new StringBuilder();
      for (int index = 0; index < values.length; index++) {
        if (index > 0) {
          text.append(' ');
        }
        text.append(parameters.get(index).name()).append('=')
                .append(String.format(Locale.ROOT, "%.3f", values[index]));
      }
      return text.toString();
    }

    /**
     * Writes the state file, replacing the one there.
     *
     * @throws IOException If the file cannot be written.
     */
    private void writeState() throws IOException {
      final List<String> lines = new ArrayList<>();
      lines.add(STATE_TITLE);
      lines.add("iterations " + iterations);
      lines.add("completed " + completed);
      lines.add("games plus " + plusWins + " minus " + minusWins + " drawn " + draws);
      lines.add("time-losses plus " + plusTimeLosses + " minus " + minusTimeLosses);
      for (int index = 0; index < values.length; index++) {
        lines.add("value " + parameters.get(index).name() + " " + values[index]);
      }
      final Path temporary = statePath.resolveSibling(statePath.getFileName() + ".tmp");
      Files.write(temporary, lines, StandardCharsets.UTF_8);
      Files.move(temporary, statePath, StandardCopyOption.REPLACE_EXISTING,
              StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Appends one finished iteration to the history file: its number, its score, and the values
     * after its update.
     *
     * @param iteration The iteration, counting from zero.
     * @param score The wins less the losses of the engine holding the raised values.
     * @throws IOException If the file cannot be written.
     */
    private void appendHistory(final int iteration, final int score) throws IOException {
      final StringBuilder line = new StringBuilder();
      line.append(iteration).append(' ').append(score);
      for (final double value : values) {
        line.append(' ').append(value);
      }
      try (BufferedWriter writer = Files.newBufferedWriter(historyPath, StandardCharsets.UTF_8,
              StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
        writer.write(line.toString());
        writer.newLine();
      }
    }

    /**
     * Returns the name of the history file kept next to a state file.
     *
     * @param statePath The state file.
     * @return The state file's name with history in place of its extension.
     */
    private static String historyName(final Path statePath) {
      final String name = statePath.getFileName().toString();
      final int dot = name.lastIndexOf('.');
      return (dot > 0 ? name.substring(0, dot) : name) + "-history.txt";
    }
  }
}
