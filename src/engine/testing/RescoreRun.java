package engine.testing;

import engine.board.Board;
import engine.board.Move;
import engine.network.VectorModule;
import engine.search.AlphaBeta;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Searches the positions of converted Leela Chess Zero training files and writes them again with
 * this engine's score in place of Leela's.
 * <p>
 * The input directory is one written by {@code trainer/fetch_leela.py}: text files of lines
 * {@code <fen> | <score> | <result>}, and {@code ledger.tsv}, whose lines name the tar each text
 * file was converted from, in the order the tars were converted. The files taken are those of the
 * ledger lines from {@code --from}, counted from zero, up to {@code --count} of them. A file the
 * ledger names that does not exist is reported and skipped.
 * <p>
 * Consecutive lines belong to one game while each has a greater ply than the line before and the
 * same result. Each game is searched by a new engine of one search thread, which keeps its
 * transposition table across the game's positions, and each position is searched to the node
 * limit. A position is kept unless the side to move is in check, the move the search chooses is a
 * capture or a promotion, or the score is a mate score, the filter {@link TrainingDataRun}
 * applies. Each input file {@code <name>.txt} gives two files in the output directory:
 * {@code rescored/<name>.txt}, each kept line with the search score in whole centipawns from
 * White's point of view, and {@code leela/<name>.txt}, the same kept lines unchanged. Both hold
 * the same positions in the same order.
 * <p>
 * The lines of a game are written to both files once the game is searched, and then a line
 * {@code <input lines> <kept lines> <rescored bytes> <leela bytes>} is appended to
 * {@code <name>.progress} in the output directory. A later run cuts both output files back to the
 * sizes on the last progress line they are not shorter than and continues after the input lines
 * that line counts. Since every game starts a new engine, a stopped run resumed on any machine
 * with the same engine and network writes the same bytes as one that was not stopped. A finished
 * file ends its progress file with the line {@code done} and is skipped by later runs.
 * <p>
 * Files are rescored in parallel, one file per worker. The searches print their iteration reports
 * to standard output, so standard output is silenced while files are rescored. Progress is
 * reported to standard error.
 * <p>
 * Usage: {@code RescoreRun --in dir --out dir [--from n] [--count n] [--workers n] [--nodes n]
 * [--hash megabytes]}
 */
public final class RescoreRun {

  /** The depth limit each search is given, the same as the UCI engine's. */
  private static final int LIMIT_DEPTH = 64;

  /** The number of files rescored at once when no count is given: all but two hardware threads. */
  private static final int DEFAULT_WORKERS =
          Math.max(1, Runtime.getRuntime().availableProcessors() - 2);

  /** The node limit of each search when none is given, the same as {@link TrainingDataRun}'s. */
  private static final long DEFAULT_NODES = 5_000;

  /** The transposition table size of each engine in megabytes when none is given. */
  private static final int DEFAULT_TABLE_SIZE_MB = 16;

  /** The name of the ledger in the input directory. */
  private static final String LEDGER = "ledger.tsv";

  /** The output subdirectory of the lines with this engine's scores. */
  private static final String RESCORED_DIRECTORY = "rescored";

  /** The output subdirectory of the kept lines with Leela's scores. */
  private static final String LEELA_DIRECTORY = "leela";

  /** The last line of the progress file of a finished file. */
  private static final String DONE = "done";

  /** The separator between the fields of a line. */
  private static final String SEPARATOR = " | ";

  /** The number of positions searched between progress reports. */
  private static final long PROGRESS_INTERVAL = 1_000_000;

  /** Prevents instantiation of this entry point. */
  private RescoreRun() {
  }

  /**
   * One input line.
   *
   * @param line The line as read.
   * @param fen The position.
   * @param result The game result field.
   * @param ply The ply of the position, counted from zero at the starting position.
   */
  private record Entry(String line, String fen, String result, int ply) {
  }

  /**
   * The output lines of one game.
   *
   * @param rescored The kept lines with this engine's scores.
   * @param leela The kept lines unchanged.
   * @param kept The number of lines kept.
   */
  private record GameLines(byte[] rescored, byte[] leela, int kept) {
  }

  /**
   * The state a file's progress file records.
   *
   * @param inputLines The input lines rescored.
   * @param keptLines The lines written to each output file.
   * @param rescoredBytes The size of the file of lines with this engine's scores.
   * @param leelaBytes The size of the file of lines with Leela's scores.
   * @param progressBytes The size of the progress file up to and including this line.
   * @param done {@code true} if the file is finished.
   */
  private record Checkpoint(long inputLines, long keptLines, long rescoredBytes, long leelaBytes,
                            long progressBytes, boolean done) {
  }

  /**
   * The totals of one rescored file.
   *
   * @param inputLines The input lines rescored.
   * @param keptLines The lines kept.
   */
  private record FileTotals(long inputLines, long keptLines) {
  }

  /**
   * Rescores the files the arguments ask for.
   *
   * @param args The options listed in the class description.
   * @throws IOException If the ledger cannot be read or an output directory cannot be created.
   * @throws InterruptedException If the calling thread is interrupted while files are rescored.
   * @throws ExecutionException If rescoring a file fails.
   */
  public static void main(final String[] args)
          throws IOException, InterruptedException, ExecutionException {
    VectorModule.relaunchIfMissing(RescoreRun.class, args);
    Path in = null;
    Path out = null;
    int from = 0;
    int count = Integer.MAX_VALUE;
    int workers = DEFAULT_WORKERS;
    long nodes = DEFAULT_NODES;
    int tableSizeMB = DEFAULT_TABLE_SIZE_MB;
    for (int i = 0; i < args.length; i++) {
      if (i + 1 >= args.length) {
        usage("Option " + args[i] + " has no value");
      }
      final String value = args[++i];
      switch (args[i - 1]) {
        case "--in" -> in = Path.of(value);
        case "--out" -> out = Path.of(value);
        case "--from" -> from = Integer.parseInt(value);
        case "--count" -> count = Integer.parseInt(value);
        case "--workers" -> workers = Integer.parseInt(value);
        case "--nodes" -> nodes = Long.parseLong(value);
        case "--hash" -> tableSizeMB = Integer.parseInt(value);
        default -> usage("Unknown option " + args[i - 1]);
      }
    }
    if (in == null || out == null) {
      usage("Both --in and --out are required");
    }
    if (from < 0 || count < 1 || workers < 1 || nodes < 1 || tableSizeMB < 1) {
      usage("--from must be at least 0, and --count, --workers, --nodes and --hash at least 1");
    }

    final List<String> tars = readLedger(in.resolve(LEDGER));
    final List<Path> files = new ArrayList<>();
    final int end = (int) Math.min(tars.size(), (long) from + count);
    for (int i = from; i < end; i++) {
      final String tar = tars.get(i);
      final Path file = in.resolve(tar.substring(0, tar.length() - ".tar".length()) + ".txt");
      if (Files.exists(file)) {
        files.add(file);
      } else {
        System.err.println("No text file for " + tar + ", skipped");
      }
    }
    Files.createDirectories(out.resolve(RESCORED_DIRECTORY));
    Files.createDirectories(out.resolve(LEELA_DIRECTORY));

    System.err.printf("Rescoring %d files of ledger lines %d to %d of %d in %s, %d nodes per " +
                    "position, %d MB hash, %d files at once, writing to %s%n",
            files.size(), from, end - 1, tars.size(), in, nodes, tableSizeMB, workers, out);

    final PrintStream console = System.out;
    System.setOut(new PrintStream(OutputStream.nullOutputStream()));
    final AtomicLong searched = new AtomicLong();
    final AtomicInteger finished = new AtomicInteger();
    final long start = System.currentTimeMillis();
    final long nodeLimit = nodes;
    final int tableSize = tableSizeMB;
    final Path outDirectory = out;
    final int fileCount = files.size();
    long inputLines = 0;
    long keptLines = 0;
    final ExecutorService pool = Executors.newFixedThreadPool(workers);
    try {
      final List<Future<FileTotals>> results = new ArrayList<>();
      for (final Path file : files) {
        results.add(pool.submit(() -> {
          final FileTotals totals = rescoreFile(file, outDirectory, nodeLimit, tableSize,
                  searched, start);
          System.err.printf("%s: %d lines, %d kept, %d of %d files done%n",
                  file.getFileName(), totals.inputLines(), totals.keptLines(),
                  finished.incrementAndGet(), fileCount);
          return totals;
        }));
      }
      for (final Future<FileTotals> result : results) {
        final FileTotals totals = result.get();
        inputLines += totals.inputLines();
        keptLines += totals.keptLines();
      }
    } finally {
      pool.shutdownNow();
      System.setOut(console);
    }
    final double seconds = (System.currentTimeMillis() - start) / 1000.0;
    System.err.printf("Finished: %d files, %d lines, %d kept, %d searched in this run, %.0f s%n",
            fileCount, inputLines, keptLines, searched.get(), seconds);
  }

  /**
   * Returns the tar names of a ledger, in its order.
   *
   * @param ledger The ledger file.
   * @return The first field of each line that is not blank.
   * @throws IOException If the ledger cannot be read.
   */
  private static List<String> readLedger(final Path ledger) throws IOException {
    final List<String> tars = new ArrayList<>();
    for (final String line : Files.readAllLines(ledger, StandardCharsets.US_ASCII)) {
      final String trimmed = line.trim();
      if (!trimmed.isEmpty()) {
        tars.add(trimmed.split("\\s+")[0]);
      }
    }
    return tars;
  }

  /**
   * Rescores one input file, continuing from its progress file if it has one.
   *
   * @param input The input file.
   * @param outDirectory The output directory.
   * @param nodeLimit The node limit of each search.
   * @param tableSizeMB The transposition table size of each engine in megabytes.
   * @param searched The count of positions searched in this run, which this method adds to.
   * @param start The time the run started, in milliseconds since the epoch.
   * @return The file's totals, including lines rescored by earlier runs.
   * @throws IOException If a file cannot be read or written, the input is malformed, or the
   *     progress file does not match the files.
   */
  private static FileTotals rescoreFile(final Path input, final Path outDirectory,
                                        final long nodeLimit, final int tableSizeMB,
                                        final AtomicLong searched, final long start)
          throws IOException {
    final String name = input.getFileName().toString();
    final Path rescoredPath = outDirectory.resolve(RESCORED_DIRECTORY).resolve(name);
    final Path leelaPath = outDirectory.resolve(LEELA_DIRECTORY).resolve(name);
    final Path progressPath = outDirectory.resolve(
            name.substring(0, name.length() - ".txt".length()) + ".progress");
    final long rescoredSize = Files.exists(rescoredPath) ? Files.size(rescoredPath) : 0;
    final long leelaSize = Files.exists(leelaPath) ? Files.size(leelaPath) : 0;
    final Checkpoint checkpoint = readCheckpoint(progressPath, rescoredSize, leelaSize);
    if (checkpoint.done()) {
      return new FileTotals(checkpoint.inputLines(), checkpoint.keptLines());
    }

    try (FileChannel rescored = FileChannel.open(rescoredPath, StandardOpenOption.CREATE,
                 StandardOpenOption.WRITE);
         FileChannel leela = FileChannel.open(leelaPath, StandardOpenOption.CREATE,
                 StandardOpenOption.WRITE);
         FileChannel progress = FileChannel.open(progressPath, StandardOpenOption.CREATE,
                 StandardOpenOption.WRITE);
         BufferedReader reader = Files.newBufferedReader(input, StandardCharsets.US_ASCII)) {
      rescored.truncate(checkpoint.rescoredBytes()).position(checkpoint.rescoredBytes());
      leela.truncate(checkpoint.leelaBytes()).position(checkpoint.leelaBytes());
      progress.truncate(checkpoint.progressBytes()).position(checkpoint.progressBytes());
      long inputLines = 0;
      while (inputLines < checkpoint.inputLines()) {
        if (reader.readLine() == null) {
          throw new IOException(input + " has fewer lines than " + progressPath + " counts");
        }
        inputLines++;
      }
      long keptLines = checkpoint.keptLines();
      final List<Entry> game = new ArrayList<>();
      String line;
      while ((line = reader.readLine()) != null) {
        final Entry entry = parse(line, input, inputLines + game.size() + 1);
        if (!game.isEmpty()) {
          final Entry last = game.getLast();
          if (entry.ply() <= last.ply() || !entry.result().equals(last.result())) {
            keptLines += writeGame(game, nodeLimit, tableSizeMB, rescored, leela, progress,
                    inputLines + game.size(), keptLines);
            inputLines += game.size();
            report(searched, game.size(), start);
            game.clear();
          }
        }
        game.add(entry);
      }
      if (!game.isEmpty()) {
        keptLines += writeGame(game, nodeLimit, tableSizeMB, rescored, leela, progress,
                inputLines + game.size(), keptLines);
        inputLines += game.size();
        report(searched, game.size(), start);
      }
      write(progress, (DONE + "\n").getBytes(StandardCharsets.US_ASCII));
      return new FileTotals(inputLines, keptLines);
    }
  }

  /**
   * Returns the last state a progress file records that the output files are not shorter than.
   *
   * @param progressPath The progress file, which need not exist.
   * @param rescoredSize The size of the file of lines with this engine's scores.
   * @param leelaSize The size of the file of lines with Leela's scores.
   * @return The checkpoint, or one of nothing written if the file has no usable line.
   * @throws IOException If the progress file cannot be read or holds a malformed line.
   */
  private static Checkpoint readCheckpoint(final Path progressPath, final long rescoredSize,
                                           final long leelaSize) throws IOException {
    Checkpoint checkpoint = new Checkpoint(0, 0, 0, 0, 0, false);
    if (!Files.exists(progressPath)) {
      return checkpoint;
    }
    final String text = Files.readString(progressPath, StandardCharsets.US_ASCII);
    int lineStart = 0;
    int newline;
    while ((newline = text.indexOf('\n', lineStart)) >= 0) {
      final String line = text.substring(lineStart, newline);
      lineStart = newline + 1;
      if (line.equals(DONE)) {
        return new Checkpoint(checkpoint.inputLines(), checkpoint.keptLines(),
                checkpoint.rescoredBytes(), checkpoint.leelaBytes(), lineStart, true);
      }
      final String[] fields = line.split(" ");
      if (fields.length != 4) {
        throw new IOException("Malformed line in " + progressPath + ": " + line);
      }
      final long rescoredBytes = Long.parseLong(fields[2]);
      final long leelaBytes = Long.parseLong(fields[3]);
      if (rescoredBytes > rescoredSize || leelaBytes > leelaSize) {
        break;
      }
      checkpoint = new Checkpoint(Long.parseLong(fields[0]), Long.parseLong(fields[1]),
              rescoredBytes, leelaBytes, lineStart, false);
    }
    return checkpoint;
  }

  /**
   * Parses one input line.
   *
   * @param line The line.
   * @param input The file it was read from, for the error message.
   * @param lineNumber Its line number, counted from one, for the error message.
   * @return The line's fields.
   * @throws IOException If the line is not {@code <fen> | <score> | <result>} with a FEN of six
   *     fields.
   */
  private static Entry parse(final String line, final Path input, final long lineNumber)
          throws IOException {
    final String[] fields = line.split(" \\| ");
    final String[] fen = fields[0].split(" ");
    if (fields.length != 3 || fen.length != 6 || !fen[5].matches("[1-9][0-9]{0,5}")) {
      throw new IOException("Malformed line " + lineNumber + " in " + input + ": " + line);
    }
    final int ply = 2 * (Integer.parseInt(fen[5]) - 1) + ("b".equals(fen[1]) ? 1 : 0);
    return new Entry(line, fields[0], fields[2], ply);
  }

  /**
   * Searches one game's positions, writes the kept lines to both output files, then appends a
   * progress line.
   *
   * @param game The game's lines.
   * @param nodeLimit The node limit of each search.
   * @param tableSizeMB The transposition table size of the engine in megabytes.
   * @param rescored The file of lines with this engine's scores.
   * @param leela The file of lines with Leela's scores.
   * @param progress The progress file.
   * @param inputLines The input lines rescored once this game is written.
   * @param keptBefore The lines kept before this game.
   * @return The number of the game's lines kept.
   * @throws IOException If a file cannot be written.
   */
  private static int writeGame(final List<Entry> game, final long nodeLimit,
                               final int tableSizeMB, final FileChannel rescored,
                               final FileChannel leela, final FileChannel progress,
                               final long inputLines, final long keptBefore) throws IOException {
    final GameLines lines = searchGame(game, nodeLimit, tableSizeMB);
    write(rescored, lines.rescored());
    write(leela, lines.leela());
    write(progress, (inputLines + " " + (keptBefore + lines.kept()) + " " + rescored.position() +
            " " + leela.position() + "\n").getBytes(StandardCharsets.US_ASCII));
    return lines.kept();
  }

  /**
   * Searches one game's positions with a new engine.
   *
   * @param game The game's lines.
   * @param nodeLimit The node limit of each search.
   * @param tableSizeMB The transposition table size of the engine in megabytes.
   * @return The kept lines.
   */
  private static GameLines searchGame(final List<Entry> game, final long nodeLimit,
                                      final int tableSizeMB) {
    final StringBuilder rescored = new StringBuilder();
    final StringBuilder leela = new StringBuilder();
    int kept = 0;
    final AlphaBeta engine = new AlphaBeta(LIMIT_DEPTH, tableSizeMB, 1);
    try {
      for (final Entry entry : game) {
        final Board board = FenParser.parse(entry.fen());
        if (board.currentPlayer().isInCheck()) {
          continue;
        }
        final Move move = engine.execute(board, LIMIT_DEPTH, nodeLimit, AlphaBeta.UNLIMITED_TIME);
        final double score = engine.getLastScore();
        if (move.isAttack() || move.getPromotionPiece() != null
                || Math.abs(score) >= AlphaBeta.MATE_THRESHOLD) {
          continue;
        }
        rescored.append(entry.fen()).append(SEPARATOR).append(Math.round(score))
                .append(SEPARATOR).append(entry.result()).append('\n');
        leela.append(entry.line()).append('\n');
        kept++;
      }
    } finally {
      engine.shutdown();
    }
    return new GameLines(rescored.toString().getBytes(StandardCharsets.US_ASCII),
            leela.toString().getBytes(StandardCharsets.US_ASCII), kept);
  }

  /**
   * Writes all of the given bytes at a file's position.
   *
   * @param channel The file.
   * @param bytes The bytes.
   * @throws IOException If the file cannot be written.
   */
  private static void write(final FileChannel channel, final byte[] bytes) throws IOException {
    final ByteBuffer buffer = ByteBuffer.wrap(bytes);
    while (buffer.hasRemaining()) {
      channel.write(buffer);
    }
  }

  /**
   * Adds a game's positions to the run's count and reports progress each time the count passes a
   * multiple of {@link #PROGRESS_INTERVAL}.
   *
   * @param searched The count of positions searched in this run.
   * @param positions The game's positions.
   * @param start The time the run started, in milliseconds since the epoch.
   */
  private static void report(final AtomicLong searched, final int positions, final long start) {
    final long before = searched.getAndAdd(positions);
    final long after = before + positions;
    if (before / PROGRESS_INTERVAL != after / PROGRESS_INTERVAL) {
      final double seconds = (System.currentTimeMillis() - start) / 1000.0;
      System.err.printf("%d positions searched, %.0f s, %.0f positions per second%n",
              after, seconds, after / seconds);
    }
  }

  /**
   * Reports a problem with the arguments and the usage, then exits.
   *
   * @param problem What was wrong with the arguments.
   */
  private static void usage(final String problem) {
    System.err.println(problem);
    System.err.println("Usage: RescoreRun --in dir --out dir [--from n] [--count n] " +
            "[--workers n] [--nodes n] [--hash megabytes]");
    System.exit(1);
  }
}
