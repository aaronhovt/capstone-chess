package engine.search;

/**
 * Divides a game clock into the time limits of a search for one move: the time the search plans
 * to spend, which {@link AlphaBeta#execute(engine.board.Board, int, long, long, long)} takes as its
 * soft time limit, and the most it may spend, which it takes as its time limit.
 *
 * @author Aaron Ho
 */
public final class TimeAllocation {

  /** The moves a clock is divided over when the number of moves left to play is not known. */
  public static final double DEFAULT_MOVES_TO_GO =
          Tunable.doubleValue("DEFAULT_MOVES_TO_GO", 30);

  /** The part of the increment a search under a clock plans to spend on each move. */
  private static final double CLOCK_INCREMENT_SHARE =
          Tunable.doubleValue("CLOCK_INCREMENT_SHARE", 0.75);

  /** The multiple of a move's clock allocation a search under a clock may run for at most. */
  private static final double CLOCK_MAXIMUM_FACTOR =
          Tunable.doubleValue("CLOCK_MAXIMUM_FACTOR", 3);

  /** Prevents instantiation. */
  private TimeAllocation() {
  }

  /**
   * Returns the milliseconds a search under a game clock plans to spend on this move: an even share
   * of the remaining time over the moves left to play, plus {@link #CLOCK_INCREMENT_SHARE} of the
   * increment, each rounded toward zero. The result never exceeds the remaining time less the move
   * overhead, and is at least one millisecond even when the clock is empty or negative.
   *
   * @param remainingMillis The milliseconds left on the clock of the side to move.
   * @param incrementMillis The milliseconds added to that clock after each move.
   * @param movesToGo The moves left to play before the clock is next replenished, at least one.
   * @param overheadMillis The milliseconds of the remaining clock the search never plans to spend.
   * @return The time limit for this move in milliseconds.
   */
  public static long clockAllocation(final long remainingMillis, final long incrementMillis,
                                     final double movesToGo, final long overheadMillis) {
    final long share = (long) (remainingMillis / movesToGo)
            + (long) (incrementMillis * CLOCK_INCREMENT_SHARE);
    return Math.max(1, Math.min(share, remainingMillis - overheadMillis));
  }

  /**
   * Returns the most milliseconds a search under a game clock may spend on this move:
   * {@link #CLOCK_MAXIMUM_FACTOR} times its allocation, rounded toward zero. The result never
   * exceeds the remaining time less the move overhead, and is at least one millisecond.
   *
   * @param remainingMillis The milliseconds left on the clock of the side to move.
   * @param allocationMillis The milliseconds {@link #clockAllocation(long, long, double, long)}
   *                         gave the move.
   * @param overheadMillis The milliseconds of the remaining clock the search never plans to spend.
   * @return The time limit at which the search is stopped, in milliseconds.
   */
  public static long clockMaximum(final long remainingMillis, final long allocationMillis,
                                  final long overheadMillis) {
    return Math.max(1, Math.min((long) (allocationMillis * CLOCK_MAXIMUM_FACTOR),
            remainingMillis - overheadMillis));
  }
}
