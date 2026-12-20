package engine.gui;

import engine.Alliance;

import java.util.ArrayList;
import java.util.List;

/**
 * The two clocks of a game played on a clock. Each side starts with the same time and gains the
 * same increment after each of its moves, and at most one clock runs at a time. The clock keeps
 * the times both sides had at every position of the game since it was created, so that taking
 * moves back puts the times back too. It is used on the event dispatch thread only.
 *
 * @author Aaron Ho
 */
final class GameClock {

  /** The milliseconds on each clock when it was created. */
  private final long startMillis;

  /** The milliseconds added to a side's clock after each of its moves. */
  private final long incrementMillis;

  /**
   * White's and Black's milliseconds at each position since the clock was created, indexed by the
   * number of moves played in the game before that position.
   */
  private final List<long[]> history = new ArrayList<>();

  /** White's milliseconds, not counting the time since White's clock was last started. */
  private long whiteMillis;

  /** Black's milliseconds, not counting the time since Black's clock was last started. */
  private long blackMillis;

  /** The side whose clock is running, or {@code null} when neither is. */
  private Alliance running;

  /** The {@link System#nanoTime()} at which the running clock was started. */
  private long runningSinceNanos;

  /**
   * Creates the clocks, stopped, with the given time on each. The positions of the moves already
   * played are given the same times, so that taking moves back past the creation of the clock
   * leaves both sides with the starting time.
   *
   * @param startMillis The milliseconds on each clock.
   * @param incrementMillis The milliseconds added to a side's clock after each of its moves.
   * @param movesPlayed The number of moves already played in the game.
   */
  GameClock(final long startMillis, final long incrementMillis, final int movesPlayed) {
    this.startMillis = startMillis;
    this.incrementMillis = incrementMillis;
    this.whiteMillis = startMillis;
    this.blackMillis = startMillis;
    for (int moves = 0; moves <= movesPlayed; moves++) {
      this.history.add(new long[] { startMillis, startMillis });
    }
  }

  /**
   * Returns the milliseconds each clock started with.
   *
   * @return The starting time.
   */
  long getStartMillis() {
    return this.startMillis;
  }

  /**
   * Returns the milliseconds added to a side's clock after each of its moves.
   *
   * @return The increment.
   */
  long getIncrementMillis() {
    return this.incrementMillis;
  }

  /**
   * Returns the side whose clock is running.
   *
   * @return The side, or {@code null} when neither clock is running.
   */
  Alliance getRunning() {
    return this.running;
  }

  /**
   * Returns the milliseconds left on a side's clock now, counting the time its clock has run since
   * it was last started. The result is zero or less once that side has run out of time.
   *
   * @param side The side.
   * @return The milliseconds left.
   */
  long remainingMillis(final Alliance side) {
    final long stored = side.isWhite() ? this.whiteMillis : this.blackMillis;
    if (side != this.running) {
      return stored;
    }
    return stored - (System.nanoTime() - this.runningSinceNanos) / 1_000_000;
  }

  /**
   * Starts a side's clock, stopping the other side's. Does nothing if that side's clock is
   * running already.
   *
   * @param side The side.
   */
  void start(final Alliance side) {
    if (side == this.running) {
      return;
    }
    stop();
    this.running = side;
    this.runningSinceNanos = System.nanoTime();
  }

  /** Stops the running clock, if one is, charging its side the time it ran. */
  void stop() {
    if (this.running == null) {
      return;
    }
    setStored(this.running, remainingMillis(this.running));
    this.running = null;
  }

  /**
   * Records a move played by a side: stops the clocks and, if that side still had time left,
   * adds the increment to its clock and records both times as those of the position after the
   * move. A side whose time had run out gains nothing and nothing is recorded.
   *
   * @param mover The side that played the move.
   * @return {@code true} if the move was made in time, {@code false} if the side had run out.
   */
  boolean moveMade(final Alliance mover) {
    stop();
    final long left = remainingMillis(mover);
    if (left <= 0) {
      return false;
    }
    setStored(mover, left + this.incrementMillis);
    this.history.add(new long[] { this.whiteMillis, this.blackMillis });
    return true;
  }

  /**
   * Stops the clocks and sets both times to what they were at the position after the given number
   * of moves, forgetting the times of every later position. Positions past the last one the clock
   * holds times for, reached by moves the clock did not record, are given that last position's
   * times.
   *
   * @param movesPlayed The number of moves played before the position.
   */
  void restoreTimesAt(final int movesPlayed) {
    stop();
    while (this.history.size() > Math.max(1, movesPlayed + 1)) {
      this.history.removeLast();
    }
    while (this.history.size() < movesPlayed + 1) {
      this.history.add(this.history.getLast().clone());
    }
    final long[] times = this.history.getLast();
    this.whiteMillis = times[0];
    this.blackMillis = times[1];
  }

  /**
   * Sets the milliseconds stored for a side.
   *
   * @param side The side.
   * @param millis The milliseconds.
   */
  private void setStored(final Alliance side, final long millis) {
    if (side.isWhite()) {
      this.whiteMillis = millis;
    } else {
      this.blackMillis = millis;
    }
  }
}
