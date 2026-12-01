package engine;

import engine.forBoard.BoardUtils;
import engine.forPlayer.BlackPlayer;
import engine.forPlayer.Player;
import engine.forPlayer.WhitePlayer;

/**
 * The Alliance enum represents the two player alliances in a game of chess: White and Black.
 * Each alliance has its own set of characteristics, such as movement direction and pawn promotion criteria.
 * This enum encapsulates the behavior and attributes associated with each alliance, providing a structured
 * way to handle alliance-specific logic within a chess engine.
 *
 * @author Aaron Ho
 */
public enum Alliance {

  /** An enumeration representing white in a game of chess. */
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
    public Player choosePlayerByAlliance(final WhitePlayer whitePlayer, final BlackPlayer blackPlayer) {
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

  /** An enumeration representing black in a game of chess. */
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
    public Player choosePlayerByAlliance(final WhitePlayer whitePlayer, final BlackPlayer blackPlayer) {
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

  /** A constant that represents the upward direction. */
  private static final int UP_DIRECTION = -1;

  /** A constant that represents the downward direction. */
  private static final int DOWN_DIRECTION = 1;

  /**
   * Gets the direction in which the pieces of this alliance move on the board.
   *
   * @return The direction.
   */
  public abstract int getDirection();

  /**
   * Gets the opposite direction to the one in which the pieces of this alliance move on the board.
   *
   * @return The opposite direction.
   */
  public abstract int getOppositeDirection();

  /**
   * Checks if the alliance is white.
   *
   * @return {@code true} if white, {@code false} otherwise.
   */
  public abstract boolean isWhite();

  /**
   * Checks if the alliance is black.
   *
   * @return {@code true} if black, {@code false} otherwise.
   */
  public abstract boolean isBlack();

  /**
   * Checks if a given position on the board is a square where a pawn of this alliance can be promoted.
   *
   * @param position The position to check.
   * @return {@code true} if it is a pawn promotion square, {@code false} otherwise.
   */
  public abstract boolean isPawnPromotionSquare(final int position);

  /**
   * Chooses the player object that represents this alliance.
   *
   * @param whitePlayer The WhitePlayer object.
   * @param blackPlayer The BlackPlayer object.
   * @return The chosen player object.
   */
  public abstract Player choosePlayerByAlliance(final WhitePlayer whitePlayer, final BlackPlayer blackPlayer);
}