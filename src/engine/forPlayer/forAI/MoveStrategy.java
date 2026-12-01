package engine.forPlayer.forAI;

import engine.forBoard.Board;
import engine.forBoard.Move;

/**
 * A way of choosing the move the side to move plays. {@link AlphaBeta} is the only
 * implementation.
 *
 * @author Aaron Ho
 */
public interface MoveStrategy {

  /**
   * Returns the move this strategy chooses for the side to move. The board is left in the
   * position it was given in.
   *
   * @param board The board.
   * @return The chosen move, a legal move of the side to move, or the null move if that side has
   *         no legal move.
   */
  Move execute(Board board);
}