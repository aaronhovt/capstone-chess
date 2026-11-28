package engine.forPlayer.forAI;

import engine.Alliance;
import engine.forBoard.AttackDetector;
import engine.forBoard.Board;
import engine.forBoard.Move;
import engine.forBoard.MoveCode;
import engine.forPiece.Piece;

/**
 * The StaticExchangeEvaluator class implements Static Exchange Evaluation (SEE) for accurate assessment
 * of capture sequences in chess positions. SEE recursively evaluates the best possible outcome of a
 * capture sequence for each side, providing critical information for move ordering and pruning decisions
 * in search algorithms. This evaluation helps distinguish between profitable and unprofitable exchanges.
 * <p>
 * The class follows the singleton pattern to ensure consistent evaluation across the chess engine.
 * It uses the evaluation network's piece values and considers factors such as piece defense and
 * attack sequences to determine the material outcome of captures.
 * <p>
 * The attackers are read from the board's bitboards through {@link AttackDetector}, which
 * disregards whatever occupies the target square, so pieces defending it are found as well as
 * pieces that could capture on it.
 *
 * @author Aaron Ho
 */
public class StaticExchangeEvaluator {

  /** The singleton instance of the StaticExchangeEvaluator for global access. */
  private static final StaticExchangeEvaluator INSTANCE = new StaticExchangeEvaluator();

  /**
   * The piece values used for SEE calculations, indexed by piece type ordinal. Each is the
   * evaluation network's average value of the piece, in its centipawns. The king's value exceeds
   * any exchange.
   */
  private static final int[] SEE_PIECE_VALUES = {
          230,
          780,
          860,
          1185,
          1925,
          20000
  };

  /** The piece types in ascending order of SEE value. */
  private static final Piece.PieceType[] TYPES_BY_VALUE = Piece.PieceType.values();

  /**
   * Constructs a new StaticExchangeEvaluator instance.
   * Private constructor enforces the singleton pattern.
   */
  private StaticExchangeEvaluator() {}

  /**
   * Returns the singleton instance of the StaticExchangeEvaluator.
   *
   * @return The singleton StaticExchangeEvaluator instance.
   */
  public static StaticExchangeEvaluator get() {
    return INSTANCE;
  }

  /**
   * Evaluates the material gain or loss from a capture move using static exchange evaluation.
   * The method simulates the optimal capture sequence for both sides and returns the expected
   * material outcome. Non-capture moves return a value of zero.
   *
   * @param board The current chess board state.
   * @param move The capture move to evaluate.
   * @return The estimated material gain or loss, positive values favor the side making the initial capture.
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
   * Evaluates the material gain or loss from a packed capture move, giving the value
   * {@link #evaluate(Board, Move)} gives for the equal move. Non-capture moves return zero.
   *
   * @param board The current chess board state.
   * @param move The packed capture move to evaluate, for the side to move.
   * @return The estimated material gain or loss, positive values favor the side making the initial capture.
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
   * Evaluates the material a packed quiet move loses to the exchange on its destination square,
   * using static exchange evaluation. The opponent may open the exchange by capturing the moved
   * piece, and each side stops when continuing would lose material. A capture, a promotion and a
   * castling move return zero.
   *
   * @param board The current chess board state.
   * @param move The packed move to evaluate, for the side to move.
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
   * @param board The current chess board state.
   * @param targetSquare The square the exchange takes place on.
   * @param capturedValue The value of the piece taken by the first capture.
   * @param attackerValue The value of the piece making the first capture.
   * @param firstAttackerSquare The square of the piece making the first capture.
   * @param defendingSide The alliance that recaptures first.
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

    // The balance is the material the first capturer has gained so far. Either side may stop
    // after the other has captured: lower is the best balance the first capturer can stop on,
    // upper the best its opponent can stop on.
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
   * @param occupancy The occupied squares, as one bit per tile.
   * @param diagonalSliders The bishops and queens of both alliances, as one bit per tile.
   * @param orthogonalSliders The rooks and queens of both alliances, as one bit per tile.
   * @return The squares of the sliders, as one bit per tile.
   */
  private static long slidersThrough(final int targetSquare, final int vacatedSquare,
                                     final long occupancy, final long diagonalSliders,
                                     final long orthogonalSliders) {
    return AttackDetector.onOrthogonalLine(targetSquare, vacatedSquare)
            ? AttackDetector.rookAttacks(targetSquare, occupancy) & orthogonalSliders
            : AttackDetector.bishopAttacks(targetSquare, occupancy) & diagonalSliders;
  }

  /**
   * Returns the SEE value for a given piece type.
   *
   * @param pieceType The type of piece to evaluate.
   * @return The SEE value for the piece type.
   */
  private int getPieceValue(Piece.PieceType pieceType) {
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
