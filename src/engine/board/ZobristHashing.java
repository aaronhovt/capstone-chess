package engine.board;

import engine.Alliance;
import engine.piece.Pawn;
import engine.piece.King;
import engine.piece.Piece;
import engine.piece.Piece.PieceType;

import java.util.Random;

/**
 * The Zobrist hash of a position: the exclusive or of a random 64-bit number for each piece on
 * its square, one for Black to move, one for each castling right held, as {@link #canCastle}
 * decides it, and one for the file of the en passant pawn. {@link Board} computes the hash once
 * with {@link #calculateBoardHash} and updates it move by move with the other methods.
 * <p>
 * The en passant term is present after every two-square pawn advance, whether or not a capture
 * en passant is possible. Nothing else enters the hash: two positions that differ only in a
 * king's castled status or castling flags, in the move counts of their pieces, or in the move
 * clocks have the same hash. The random numbers come from {@link Random} seeded with 0, so every
 * run of the program computes the same hashes.
 *
 * @author Aaron Ho
 */
public class ZobristHashing {

  /**
   * The number for each piece, indexed by side (0 for White, 1 for Black), then by piece type in
   * {@link PieceType} order, then by square.
   */
  private static final long[][][] PIECE_POSITION_TABLE = new long[2][6][64];

  /**
   * The number present in the hash when Black is to move.
   */
  private static final long SIDE_TO_MOVE;

  /**
   * The numbers of the castling rights: White king side, White queen side, Black king side and
   * Black queen side, in that order.
   */
  private static final long[] CASTLING_RIGHTS = new long[4];

  /**
   * The numbers of the en passant pawn's file, indexed by file from a to h.
   */
  private static final long[] EN_PASSANT_FILE = new long[8];

  /**
   * Fills the tables from {@link Random} seeded with 0.
   */
  static {
    final Random random = new Random(0);
    for (int alliance = 0; alliance < 2; alliance++) {
      for (int pieceType = 0; pieceType < 6; pieceType++) {
        for (int position = 0; position < 64; position++) {
          PIECE_POSITION_TABLE[alliance][pieceType][position] = random.nextLong();
        }
      }
    }
    SIDE_TO_MOVE = random.nextLong();
    for (int i = 0; i < 4; i++) {
      CASTLING_RIGHTS[i] = random.nextLong();
    }
    for (int i = 0; i < 8; i++) {
      EN_PASSANT_FILE[i] = random.nextLong();
    }
  }

  /**
   * Prevents instantiation.
   *
   * @throws RuntimeException Always.
   */
  private ZobristHashing() {
    throw new RuntimeException("Not instantiatable!");
  }

  /**
   * Computes the hash of the given board's position from all of its terms.
   *
   * @param board The board.
   * @return The hash.
   */
  public static long calculateBoardHash(final Board board) {
    long hash = 0;
    for (final Piece piece : board.getAllPieces()) {
      hash ^= getPieceHash(piece);
    }
    if (board.currentPlayer().getAlliance() == Alliance.BLACK) {
      hash ^= SIDE_TO_MOVE;
    }
    if (canCastle(board, true, true)) {
      hash ^= CASTLING_RIGHTS[0];
    }
    if (canCastle(board, true, false)) {
      hash ^= CASTLING_RIGHTS[1];
    }
    if (canCastle(board, false, true)) {
      hash ^= CASTLING_RIGHTS[2];
    }
    if (canCastle(board, false, false)) {
      hash ^= CASTLING_RIGHTS[3];
    }
    final Pawn enPassantPawn = board.getEnPassantPawn();
    if (enPassantPawn != null) {
      final int enPassantFile = enPassantPawn.getPiecePosition() % 8;
      hash ^= EN_PASSANT_FILE[enPassantFile];
    }
    return hash;
  }

  /**
   * Determines whether the given side still holds the given castling right, which is the case when
   * its king has not moved and the rook standing on the right's
   * {@link Board#castlingRookSquare castling rook square} is that side's own rook and has not
   * moved. In standard chess those squares are 63 for white king side, 56 for white queen side, 7
   * for black king side, and 0 for black queen side. This reports only the persistent right, not
   * whether a castling move is legal from the current position.
   *
   * @param board The board.
   * @param isWhite {@code true} to test white's right, {@code false} to test black's.
   * @param kingSide {@code true} to test the king side right, {@code false} to test the queen side
   *     right.
   * @return {@code true} if the right is still held.
   */
  public static boolean canCastle(final Board board, final boolean isWhite,
                                  final boolean kingSide) {
    final King king = isWhite ? board.whitePlayer().getPlayerKing()
            : board.blackPlayer().getPlayerKing();
    if (!king.isFirstMove()) {
      return false;
    }
    final int rookPosition = board.castlingRookSquare(isWhite, kingSide);
    if (rookPosition < 0) {
      return false;
    }
    final Piece rook = board.getPiece(rookPosition);
    return rook != null && rook.getPieceType() == Piece.PieceType.ROOK &&
            rook.getPieceAllegiance() == king.getPieceAllegiance() && rook.isFirstMove();
  }

  /**
   * Returns the given hash with the given piece's term moved from one square to another. Only the
   * piece's type and side are read, not its square.
   *
   * @param hash The hash.
   * @param piece The piece that moves.
   * @param fromPosition The square it leaves.
   * @param toPosition The square it arrives on.
   * @return The hash after the change.
   */
  public static long updateHashPieceMove(long hash,
                                         final Piece piece,
                                         final int fromPosition,
                                         final int toPosition) {
    hash ^= getPieceHash(piece, fromPosition);
    hash ^= getPieceHash(piece, toPosition);
    return hash;
  }

  /**
   * Returns the given hash without the term of the given piece on its own square.
   *
   * @param hash The hash.
   * @param capturedPiece The piece captured.
   * @return The hash after the change.
   */
  public static long updateHashPieceCapture(long hash, final Piece capturedPiece) {
    return hash ^ getPieceHash(capturedPiece);
  }

  /**
   * Returns the given hash with the terms of a castling king and rook moved. The castling rights
   * and the side to move are not changed.
   *
   * @param hash The hash.
   * @param king The king that castles.
   * @param rook The rook that castles.
   * @param kingFrom The square the king leaves.
   * @param kingTo The square the king arrives on.
   * @param rookFrom The square the rook leaves.
   * @param rookTo The square the rook arrives on.
   * @return The hash after the change.
   */
  public static long updateHashCastle(long hash,
                                      final Piece king,
                                      final Piece rook,
                                      final int kingFrom,
                                      final int kingTo,
                                      final int rookFrom,
                                      final int rookTo) {
    hash ^= getPieceHash(king, kingFrom);
    hash ^= getPieceHash(king, kingTo);
    hash ^= getPieceHash(rook, rookFrom);
    hash ^= getPieceHash(rook, rookTo);
    return hash;
  }

  /**
   * Returns the given hash with a pawn's term on the given square replaced by the promoted
   * piece's.
   *
   * @param hash The hash.
   * @param pawn The pawn that promotes.
   * @param promotedPiece The piece the pawn becomes.
   * @param position The square the pawn promotes on.
   * @return The hash after the change.
   */
  public static long updateHashPromotion(long hash,
                                         final Piece pawn,
                                         final Piece promotedPiece,
                                         final int position) {
    hash ^= getPieceHash(pawn, position);
    hash ^= getPieceHash(promotedPiece, position);
    return hash;
  }

  /**
   * Returns the given hash with the side to move changed.
   *
   * @param hash The hash.
   * @return The hash after the change.
   */
  public static long updateHashSideToMove(long hash) {
    return hash ^ SIDE_TO_MOVE;
  }

  /**
   * Returns the given hash with the en passant term of the given file added if it was absent and
   * removed if it was present. A file outside 0 to 7 leaves the hash unchanged.
   *
   * @param hash The hash.
   * @param enPassantFile The file of the en passant pawn, 0 for a to 7 for h.
   * @return The hash after the change.
   */
  public static long updateHashEnPassant(long hash, final int enPassantFile) {
    if (enPassantFile >= 0 && enPassantFile < 8) {
      hash ^= EN_PASSANT_FILE[enPassantFile];
    }
    return hash;
  }

  /**
   * Returns the given hash with the term of the given castling right added if it was absent and
   * removed if it was present. An index outside 0 to 3 leaves the hash unchanged.
   *
   * @param hash The hash.
   * @param castlingRightIndex The right: 0 for White king side, 1 for White queen side, 2 for
   *     Black king side, 3 for Black queen side.
   * @return The hash after the change.
   */
  public static long updateHashCastlingRight(long hash, final int castlingRightIndex) {
    if (castlingRightIndex >= 0 && castlingRightIndex < 4) {
      hash ^= CASTLING_RIGHTS[castlingRightIndex];
    }
    return hash;
  }

  /**
   * Returns the term of the given piece on its own square.
   *
   * @param piece The piece.
   * @return The term.
   */
  private static long getPieceHash(final Piece piece) {
    return getPieceHash(piece, piece.getPiecePosition());
  }

  /**
   * Returns the term of a piece of the given piece's type and side on the given square.
   *
   * @param piece The piece whose type and side are read.
   * @param position The square.
   * @return The term.
   */
  private static long getPieceHash(final Piece piece, final int position) {
    final int allianceIndex = piece.getPieceAllegiance().ordinal();
    final int pieceTypeIndex = convertPieceTypeToIndex(piece.getPieceType());
    return PIECE_POSITION_TABLE[allianceIndex][pieceTypeIndex][position];
  }

  /**
   * Returns the index of the given piece type in {@link #PIECE_POSITION_TABLE}.
   *
   * @param pieceType The piece type.
   * @return 0 for a pawn through 5 for a king, in {@link PieceType} order.
   */
  private static int convertPieceTypeToIndex(final PieceType pieceType) {
    return switch (pieceType) {
      case PAWN -> 0;
      case KNIGHT -> 1;
      case BISHOP -> 2;
      case ROOK -> 3;
      case QUEEN -> 4;
      case KING -> 5;
    };
  }
}