package engine.forPlayer;

import engine.Alliance;
import engine.forBoard.Board;

/**
 * The player of Black, as {@link Player} describes it.
 *
 * @author Aaron Ho
 * @author dareTo81
 */
public final class BlackPlayer extends Player {

  /**
   * Creates the player of Black on the given board. Only {@link Board} creates players.
   *
   * @param board The board.
   * @throws RuntimeException If the board has no black king.
   */
  public BlackPlayer(final Board board) {
    super(board);
  }

  /**
   * Returns the board's current player of White.
   *
   * @return The player of White.
   */
  @Override
  public WhitePlayer getOpponent() {
    return this.board.whitePlayer();
  }

  /**
   * Returns {@link Alliance#BLACK}.
   *
   * @return {@link Alliance#BLACK}.
   */
  @Override
  public Alliance getAlliance() {
    return Alliance.BLACK;
  }

  /**
   * Returns the name of the side.
   *
   * @return "Black".
   */
  @Override
  public String toString() {
    return Alliance.BLACK.toString();
  }
}