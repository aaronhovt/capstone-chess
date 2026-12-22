package engine.search;

import engine.board.MoveCode;

import java.util.List;
import java.util.random.RandomGenerator;

/**
 * How strongly the computer plays: ten levels, each stronger than the one before, and full
 * strength.
 * <p>
 * A limited level searches every legal move as a line of its own, to the depth {@link #getDepth()}
 * gives at most, and plays the move {@link #chooseMove} picks from the lines, a random one that is
 * more likely the better it scores. A lower level searches less deeply and picks worse moves more
 * often. At {@link #FULL_STRENGTH} the move the search returns is played.
 *
 * @author Aaron Ho
 */
public enum SkillLevel {

  /** The weakest level. */
  LEVEL_1("Level 1", 1, 1.6),

  /** The second level. */
  LEVEL_2("Level 2", 1, 0.8),

  /** The third level. */
  LEVEL_3("Level 3", 2, 0.6),

  /** The fourth level. */
  LEVEL_4("Level 4", 2, 0.4),

  /** The fifth level. */
  LEVEL_5("Level 5", 3, 0.42),

  /** The sixth level. */
  LEVEL_6("Level 6", 3, 0.28),

  /** The seventh level. */
  LEVEL_7("Level 7", 4, 0.2),

  /** The eighth level. */
  LEVEL_8("Level 8", 5, 0.14),

  /** The ninth level. */
  LEVEL_9("Level 9", 6, 0.09),

  /** The strongest limited level. */
  LEVEL_10("Level 10", 8, 0.05),

  /** No limit on the depth, and the best move found is played. */
  FULL_STRENGTH("Full strength", Integer.MAX_VALUE, 0);

  /** The score {@link AlphaBeta} gives for one pawn. */
  private static final double PAWN_SCORE = 230.0;

  /** The most pawns a move is counted as losing. */
  private static final double MAXIMUM_LOSS = 40.0;

  /** The most pawns the best move's score is counted as being away from equality. */
  private static final double MAXIMUM_LEAD = 20.0;

  /** The pawns away from equality at which a loss counts half as much as in an equal position. */
  private static final double HALF_LOSS_LEAD = 4.0;

  /** The name shown to the user. */
  private final String label;

  /** The depth the level searches to. */
  private final int depth;

  /**
   * The loss, in pawns, that makes a move less likely to be chosen by a factor of e in an equal
   * position, or zero at full strength.
   */
  private final double tolerance;

  /**
   * Creates a level.
   *
   * @param label The name shown to the user.
   * @param depth The depth the level searches to.
   * @param tolerance The loss, in pawns, that makes a move less likely to be chosen by a factor
   *                  of e in an equal position, or zero at full strength.
   */
  SkillLevel(final String label, final int depth, final double tolerance) {
    this.label = label;
    this.depth = depth;
    this.tolerance = tolerance;
  }

  /**
   * Returns whether the level plays below full strength, so that {@link #chooseMove} picks its
   * moves.
   *
   * @return {@code true} at every level but {@link #FULL_STRENGTH}.
   */
  public boolean isLimited() {
    return this != FULL_STRENGTH;
  }

  /**
   * Returns the greatest depth the level searches to.
   *
   * @return The depth, {@link Integer#MAX_VALUE} at full strength.
   */
  public int getDepth() {
    return this.depth;
  }

  /**
   * Chooses the move a limited level plays. The best move is chosen if it mates. Otherwise every
   * line's move may be chosen, each less likely the more its score falls short of the best one's,
   * a shortfall counting for less the further the best score is from equality.
   *
   * @param lines The lines of one iteration of a search, best first, as
   *              {@link AlphaBeta#setIterationListener} receives them. There must be at least one.
   * @param random The source of the random choice.
   * @return The packed move chosen.
   * @throws IllegalStateException If the level is {@link #FULL_STRENGTH}.
   */
  public int chooseMove(final List<AlphaBeta.Iteration> lines, final RandomGenerator random) {
    if (!isLimited()) {
      throw new IllegalStateException("Full strength plays the move the search returns");
    }
    final int bestScore = lines.getFirst().score();
    if (bestScore >= AlphaBeta.MATE_THRESHOLD) {
      return firstMove(lines.getFirst());
    }
    final double lead = Math.min(MAXIMUM_LEAD, Math.abs(bestScore) / PAWN_SCORE);
    final double scale = this.tolerance * (1 + lead / HALF_LOSS_LEAD);
    final double[] weights = new double[lines.size()];
    double total = 0;
    for (int i = 0; i < weights.length; i++) {
      final double loss =
              Math.min(MAXIMUM_LOSS, (bestScore - lines.get(i).score()) / PAWN_SCORE);
      weights[i] = Math.exp(-loss / scale);
      total += weights[i];
    }
    double remaining = random.nextDouble() * total;
    for (int i = 0; i < weights.length; i++) {
      remaining -= weights[i];
      if (remaining < 0) {
        return firstMove(lines.get(i));
      }
    }
    return firstMove(lines.getFirst());
  }

  /**
   * Returns the move a line starts with.
   *
   * @param line The line.
   * @return The packed move, or {@link MoveCode#NONE} if the line is empty.
   */
  private static int firstMove(final AlphaBeta.Iteration line) {
    final int[] variation = line.principalVariation();
    return variation.length == 0 ? MoveCode.NONE : variation[0];
  }

  /**
   * Returns the name shown to the user.
   *
   * @return The name.
   */
  @Override
  public String toString() {
    return this.label;
  }
}
