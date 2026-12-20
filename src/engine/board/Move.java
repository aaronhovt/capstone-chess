package engine.board;

import engine.piece.Piece;

/**
 * A move of a chess game as an object, for the code that works with moves outside the search:
 * the GUI, the UCI adapter, the opening book and the testing tools. Each one wraps a packed move
 * from {@link MoveGenerator} together with the pieces it involves, read from the board it was
 * created on. The search works on the packed moves directly.
 * <p>
 * A move is applied to a board through {@link Board#makeMove(Move)}, which applies its packed
 * form, {@link MoveCode#of(Move)}.
 *
 * @author Aaron Ho
 */
public final class Move {

  /** The move that stands for the absence of a move. */
  private static final Move NULL_MOVE = new Move(null, MoveCode.NONE, null, null, null);

  /** The long algebraic notation of a move that leaves no square, such as the null move. */
  private static final String NULL_MOVE_NOTATION = "0000";

  /**
   * The board this move was created on, read only by {@link #toString()}, whose result is
   * correct only until that board is changed.
   */
  private final Board board;

  /** The packed form of this move, or {@link MoveCode#NONE} for the null move. */
  private final int code;

  /** The piece that moves, or {@code null} for the null move. */
  private final Piece movedPiece;

  /** The piece this move captures, or {@code null} if it captures nothing. */
  private final Piece attackedPiece;

  /** The piece a pawn becomes by this move, or {@code null} if this move is not a promotion. */
  private final Piece promotionPiece;

  /**
   * Creates a move from its packed form and the pieces it involves.
   *
   * @param board The board the move was created on.
   * @param code The packed move.
   * @param movedPiece The piece that moves.
   * @param attackedPiece The piece captured, or {@code null}.
   * @param promotionPiece The piece promoted to, or {@code null}.
   */
  private Move(final Board board, final int code, final Piece movedPiece,
               final Piece attackedPiece, final Piece promotionPiece) {
    this.board = board;
    this.code = code;
    this.movedPiece = movedPiece;
    this.attackedPiece = attackedPiece;
    this.promotionPiece = promotionPiece;
  }

  /**
   * Returns the move that stands for the absence of a move. There is one such move, so it may be
   * compared by identity.
   *
   * @return The null move.
   */
  public static Move nullMove() {
    return NULL_MOVE;
  }

  /**
   * Creates the move the given packed move describes on the given board.
   *
   * @param board The board the move belongs to, standing in the position it was generated in.
   * @param move A move {@link MoveGenerator} generates on that board, for either side.
   * @return The move.
   */
  public static Move fromCode(final Board board, final int move) {
    final int destination = MoveCode.destination(move);
    final Piece moved = board.getPiece(MoveCode.origin(move));
    final Piece attacked;
    if (MoveCode.isCastle(move)) {
      attacked = null;
    } else if (MoveCode.isEnPassant(move)) {
      attacked = board.getEnPassantPawn();
    } else {
      attacked = board.getPiece(destination);
    }
    final Piece.PieceType promotionType = MoveCode.promotionType(move);
    final Piece promotion = promotionType == null ? null :
            Piece.moved(promotionType, moved.getPieceAllegiance(), destination, false);
    return new Move(board, move, moved, attacked, promotion);
  }

  /**
   * Returns the move between the given squares on the given board, promoting to a queen if the
   * move is a promotion, as {@link #find(Board, int, int, Piece.PieceType)} finds it.
   *
   * @param board The board.
   * @param origin The square the moved piece stands on.
   * @param destination The square it moves to.
   * @return The move, or the null move if there is no such move.
   */
  public static Move find(final Board board, final int origin, final int destination) {
    return find(board, origin, destination, Piece.PieceType.QUEEN);
  }

  /**
   * Returns the move between the given squares on the given board, promoting to the given type
   * if the move is a promotion. The move is looked for among the pseudo-legal moves of both sides,
   * {@link Board#getAllPseudoLegalMoves()}, so the caller must check that it belongs to the side to
   * move and test it with {@link Board#isLegal(Move)}.
   *
   * @param board The board.
   * @param origin The square the moved piece stands on.
   * @param destination The square it moves to.
   * @param promotionType The type to promote to, which is ignored if the move is not a promotion.
   * @return The move, or the null move if there is no such move.
   */
  public static Move find(final Board board, final int origin, final int destination,
                          final Piece.PieceType promotionType) {
    for (final Move move : board.getAllPseudoLegalMoves()) {
      if (move.getCurrentCoordinate() != origin ||
              move.getDestinationCoordinate() != destination) {
        continue;
      }
      if (move.promotionPiece == null || move.promotionPiece.getPieceType() == promotionType) {
        return move;
      }
    }
    return NULL_MOVE;
  }

  /**
   * Returns the packed form of this move.
   *
   * @return The packed move, or {@link MoveCode#NONE} for the null move.
   */
  int code() {
    return this.code;
  }

  /**
   * Returns the piece a pawn is promoted to by this move.
   *
   * @return The promotion piece, or {@code null} if this move is not a promotion.
   */
  public Piece getPromotionPiece() {
    return this.promotionPiece;
  }

  /**
   * Returns whether the given object is a move with the same origin, destination and promotion
   * type. The moved piece, the captured piece and the board are not compared, so the same move
   * made in two positions compares equal.
   *
   * @param other The object to compare with.
   * @return {@code true} if the two are equal.
   */
  @Override
  public boolean equals(final Object other) {
    if (this == other) return true;
    if (!(other instanceof Move otherMove)) return false;
    return getCurrentCoordinate() == otherMove.getCurrentCoordinate() &&
            getDestinationCoordinate() == otherMove.getDestinationCoordinate() &&
            promotionType() == otherMove.promotionType();
  }

  /**
   * Returns a hash code consistent with {@link #equals}.
   *
   * @return The hash code.
   */
  @Override
  public int hashCode() {
    final Piece.PieceType promotion = promotionType();
    return ((getCurrentCoordinate() + 1) << 9) | (getDestinationCoordinate() << 3) |
            (promotion == null ? 0 : promotion.ordinal() + 1);
  }

  /**
   * Returns the type a pawn is promoted to by this move.
   *
   * @return The promotion type, or {@code null} if this move is not a promotion.
   */
  private Piece.PieceType promotionType() {
    return this.promotionPiece != null ? this.promotionPiece.getPieceType() : null;
  }

  /**
   * Returns the square the moved piece stands on.
   *
   * @return The origin square, or -1 for the null move.
   */
  public int getCurrentCoordinate() {
    return this.movedPiece != null ? this.movedPiece.getPiecePosition() : -1;
  }

  /**
   * Returns the square the moved piece arrives on.
   *
   * @return The destination square, or -1 for the null move.
   */
  public int getDestinationCoordinate() {
    return this.code == MoveCode.NONE ? -1 : MoveCode.destination(this.code);
  }

  /**
   * Returns the piece that moves, as it stands before the move.
   *
   * @return The moved piece, or {@code null} for the null move.
   */
  public Piece getMovedPiece() {
    return this.movedPiece;
  }

  /**
   * Returns whether this move captures a piece, en passant included.
   *
   * @return {@code true} if the move captures.
   */
  public boolean isAttack() {
    return this.attackedPiece != null;
  }

  /**
   * Returns whether this move castles.
   *
   * @return {@code true} if the move castles.
   */
  public boolean isCastlingMove() {
    return this.code != MoveCode.NONE && MoveCode.isCastle(this.code);
  }

  /**
   * Returns the piece this move captures, which for an en passant capture is the pawn beside
   * the destination.
   *
   * @return The captured piece, or {@code null} if the move captures nothing.
   */
  public Piece getAttackedPiece() {
    return this.attackedPiece;
  }

  /**
   * Returns this move in the notation {@link #toNotation(Board)} describes, read against the
   * board this move was created on. The result is correct only until that board is changed;
   * {@link #toNotation(Board)} takes the position explicitly.
   *
   * @return The algebraic notation for this move.
   */
  @Override
  public String toString() {
    return render(this.board);
  }

  /**
   * Returns this move in standard algebraic notation as it reads in the given position: "Nf3" or
   * "Rxe1" for a piece, "e4" or "dxe5" for a pawn, "e8=Q" or "dxe8=N" for a promotion, and "O-O"
   * or "O-O-O" for castling, with no check or mate sign. When another legal move of a piece of the
   * same side and type arrives on the same square, a piece move carries its origin file if that
   * tells the pieces apart, as in "Nbd7", otherwise its origin rank, as in "R1a5", otherwise its
   * whole origin square, as in "Qh4e1". A move of the side not to move in the given position is
   * never given an origin. The position is read when this is called, so a caller that needs the
   * notation after changing the board must keep the returned string.
   *
   * @param position The board standing in the position this move is made from.
   * @return The algebraic notation for this move.
   */
  public String toNotation(final Board position) {
    return render(position);
  }

  /**
   * Returns this move in long algebraic notation: the origin square, the destination square, and
   * for a promotion the lowercase letter of the piece promoted to, read from the board after the
   * move. A move that leaves no square, such as the null move, is written as "0000".
   *
   * @param resultingBoard The board produced by executing the move.
   * @return The long algebraic notation of the move.
   */
  public String toLongAlgebraicNotation(final Board resultingBoard) {
    final int origin = getCurrentCoordinate();
    if (!BoardUtils.isValidTileCoordinate(origin)) {
      return NULL_MOVE_NOTATION;
    }
    final int destination = getDestinationCoordinate();
    final String notation = BoardUtils.squareName(origin) +
            BoardUtils.squareName(destination);
    final Piece placedPiece = resultingBoard.getPiece(destination);
    if (getMovedPiece().getPieceType() == Piece.PieceType.PAWN &&
            placedPiece != null && placedPiece.getPieceType() != Piece.PieceType.PAWN) {
      return notation + placedPiece.getPieceType().toString().toLowerCase();
    }
    return notation;
  }

  /**
   * Returns this move in the notation {@link #toNotation(Board)} describes, read against the
   * given position, or "Null Move" for the null move.
   *
   * @param position The board the piece move is disambiguated against.
   * @return The algebraic notation for this move.
   */
  private String render(final Board position) {
    if (this == NULL_MOVE) {
      return "Null Move";
    }
    final int origin = getCurrentCoordinate();
    final int destination = getDestinationCoordinate();
    final String target = BoardUtils.squareName(destination);
    if (isCastlingMove()) {
      return destination % BoardUtils.NUM_TILES_PER_ROW == 6 ? "O-O" : "O-O-O";
    }
    final String capture = isAttack() ? "x" : "";
    if (this.movedPiece.getPieceType() == Piece.PieceType.PAWN) {
      final String pawnMove = isAttack() ?
              BoardUtils.squareName(origin).charAt(0) + capture + target : target;
      return this.promotionPiece == null ? pawnMove :
              pawnMove + "=" + this.promotionPiece.getPieceType();
    }
    return this.movedPiece.getPieceType() + disambiguation(position) + capture + target;
  }

  /**
   * Returns what of its origin square this move's piece must name to tell it apart from the other
   * pieces of the same side and type with a legal move to the same square in the given position:
   * nothing if there are none, the file if none of them shares it, otherwise the rank if none of
   * them shares that, otherwise the whole square. A move of the side not to move names nothing.
   *
   * @param position The board standing in the position this move is made from.
   * @return The file, the rank, the square, or an empty string.
   */
  private String disambiguation(final Board position) {
    if (position.currentPlayer().getAlliance() != this.movedPiece.getPieceAllegiance()) {
      return "";
    }
    final String origin = BoardUtils.squareName(getCurrentCoordinate());
    boolean rivals = false;
    boolean sharedFile = false;
    boolean sharedRank = false;
    for (final Move move : position.currentPlayer().getPseudoLegalMoves()) {
      if (move.getDestinationCoordinate() != getDestinationCoordinate() ||
              move.getCurrentCoordinate() == getCurrentCoordinate() ||
              move.getMovedPiece().getPieceType() != this.movedPiece.getPieceType() ||
              !position.isLegal(move)) {
        continue;
      }
      final String other = BoardUtils.squareName(move.getCurrentCoordinate());
      rivals = true;
      sharedFile |= other.charAt(0) == origin.charAt(0);
      sharedRank |= other.charAt(1) == origin.charAt(1);
    }
    if (!rivals) {
      return "";
    }
    if (!sharedFile) {
      return origin.substring(0, 1);
    }
    return sharedRank ? origin : origin.substring(1);
  }
}