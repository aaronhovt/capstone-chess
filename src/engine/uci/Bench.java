package engine.uci;

import engine.board.FenParser;
import engine.search.AlphaBeta;

import java.io.PrintStream;
import java.util.List;

/**
 * A fixed search workload that gives a node count identifying the engine's search and a measure of
 * its speed, run by {@link UciEngine#main} when its only argument is {@value #COMMAND}.
 * <p>
 * A run searches every position in {@link #POSITIONS}, in order, to depth {@value #DEPTH} on one
 * thread, on a new engine with a transposition table of {@value #TABLE_SIZE_MB} megabytes. The
 * positions are held in this class, so the bench reads no file but the evaluation network.
 *
 * @author Aaron Ho
 */
final class Bench {

  /** The command line argument that runs the bench. */
  static final String COMMAND = "bench";

  /** The depth of the last iteration of each search. */
  private static final int DEPTH = 9;

  /** The size in megabytes of the transposition table each run is given. */
  private static final int TABLE_SIZE_MB = 16;

  /** The runs made before the measured run, whose speed is not reported. */
  private static final int WARM_UP_RUNS = 1;

  /** The positions searched, in Forsyth-Edwards Notation, taken from the engine's own games. */
  private static final List<String> POSITIONS = List.of(
          "rnbq1r1b/p3ppkp/3p1np1/2PP4/2N5/4B1P1/P3PPBP/RN1QK2R b KQ - 0 11",
          "r4rk1/pb1qbp1p/1p3n2/2Pp2p1/8/2N3P1/PB1PPPBP/R2Q1RK1 b - - 0 13",
          "r2q1rk1/pp1bbppp/2n1p1n1/1BP5/Q3R3/2P2N2/PP3PPP/RNB4K b - - 0 13",
          "1n1k1b1r/r2bpp1p/pq1p4/1ppPn2N/4P1P1/N1P2P2/PP1B1Q1R/2KR1B2 b - - 9 21",
          "1rbq1r1k/p3npbp/2p3p1/8/4P1n1/1NNB4/PPP2BPP/R2QK2R w KQ - 1 16",
          "r2q1k1r/1b1nppbp/p2p2pn/8/1P1BPP2/5B1P/1PP2KP1/RN1Q2NR b - - 0 13",
          "r3rqk1/p4ppp/bppp1n2/4n3/2PB1N2/2PBR2P/P1Q2PP1/5RK1 w - - 2 18",
          "r1b2k1r/1pp1qpp1/2np4/7p/p1P1PP2/P1Q2NP1/1P4BP/2KRR3 b - - 1 19",
          "r3rbk1/5p1n/3q2p1/2pPpb1p/1p5P/2N1B3/1PPQBPP1/3R1K1R w - - 0 25",
          "r1bq1rk1/ppp1nppp/3bp3/8/2BPQ3/P1P3N1/1P3PPP/R1B2RK1 w - - 3 13",
          "2rq1rk1/4pp1p/p3n1p1/1p3n2/3P4/PN1Q1NP1/1P3P1P/R3K2R b - - 2 22",
          "4n1rk/3b1n1p/3p1p2/2pPp3/4P1P1/1P2N1RP/2BB2RK/r7 b - - 1 41",
          "r1q3k1/pR3p1p/1np1p1p1/2b5/4Q3/5NP1/P2PPP1P/4K2R w K - 0 18",
          "3br3/6k1/p2p1pp1/n1pPp2n/q1P1P2p/P2Q1R1P/3BN3/2R4K b - - 1 38",
          "r3q1k1/pp4b1/3p2rp/3P4/P7/2PQBp1P/3K1P2/R6R b - - 2 25",
          "r7/2kqb3/b1Np3p/R1pPp1p1/1p2P3/1Q1PBP2/1P4PP/6K1 b - - 7 32",
          "1n3rk1/R1n1ppb1/6p1/2q1p2p/1pP4P/4P1P1/QB3PB1/3R2K1 b - - 5 22",
          "3r2k1/5p2/bp3p1p/p1p1q3/8/1P2P1P1/PQB2PP1/4R1K1 w - - 0 29",
          "2kr2r1/2p2Q1p/p5n1/1p1p4/3P1Pbq/NB1KB3/PPP3PP/R4R2 b - - 0 17",
          "7r/r4p1p/pNbk4/P1p1pp2/2Pp3P/7R/1P3PP1/2KR1B2 w - - 0 22",
          "6N1/8/1Pk5/P6p/2p1b3/2P3pP/5rP1/R5K1 w - - 1 45",
          "6k1/5p2/4p1pp/3n4/1r6/3B1P2/4NP1P/5RK1 w - - 0 29",
          "6k1/p4p2/4p2p/1p6/2R2Q2/4PKP1/P4P2/1q6 b - - 0 37",
          "8/7p/2p2k2/5n2/2P4P/1P1n1N2/1r2NP2/5K1R w - - 1 39",
          "7r/2k2p1p/2p2Np1/1p3PP1/p3PK1R/1bP5/1P6/8 b - - 5 36",
          "r5k1/2r2ppp/2p1q3/1p2P3/p3RQ1P/6P1/2P2P2/4R1K1 b - - 0 29",
          "4r3/1p3pk1/7p/p3n1p1/8/P1R4P/1PPr2P1/4R1BK b - - 4 30",
          "8/R2bn1k1/5q2/1p1P3p/2p2p1P/5N2/5QP1/2r2N1K b - - 0 49",
          "8/p1k2p2/1p1p2p1/5r2/P1PR4/2P1KP1r/8/5R2 b - - 4 38",
          "1rb2rk1/5pp1/2P2n1p/2Rp4/7P/PR4P1/3N1PB1/6K1 b - - 0 26",
          "6k1/7p/6p1/R7/8/K4PP1/P6r/8 w - - 0 38",
          "8/4pp2/1p6/4P3/1pP1K1kp/1P6/7P/8 w - - 2 40",
          "8/4Np2/1pp1n3/k6P/P5p1/6K1/8/8 b - - 2 50",
          "3b4/7k/1pQ1Bqp1/p7/P1P5/7P/5PK1/8 b - - 13 48",
          "8/8/1p6/p7/P3Bp1p/1P3PbK/3k4/8 b - - 43 78",
          "2r2k2/6b1/4b3/8/4N3/3B1P2/Pp6/3R1K2 b - - 6 44",
          "7k/4Q1p1/8/8/5PPK/5q1P/8/8 w - - 3 67",
          "8/7k/4K1pn/7p/5P1P/6P1/8/4B3 w - - 19 100",
          "8/6p1/5p1k/7P/6P1/4P1K1/r2b1P2/3R4 w - - 17 54",
          "7k/4b2p/1p2q3/5R2/4B1N1/4N3/5P2/6K1 w - - 4 60",
          "2n5/8/P7/8/3K4/8/8/6k1 b - - 13 71",
          "8/8/R6P/4p3/8/pk4K1/8/7r w - - 3 84",
          "8/2r4k/8/6PK/4R3/8/8/8 w - - 42 82",
          "8/8/8/4bk2/6p1/8/6K1/2R5 w - - 50 122",
          "8/3Bk3/2K5/7r/2P5/8/8/8 w - - 6 56",
          "8/4b3/5k2/3K4/1P6/8/1r6/R7 w - - 2 62",
          "8/R7/4k3/5p1r/5K2/8/8/8 w - - 6 64",
          "8/8/8/2p5/7R/5r2/1K1k4/8 b - - 9 100",
          "5r2/8/8/8/2PkB3/3P4/2K5/8 w - - 55 96",
          "8/1n6/8/8/8/1pB5/k7/2K5 b - - 95 112");

  /** Prevents instantiation. */
  private Bench() {
  }

  /**
   * Makes {@value #WARM_UP_RUNS} unreported runs and then a measured run, and writes the measured
   * run's node count and its nodes per second to the given stream as one line,
   * {@code <nodes> nodes <nps> nps}. If any run enters a different number of nodes from the
   * measured run, nothing is written to the stream; both counts are written to
   * {@link System#err} instead.
   *
   * @param output The stream the result line is written to.
   * @return {@code true} if every run entered the same number of nodes.
   */
  static boolean run(final PrintStream output) {
    final long[] warmUpNodes = new long[WARM_UP_RUNS];
    for (int run = 0; run < WARM_UP_RUNS; run++) {
      warmUpNodes[run] = searchPositions();
    }
    final long start = System.nanoTime();
    final long nodes = searchPositions();
    final long nanos = Math.max(1, System.nanoTime() - start);
    for (final long count : warmUpNodes) {
      if (count != nodes) {
        System.err.println("Bench runs entered different node counts: " + count + " and " +
                nodes);
        return false;
      }
    }
    output.println(nodes + " nodes " + nodes * 1_000_000_000L / nanos + " nps");
    return true;
  }

  /**
   * Searches every position in {@link #POSITIONS}, in order, to depth {@value #DEPTH} on a new
   * single-threaded engine, and shuts the engine down.
   *
   * @return The nodes the searches entered, summed over the positions.
   */
  private static long searchPositions() {
    final AlphaBeta engine = new AlphaBeta(TABLE_SIZE_MB, 1);
    long nodes = 0;
    try {
      for (final String fen : POSITIONS) {
        engine.execute(FenParser.parse(fen), DEPTH);
        nodes += engine.getNodeCount();
      }
    } finally {
      engine.shutdown();
    }
    return nodes;
  }
}
