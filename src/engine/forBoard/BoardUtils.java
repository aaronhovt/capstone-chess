package engine.forBoard;

import java.util.Objects;

/**
 * Board geometry and game state helpers. Squares are numbered 0 to 63 from a8 to h1, a row at a
 * time, so row 0 is the eighth rank and row 7 the first.
 *
 * @author Aaron Ho
 */
public final class BoardUtils {

  /** The number of squares in a row of the board, which is also the number in a file. */
  public static final int NUM_TILES_PER_ROW = 8;

  /** The number of squares on the board. */
  public static final int NUM_TILES = 64;

  /** Prevents instantiation, since this class holds only constants and static helpers. */
  private BoardUtils() {
  }

  /**
   * Returns whether the game is drawn by threefold repetition, by the fifty-move rule, or by
   * insufficient material. Repetition and the fifty-move rule are treated as draws as soon as
   * they occur, although the rules of chess make them draws only when a player claims one.
   * <p>
   * This is for the game being played; the search does not use it. {@link #isEndOfGame(Board)}
   * does not include these draws.
   *
   * @param board The board of the game.
   * @return {@code true} if the game is drawn by repetition, the fifty-move rule, or insufficient
   *         material.
   */
  public static boolean isDrawnPosition(final Board board) {
    return board.isThreefoldRepetition() || board.isFiftyMoveRule() ||
            board.isInsufficientMaterial();
  }

  /**
   * Returns whether the given number is a square, 0 to 63.
   *
   * @param coordinate The number to test.
   * @return {@code true} if it is from 0 to 63.
   */
  public static boolean isValidTileCoordinate(final int coordinate) {
    return coordinate >= 0 && coordinate < NUM_TILES;
  }

  /**
   * Returns the row of the given square, 0 for the eighth rank through 7 for the first.
   *
   * @param square The square, 0 to 63.
   * @return The square's row.
   */
  public static int rowOf(final int square) {
    return square / NUM_TILES_PER_ROW;
  }

  /**
   * Returns the algebraic name of the given square, such as "a8" for 0 and "h1" for 63.
   *
   * @param square The square, 0 to 63.
   * @return The square's name.
   * @throws IndexOutOfBoundsException If the square is not on the board.
   */
  public static String squareName(final int square) {
    Objects.checkIndex(square, NUM_TILES);
    return String.valueOf((char) ('a' + square % NUM_TILES_PER_ROW)) +
            (char) ('8' - rowOf(square));
  }

  /**
   * Returns the square with the given algebraic name, which must be a lowercase file letter
   * followed by a rank digit.
   *
   * @param name The square's name, such as "e4".
   * @return The square, or -1 if the name is not a square's name.
   */
  public static int squareOf(final String name) {
    if (name.length() != 2) {
      return -1;
    }
    final int file = name.charAt(0) - 'a';
    final int rank = name.charAt(1) - '1';
    if (file < 0 || file >= NUM_TILES_PER_ROW || rank < 0 || rank >= NUM_TILES_PER_ROW) {
      return -1;
    }
    return (NUM_TILES_PER_ROW - 1 - rank) * NUM_TILES_PER_ROW + file;
  }

  /**
   * Returns whether the side to move is checkmated or stalemated. Draws by repetition, the
   * fifty-move rule and insufficient material are not included; {@link #isDrawnPosition(Board)}
   * reports those.
   *
   * @param board The board of the game.
   * @return {@code true} if the side to move is checkmated or stalemated.
   */
  public static boolean isEndOfGame(final Board board) {
    return board.currentPlayer().isInCheckMate() ||
            board.currentPlayer().isInStaleMate();
  }
}