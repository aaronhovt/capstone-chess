package engine.board;

import engine.piece.Piece;

/**
 * Packs a move into an int and reads it back. Bits 0 to 2 hold the promotion piece type's ordinal
 * plus one, or zero for no promotion; bits 3 to 8 the destination square; bits 9 to 14 the origin
 * square; bit 15 the flag {@link #CASTLE}; and bits 16, 17 and 19 the flags {@link #CAPTURE},
 * {@link #EN_PASSANT} and {@link #PAWN_JUMP}. The low sixteen bits are the move's transposition
 * table code, so two moves of a position have the same low sixteen bits exactly when they are
 * equal as {@link Move}s, even where a Chess960 castling move and a plain king move join the same
 * two squares. A castling move's code is negative as a {@code short}.
 *
 * @author Aaron Ho
 */
public final class MoveCode {

  /** The flag of a move that captures, including an en passant capture. */
  public static final int CAPTURE = 1 << 16;

  /** The flag of an en passant capture. */
  public static final int EN_PASSANT = 1 << 17;

  /**
   * The flag of a castling move, whose origin and destination are the king's. The destination is
   * on the g-file for a king side castle and the c-file for a queen side castle, and may be the
   * origin itself in Chess960.
   */
  public static final int CASTLE = 1 << 15;

  /** The flag of a pawn's two-square advance. */
  public static final int PAWN_JUMP = 1 << 19;

  /** The value standing for no move, or for the null move, which no packed move equals. */
  public static final int NONE = -1;

  /** The bit position of the origin square. */
  private static final int ORIGIN_SHIFT = 9;

  /** The bit position of the destination square. */
  private static final int DESTINATION_SHIFT = 3;

  /** The mask of a square once shifted down. */
  private static final int SQUARE_MASK = 63;

  /** The mask of the promotion field. */
  private static final int PROMOTION_MASK = 7;

  /** The mask of the transposition table code. */
  private static final int TABLE_CODE_MASK = 0xFFFF;

  /** The piece types, indexed by ordinal. */
  private static final Piece.PieceType[] PIECE_TYPES = Piece.PieceType.values();

  /** Prevents instantiation, since this class holds only static helpers. */
  private MoveCode() {
  }

  /**
   * Packs a move.
   *
   * @param origin The square the move leaves.
   * @param destination The square the move arrives on.
   * @param promotionType The type a pawn promotes to, or {@code null} if the move is not a
   *     promotion.
   * @param flags Any of {@link #CAPTURE}, {@link #EN_PASSANT}, {@link #CASTLE} and
   *              {@link #PAWN_JUMP}, combined.
   * @return The packed move.
   */
  public static int of(final int origin, final int destination,
                       final Piece.PieceType promotionType, final int flags) {
    return origin << ORIGIN_SHIFT | destination << DESTINATION_SHIFT |
            (promotionType == null ? 0 : promotionType.ordinal() + 1) | flags;
  }

  /**
   * Returns the packed form of the given move, with the flags its kind carries.
   *
   * @param move The move, or the null move.
   * @return The packed move, or {@link #NONE} for the null move.
   */
  public static int of(final Move move) {
    return move.code();
  }

  /**
   * Returns the square the move leaves.
   *
   * @param move A packed move.
   * @return The origin square.
   */
  public static int origin(final int move) {
    return (move >>> ORIGIN_SHIFT) & SQUARE_MASK;
  }

  /**
   * Returns the square the move arrives on.
   *
   * @param move A packed move.
   * @return The destination square.
   */
  public static int destination(final int move) {
    return (move >>> DESTINATION_SHIFT) & SQUARE_MASK;
  }

  /**
   * Returns the type a pawn promotes to.
   *
   * @param move A packed move.
   * @return The promotion piece type, or {@code null} if the move is not a promotion.
   */
  public static Piece.PieceType promotionType(final int move) {
    final int promotion = move & PROMOTION_MASK;
    return promotion == 0 ? null : PIECE_TYPES[promotion - 1];
  }

  /**
   * Returns the move's transposition table code.
   *
   * @param move A packed move.
   * @return The low sixteen bits of the move, which hold its squares and promotion type.
   */
  public static short tableCode(final int move) {
    return (short) (move & TABLE_CODE_MASK);
  }

  /**
   * Returns whether the move captures, en passant included.
   *
   * @param move A packed move.
   * @return {@code true} if the move captures.
   */
  public static boolean isCapture(final int move) {
    return (move & CAPTURE) != 0;
  }

  /**
   * Returns whether the move is an en passant capture.
   *
   * @param move A packed move.
   * @return {@code true} if the move captures en passant.
   */
  public static boolean isEnPassant(final int move) {
    return (move & EN_PASSANT) != 0;
  }

  /**
   * Returns whether the move castles.
   *
   * @param move A packed move.
   * @return {@code true} if the move castles.
   */
  public static boolean isCastle(final int move) {
    return (move & CASTLE) != 0;
  }

  /**
   * Returns whether the move is a pawn's two-square advance.
   *
   * @param move A packed move.
   * @return {@code true} if the move is a pawn's two-square advance.
   */
  public static boolean isPawnJump(final int move) {
    return (move & PAWN_JUMP) != 0;
  }
}
