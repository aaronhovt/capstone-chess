package engine.search;

import engine.Alliance;
import engine.board.AttackDetector;
import engine.board.Board;
import engine.board.Move;
import engine.board.MoveCode;
import engine.piece.Piece;

/**
 * Static exchange evaluation: the material a sequence of captures on one square wins or loses,
 * when each side captures with its least valuable piece and either side may stop when going on
 * would lose material. Only the pieces bearing on the square are considered, including sliders
 * that bear on it once a piece in front of them has captured. Pins, checks and promotions are not.
 * <p>
 * Piece values are {@link #SEE_PIECE_VALUES}, in the evaluation network's centipawns. The
 * evaluator holds no state, so the one instance {@link #get()} returns is shared by every thread.
 *
 * @author Aaron Ho
 */
public class StaticExchangeEvaluator {

  /** The only instance. */
  private static final StaticExchangeEvaluator INSTANCE = new StaticExchangeEvaluator();

  /**
   * The piece values, indexed by piece type ordinal, in the evaluation network's centipawns. The
   * king's value exceeds any exchange. The values must ascend in piece type order, the order
   * {@link #TYPES_BY_VALUE} gives.
   */
  private static final int[] SEE_PIECE_VALUES = {
          Tunable.intValue("SEE_PAWN_VALUE", 230),
          Tunable.intValue("SEE_KNIGHT_VALUE", 780),
          Tunable.intValue("SEE_BISHOP_VALUE", 860),
          Tunable.intValue("SEE_ROOK_VALUE", 1185),
          Tunable.intValue("SEE_QUEEN_VALUE", 1925),
          20000
  };

  /** The piece types in ascending order of value. */
  private static final Piece.PieceType[] TYPES_BY_VALUE = Piece.PieceType.values();

  /**
   * Creates the only instance.
   */
  private StaticExchangeEvaluator() {}

  /**
   * Returns the evaluator, which every caller and thread shares.
   *
   * @return The evaluator.
   */
  public static StaticExchangeEvaluator get() {
    return INSTANCE;
  }

  /**
   * Returns the material the exchange opened by the given capture wins for the side making it. A
   * move that does not capture returns zero, and an en passant capture returns a pawn's value
   * without looking at recaptures.
   *
   * @param board The board, standing in the position the move is made from.
   * @param move A move of the side to move.
   * @return The material outcome, positive when the capture wins material.
   */
  public int evaluate(final Board board, final Move move) {
    if (!move.isAttack()) {
      return 0;
    }

    final int targetSquare = move.getDestinationCoordinate();
    final Piece attackingPiece = move.getMovedPiece();
    final int attackerValue = getPieceValue(attackingPiece.getPieceType());
    final Piece capturedPiece = move.getAttackedPiece();
    final int capturedValue = getPieceValue(capturedPiece.getPieceType());

    if (MoveCode.isEnPassant(MoveCode.of(move))) {
      return SEE_PIECE_VALUES[0];
    }

    return swapOffValue(board, targetSquare, capturedValue, attackerValue,
            attackingPiece.getPiecePosition(), board.currentPlayer().getOpponent().getAlliance());
  }

  /**
   * Returns the value {@link #evaluate(Board, Move)} gives for the equal move.
   *
   * @param board The board, standing in the position the move is made from.
   * @param move A packed move of the side to move.
   * @return The material outcome, positive when the capture wins material.
   */
  public int evaluate(final Board board, final int move) {
    if (!MoveCode.isCapture(move)) {
      return 0;
    }
    if (MoveCode.isEnPassant(move)) {
      return SEE_PIECE_VALUES[0];
    }

    final int origin = MoveCode.origin(move);
    final int targetSquare = MoveCode.destination(move);
    final int attackerValue = getPieceValue(board.getPiece(origin).getPieceType());
    final int capturedValue = getPieceValue(board.getPiece(targetSquare).getPieceType());
    return swapOffValue(board, targetSquare, capturedValue, attackerValue, origin,
            board.currentPlayer().getOpponent().getAlliance());
  }

  /**
   * Returns the material a quiet move loses to the exchange on its destination square, where the
   * opponent may open the exchange by capturing the moved piece. A capture, a promotion and a
   * castling move return zero.
   *
   * @param board The board, standing in the position the move is made from.
   * @param move A packed move of the side to move.
   * @return The material outcome of the exchange for the side making the move, zero or negative.
   */
  public int evaluateQuiet(final Board board, final int move) {
    if (MoveCode.isCapture(move) || MoveCode.promotionType(move) != null
            || MoveCode.isCastle(move)) {
      return 0;
    }

    final int origin = MoveCode.origin(move);
    final int movedValue = getPieceValue(board.getPiece(origin).getPieceType());
    return swapOffValue(board, MoveCode.destination(move), 0, movedValue, origin,
            board.currentPlayer().getOpponent().getAlliance());
  }

  /**
   * Computes the material a capture sequence leaves the side making the first capture with,
   * from that side's perspective. Each side captures with its least valuable remaining attacker,
   * and a side that would lose material by continuing the sequence stops instead. A slider
   * standing behind a capturing piece on its line joins the sequence once that piece has captured.
   * Of two attackers of the same type, the one on the lower-numbered square captures first.
   *
   * @param board The board.
   * @param targetSquare The square the exchange takes place on.
   * @param capturedValue The value of the piece taken by the first capture.
   * @param attackerValue The value of the piece making the first capture.
   * @param firstAttackerSquare The square of the piece making the first capture.
   * @param defendingSide The side that recaptures first.
   * @return The material outcome of the sequence for the side making the first capture.
   */
  private int swapOffValue(final Board board, final int targetSquare,
                           final int capturedValue, final int attackerValue,
                           final int firstAttackerSquare, final Alliance defendingSide) {
    final long queens = board.getPieces(Alliance.WHITE, Piece.PieceType.QUEEN) |
            board.getPieces(Alliance.BLACK, Piece.PieceType.QUEEN);
    final long diagonalSliders = board.getPieces(Alliance.WHITE, Piece.PieceType.BISHOP) |
            board.getPieces(Alliance.BLACK, Piece.PieceType.BISHOP) | queens;
    final long orthogonalSliders = board.getPieces(Alliance.WHITE, Piece.PieceType.ROOK) |
            board.getPieces(Alliance.BLACK, Piece.PieceType.ROOK) | queens;
    long occupancy = board.getOccupancy() & ~(1L << firstAttackerSquare);
    long attackers = (AttackDetector.attackersOf(targetSquare, board) |
            slidersThrough(targetSquare, firstAttackerSquare, occupancy, diagonalSliders,
                    orthogonalSliders)) & occupancy;

    int balance = capturedValue;
    int lower = Integer.MIN_VALUE;
    int upper = balance;
    int movedValue = attackerValue;
    Alliance side = defendingSide;

    while (true) {
      int attackerSquare = -1;
      Piece.PieceType attackerType = null;
      for (final Piece.PieceType type : TYPES_BY_VALUE) {
        final long candidates = attackers & board.getPieces(side, type);
        if (candidates != 0L) {
          attackerSquare = Long.numberOfTrailingZeros(candidates);
          attackerType = type;
          break;
        }
      }
      if (attackerSquare < 0) {
        break;
      }

      occupancy &= ~(1L << attackerSquare);
      if (attackerType != Piece.PieceType.KNIGHT) {
        attackers |= slidersThrough(targetSquare, attackerSquare, occupancy, diagonalSliders,
                orthogonalSliders);
      }
      attackers &= occupancy;

      if (side == defendingSide) {
        balance -= movedValue;
        lower = Math.max(lower, balance);
        if (lower >= upper) {
          return upper;
        }
      } else {
        balance += movedValue;
        upper = Math.min(upper, balance);
        if (upper <= lower) {
          return lower;
        }
      }
      movedValue = getPieceValue(attackerType);
      side = side.isWhite() ? Alliance.BLACK : Alliance.WHITE;
    }

    return Math.max(lower, Math.min(upper, balance));
  }

  /**
   * Returns the sliders that bear on the target square along the line through the given square,
   * given the occupancy. The result can include sliders that already bore on the target square.
   *
   * @param targetSquare The square the exchange takes place on.
   * @param vacatedSquare The square a piece has just left.
   * @param occupancy The occupied squares, as one bit per square.
   * @param diagonalSliders The bishops and queens of both sides, as one bit per square.
   * @param orthogonalSliders The rooks and queens of both sides, as one bit per square.
   * @return The squares of the sliders, as one bit per square.
   */
  private static long slidersThrough(final int targetSquare, final int vacatedSquare,
                                     final long occupancy, final long diagonalSliders,
                                     final long orthogonalSliders) {
    return AttackDetector.onOrthogonalLine(targetSquare, vacatedSquare)
            ? AttackDetector.rookAttacks(targetSquare, occupancy) & orthogonalSliders
            : AttackDetector.bishopAttacks(targetSquare, occupancy) & diagonalSliders;
  }

  /**
   * Returns the value of the given piece type, from {@link #SEE_PIECE_VALUES}.
   *
   * @param pieceType The piece type.
   * @return The value.
   */
  public int getPieceValue(final Piece.PieceType pieceType) {
    return switch (pieceType) {
      case PAWN -> SEE_PIECE_VALUES[0];
      case KNIGHT -> SEE_PIECE_VALUES[1];
      case BISHOP -> SEE_PIECE_VALUES[2];
      case ROOK -> SEE_PIECE_VALUES[3];
      case QUEEN -> SEE_PIECE_VALUES[4];
      case KING -> SEE_PIECE_VALUES[5];
    };
  }
}
