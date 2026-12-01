package engine.forPlayer;

import engine.Alliance;
import engine.forBoard.Board;

/**
 * The player of White, as {@link Player} describes it.
 *
 * @author Aaron
 * @author dareTo81
 */
public final class WhitePlayer extends Player {

  /**
   * Creates the player of White on the given board. Only {@link Board} creates players.
   *
   * @param board The board.
   * @throws RuntimeException If the board has no white king.
   */
  public WhitePlayer(final Board board) {
    super(board);
  }

  /**
   * Returns the board's current player of Black.
   *
   * @return The player of Black.
   */
  @Override
  public BlackPlayer getOpponent() {
    return this.board.blackPlayer();
  }

  /**
   * Returns {@link Alliance#WHITE}.
   *
   * @return {@link Alliance#WHITE}.
   */
  @Override
  public Alliance getAlliance() {
    return Alliance.WHITE;
  }

  /**
   * Returns the name of the side.
   *
   * @return "White".
   */
  @Override
  public String toString() {
    return Alliance.WHITE.toString();
  }
}