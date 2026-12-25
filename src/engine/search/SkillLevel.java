package engine.search;

import engine.Alliance;
import engine.board.Board;
import engine.piece.Piece;

import java.util.List;
import java.util.random.RandomGenerator;

/**
 * How strongly the computer plays: ten levels, each stronger than the one before, and full
 * strength.
 * <p>
 * A limited level searches every legal move as a line of its own, to the depth {@link #getDepth}
 * gives at most, and plays the move of the line {@link #chooseLine} picks, a random one that is
 * more likely the better it scores. A lower level searches less deeply and picks worse moves more
 * often. Against a bare king a limited level searches to {@value #BARE_KING_DEPTH} plies or more
 * and plays the move the search returns, so that it can force mate. At {@link #FULL_STRENGTH} the
 * move the search returns is always played.
 * <p>
 * The ratings are estimates on the scale of Stockfish's UCI_Elo option, from games against
 * Stockfish 10 at its skill levels and between the levels.
 *
 * @author Aaron Ho
 */
public enum SkillLevel {

  /** The weakest level. */
  LEVEL_1("Level 1", 1, 1.6, 150),

  /** The second level. */
  LEVEL_2("Level 2", 1, 0.8, 450),

  /** The third level. */
  LEVEL_3("Level 3", 2, 0.6, 850),

  /** The fourth level. */
  LEVEL_4("Level 4", 2, 0.4, 1150),

  /** The fifth level. */
  LEVEL_5("Level 5", 3, 0.42, 1300),

  /** The sixth level. */
  LEVEL_6("Level 6", 3, 0.28, 1600),

  /** The seventh level. */
  LEVEL_7("Level 7", 4, 0.2, 1750),

  /** The eighth level. */
  LEVEL_8("Level 8", 5, 0.14, 2000),

  /** The ninth level. */
  LEVEL_9("Level 9", 6, 0.09, 2200),

  /** The strongest limited level. */
  LEVEL_10("Level 10", 8, 0.05, 2500),

  /** No limit on the depth, and the best move found is played. */
  FULL_STRENGTH("Full strength", Integer.MAX_VALUE, 0, 0);

  /** The rating of the weakest level. */
  public static final int MINIMUM_RATING = LEVEL_1.rating;

  /** The rating of the strongest limited level. */
  public static final int MAXIMUM_RATING = LEVEL_10.rating;

  /** The least depth a limited level searches to when the other side has only its king. */
  private static final int BARE_KING_DEPTH = 8;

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

  /** The depth the level searches to unless the other side has only its king. */
  private final int depth;

  /**
   * The loss, in pawns, that makes a move less likely to be chosen by a factor of e in an equal
   * position, or zero at full strength.
   */
  private final double tolerance;

  /** The level's estimated rating, or zero at full strength. */
  private final int rating;

  /**
   * Creates a level.
   *
   * @param label The name shown to the user.
   * @param depth The depth the level searches to unless the other side has only its king.
   * @param tolerance The loss, in pawns, that makes a move less likely to be chosen by a factor
   *                  of e in an equal position, or zero at full strength.
   * @param rating The level's estimated rating, or zero at full strength.
   */
  SkillLevel(final String label, final int depth, final double tolerance, final int rating) {
    this.label = label;
    this.depth = depth;
    this.tolerance = tolerance;
    this.rating = rating;
  }

  /**
   * Returns a level that plays a move at about the given rating. For a rating between those of two
   * levels it is one of the two at random, more likely the one with the nearer rating, so that
   * asking again for every move plays at a strength between theirs.
   *
   * @param rating The rating. One below {@link #MINIMUM_RATING} gives the weakest level, and one
   *               above {@link #MAXIMUM_RATING} the strongest limited level.
   * @param random The source of the random choice.
   * @return The level, never {@link #FULL_STRENGTH}.
   */
  public static SkillLevel forRating(final int rating, final RandomGenerator random) {
    final int wanted = Math.clamp(rating, MINIMUM_RATING, MAXIMUM_RATING);
    SkillLevel above = LEVEL_1;
    while (above.rating < wanted) {
      above = values()[above.ordinal() + 1];
    }
    if (above.rating == wanted) {
      return above;
    }
    final SkillLevel below = values()[above.ordinal() - 1];
    final double share = (double) (wanted - below.rating) / (above.rating - below.rating);
    return random.nextDouble() < share ? above : below;
  }

  /**
   * Returns whether the level plays below full strength.
   *
   * @return {@code true} at every level but {@link #FULL_STRENGTH}.
   */
  public boolean isLimited() {
    return this != FULL_STRENGTH;
  }

  /**
   * Returns whether {@link #chooseLine} picks the level's move in the given position, from a line
   * for every legal move. Otherwise the level plays the move the search returns.
   *
   * @param position The position, with the side the level plays to move.
   * @return {@code true} at every level but {@link #FULL_STRENGTH}, unless the other side has only
   *         its king.
   */
  public boolean choosesLine(final Board position) {
    return isLimited() && !isAgainstBareKing(position);
  }

  /**
   * Returns the greatest depth the level searches the given position to.
   *
   * @param position The position, with the side the level plays to move.
   * @return The depth, {@link Integer#MAX_VALUE} at full strength.
   */
  public int getDepth(final Board position) {
    return isAgainstBareKing(position) ? Math.max(this.depth, BARE_KING_DEPTH) : this.depth;
  }

  /**
   * Returns whether the side not to move has only its king.
   *
   * @param position The position.
   * @return {@code true} if that side has no other piece.
   */
  private static boolean isAgainstBareKing(final Board position) {
    final Alliance opponent = position.currentPlayer().getAlliance().isWhite() ?
            Alliance.BLACK : Alliance.WHITE;
    return position.getOccupancy(opponent) ==
            position.getPieces(opponent, Piece.PieceType.KING);
  }

  /**
   * Chooses the line whose first move a limited level plays. The best line is chosen if it mates.
   * Otherwise any line may be chosen, each less likely the more its score falls short of the best
   * one's, a shortfall counting for less the further the best score is from equality.
   *
   * @param lines The lines of one iteration of a search, best first, as
   *              {@link AlphaBeta#setIterationListener} receives them. There must be at least one.
   * @param random The source of the random choice.
   * @return The line chosen.
   * @throws IllegalStateException If the level is {@link #FULL_STRENGTH}.
   */
  public AlphaBeta.Iteration chooseLine(final List<AlphaBeta.Iteration> lines,
                                        final RandomGenerator random) {
    if (!isLimited()) {
      throw new IllegalStateException("Full strength plays the move the search returns");
    }
    final int bestScore = lines.getFirst().score();
    if (bestScore >= AlphaBeta.MATE_THRESHOLD) {
      return lines.getFirst();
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
        return lines.get(i);
      }
    }
    return lines.getFirst();
  }

  /**
   * Returns the name shown to the user, with the estimated rating of a limited level.
   *
   * @return The name, such as "Level 1 (about 150)" or "Full strength".
   */
  @Override
  public String toString() {
    return isLimited() ? this.label + " (about " + this.rating + ")" : this.label;
  }
}
