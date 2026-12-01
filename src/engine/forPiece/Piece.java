package engine.forPiece;

import engine.Alliance;

import java.util.Objects;


/**
 * A chess piece standing on a square: its type, its side, its square, whether it has moved, and
 * its move count. There is one subclass for each {@link PieceType}.
 * <p>
 * A piece is immutable. A move replaces the moving piece on the board with the piece
 * {@link #moved} returns, which stands on the destination square.
 *
 * @author Aaron Ho
 */
public abstract class Piece {

  /** The type of this piece. */
  final PieceType pieceType;

  /** The side this piece belongs to. */
  final Alliance pieceAlliance;

  /** The square this piece stands on, 0 to 63. */
  final int piecePosition;

  /** Whether this piece has not yet moved. */
  private final boolean isFirstMove;

  /** The number of moves this piece has made, as given when it was created. */
  private final int numMoves;

  /** The hash code, computed when this piece is created. */
  private final int cachedHashCode;

  /**
   * Creates a piece.
   *
   * @param type The type of the piece.
   * @param alliance The side the piece belongs to.
   * @param piecePosition The square the piece stands on, 0 to 63.
   * @param isFirstMove Whether the piece has not yet moved.
   * @param numMoves The number of moves the piece has made.
   */
  Piece(final PieceType type, final Alliance alliance, final int piecePosition,
        final boolean isFirstMove, final int numMoves) {
    this.pieceType = type;
    this.piecePosition = piecePosition;
    this.pieceAlliance = alliance;
    this.isFirstMove = isFirstMove;
    this.numMoves = numMoves;
    this.cachedHashCode = computeHashCode();
  }

  /**
   * Returns the type of this piece.
   *
   * @return The type.
   */
  public PieceType getPieceType() {
    return this.pieceType;
  }

  /**
   * Returns the side this piece belongs to.
   *
   * @return The side.
   */
  public Alliance getPieceAllegiance() {
    return this.pieceAlliance;
  }

  /**
   * Returns the square this piece stands on.
   *
   * @return The square, 0 to 63.
   */
  public int getPiecePosition() {
    return this.piecePosition;
  }

  /**
   * Returns whether this piece has not yet moved. A pawn may advance two squares, and a king or
   * rook keeps a castling right, only while it has not moved.
   *
   * @return {@code true} if this piece has not moved.
   */
  public boolean isFirstMove() {
    return this.isFirstMove;
  }

  /**
   * Returns the piece of the given type and side as it stands after a move to the given square:
   * one marked as having moved, which for a king has castled exactly when the move castles and
   * has neither castling flag. The piece is shared rather than created.
   *
   * @param type The type of the piece after the move, being the promotion type for a promotion.
   * @param alliance The side the piece belongs to.
   * @param destination The square the piece moves to, 0 to 63.
   * @param castling Whether the move castles, which matters only for a king.
   * @return The piece after the move.
   */
  public static Piece moved(final PieceType type, final Alliance alliance, final int destination,
                            final boolean castling) {
    return switch (type) {
      case PAWN -> PieceUtils.Instance.getMovedPawn(alliance, destination);
      case KNIGHT -> PieceUtils.Instance.getMovedKnight(alliance, destination);
      case BISHOP -> PieceUtils.Instance.getMovedBishop(alliance, destination);
      case ROOK -> PieceUtils.Instance.getMovedRook(alliance, destination);
      case QUEEN -> PieceUtils.Instance.getMovedQueen(alliance, destination);
      case KING -> PieceUtils.Instance.getMovedKing(alliance, destination, castling);
    };
  }

  /**
   * Returns whether the given object is a piece of the same type and side, on the same square,
   * with the same first move status and move count. {@link King} also compares whether the two
   * kings have castled.
   *
   * @param other The object to compare with.
   * @return {@code true} if the two are equal.
   */
  @Override
  public boolean equals(final Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof Piece otherPiece)) {
      return false;
    }

    return Objects.equals(this.piecePosition, otherPiece.piecePosition) &&
            Objects.equals(this.pieceType, otherPiece.pieceType) &&
            Objects.equals(this.pieceAlliance, otherPiece.pieceAlliance) &&
            this.isFirstMove == otherPiece.isFirstMove &&
            Objects.equals(this.numMoves, otherPiece.numMoves);
  }

  /**
   * Returns a hash code consistent with {@link #equals}, computed when this piece was created.
   *
   * @return The hash code.
   */
  @Override
  public int hashCode() {
    return this.cachedHashCode;
  }

  /**
   * Computes the hash code from the fields {@link #equals} compares.
   *
   * @return The hash code.
   */
  private int computeHashCode() {
    return Objects.hash(pieceType, pieceAlliance, piecePosition, isFirstMove, numMoves);
  }

  /**
   * The six types of chess piece. {@link #toString()} returns a type's upper case letter: P, N, B,
   * R, Q or K.
   */
  public enum PieceType {

    /** A pawn, lettered P. */
    PAWN("P"),

    /** A knight, lettered N. */
    KNIGHT("N"),

    /** A bishop, lettered B. */
    BISHOP("B"),

    /** A rook, lettered R. */
    ROOK("R"),

    /** A queen, lettered Q. */
    QUEEN("Q"),

    /** A king, lettered K. */
    KING("K");

    /** The upper case letter of this type. */
    private final String pieceName;

    /**
     * Returns the upper case letter of this type.
     *
     * @return P, N, B, R, Q or K.
     */
    @Override
    public String toString() {
      return this.pieceName;
    }

    /**
     * Creates a type with the given letter.
     *
     * @param pieceName The upper case letter of the type.
     */
    PieceType(final String pieceName) {
      this.pieceName = pieceName;
    }
  }
}