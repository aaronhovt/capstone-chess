package engine;

import engine.forBoard.BoardUtils;
import engine.forPlayer.BlackPlayer;
import engine.forPlayer.Player;
import engine.forPlayer.WhitePlayer;

/**
 * One of the two sides in a game of chess, with the rules that differ between them: the direction
 * its pawns advance, the row they promote on, and which of a board's two players plays it.
 * {@link #toString()} returns "White" or "Black".
 *
 * @author Aaron Ho
 */
public enum Alliance {

  /** The side that moves first, whose pawns advance toward row 0, the eighth rank. */
  WHITE {
    @Override
    public int getDirection() {
      return UP_DIRECTION;
    }

    @Override
    public int getOppositeDirection() {
      return DOWN_DIRECTION;
    }

    @Override
    public boolean isPawnPromotionSquare(final int position) {
      return BoardUtils.rowOf(position) == 0;
    }

    @Override
    public Player choosePlayerByAlliance(final WhitePlayer whitePlayer,
                                         final BlackPlayer blackPlayer) {
      return whitePlayer;
    }

    @Override
    public String toString() {
      return "White";
    }

    @Override
    public boolean isWhite() {
      return true;
    }

    @Override
    public boolean isBlack() {
      return false;
    }
  },

  /** The side that moves second, whose pawns advance toward row 7, the first rank. */
  BLACK {
    @Override
    public int getDirection() {
      return DOWN_DIRECTION;
    }

    @Override
    public int getOppositeDirection() {
      return UP_DIRECTION;
    }

    @Override
    public boolean isPawnPromotionSquare(final int position) {
      return BoardUtils.rowOf(position) == 7;
    }

    @Override
    public Player choosePlayerByAlliance(final WhitePlayer whitePlayer,
                                         final BlackPlayer blackPlayer) {
      return blackPlayer;
    }

    @Override
    public String toString() {
      return "Black";
    }

    @Override
    public boolean isWhite() {
      return false;
    }

    @Override
    public boolean isBlack() {
      return true;
    }
  };

  /** The change in row of a pawn that advances one square toward row 0, as White's pawns do. */
  private static final int UP_DIRECTION = -1;

  /** The change in row of a pawn that advances one square toward row 7, as Black's pawns do. */
  private static final int DOWN_DIRECTION = 1;

  /**
   * Returns the change in row of a pawn of this side that advances one square: -1 for White and 1
   * for Black. A square index changes by this times eight when the pawn advances.
   *
   * @return -1 for White, 1 for Black.
   */
  public abstract int getDirection();

  /**
   * Returns the negation of {@link #getDirection()}: 1 for White and -1 for Black.
   *
   * @return 1 for White, -1 for Black.
   */
  public abstract int getOppositeDirection();

  /**
   * Returns whether this side is White.
   *
   * @return {@code true} for {@link #WHITE}, {@code false} for {@link #BLACK}.
   */
  public abstract boolean isWhite();

  /**
   * Returns whether this side is Black.
   *
   * @return {@code true} for {@link #BLACK}, {@code false} for {@link #WHITE}.
   */
  public abstract boolean isBlack();

  /**
   * Returns whether a pawn of this side promotes on reaching the given square, which is any square
   * of row 0 for White and of row 7 for Black.
   *
   * @param position The square, 0 to 63.
   * @return {@code true} if the square is on this side's promotion row.
   */
  public abstract boolean isPawnPromotionSquare(final int position);

  /**
   * Returns whichever of the two given players plays this side.
   *
   * @param whitePlayer The player of White.
   * @param blackPlayer The player of Black.
   * @return {@code whitePlayer} for {@link #WHITE}, {@code blackPlayer} for {@link #BLACK}.
   */
  public abstract Player choosePlayerByAlliance(final WhitePlayer whitePlayer,
                                                final BlackPlayer blackPlayer);
}