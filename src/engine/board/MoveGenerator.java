package engine.board;

import engine.Alliance;
import engine.piece.King;
import engine.piece.Pawn;
import engine.piece.Piece;

import java.util.Arrays;

/**
 * Writes a side's pseudo-legal moves into an int array as {@link MoveCode}s, in this order: the
 * side's pieces in ascending square order, each piece's moves in the order of its steps or rays,
 * and the castling moves last, king side first. A pseudo-legal move may leave the mover's own
 * king attacked; {@link Board#isLegal(int)} tests that. A pawn move to the last rank is written
 * as four moves, promoting to a queen, a rook, a bishop and a knight in that order.
 * {@link engine.player.Player#getPseudoLegalMoves()} lists the same moves in the same order.
 *
 * @author Aaron Ho
 */
public final class MoveGenerator {

  /** The least length of an array that can hold every move {@link #generate} writes. */
  public static final int MAX_MOVES = 256;

  /** The first square of White's back rank (a1). */
  private static final int WHITE_BACK_RANK = 56;

  /** The first square of Black's back rank (a8). */
  private static final int BLACK_BACK_RANK = 0;

  /** The file a king castling on the king side arrives on (g). */
  private static final int KING_SIDE_KING_FILE = 6;

  /** The file a king castling on the queen side arrives on (c). */
  private static final int QUEEN_SIDE_KING_FILE = 2;

  /** The file a rook castling on the king side arrives on (f). */
  private static final int KING_SIDE_ROOK_FILE = 5;

  /** The file a rook castling on the queen side arrives on (d). */
  private static final int QUEEN_SIDE_ROOK_FILE = 3;

  /** The rank and file steps of the knight, in the order the knight generates them. */
  private static final int[][] KNIGHT_STEPS = {
          { -2, -1 }, { -2, 1 }, { -1, -2 }, { -1, 2 }, { 1, -2 }, { 1, 2 }, { 2, -1 }, { 2, 1 }
  };

  /** The rank and file steps of the king and queen, in the order those pieces generate them. */
  private static final int[][] QUEEN_STEPS = {
          { -1, -1 }, { -1, 0 }, { -1, 1 }, { 0, -1 }, { 0, 1 }, { 1, -1 }, { 1, 0 }, { 1, 1 }
  };

  /** The rank and file steps of the bishop, in the order the bishop generates them. */
  private static final int[][] BISHOP_STEPS = { { -1, -1 }, { -1, 1 }, { 1, -1 }, { 1, 1 } };

  /** The rank and file steps of the rook, in the order the rook generates them. */
  private static final int[][] ROOK_STEPS = { { -1, 0 }, { 0, -1 }, { 0, 1 }, { 1, 0 } };

  /** The squares a knight reaches from each square, in generation order. */
  private static final int[][] KNIGHT_TARGETS = computeSteps(KNIGHT_STEPS);

  /** The squares a king reaches from each square, in generation order. */
  private static final int[][] KING_TARGETS = computeSteps(QUEEN_STEPS);

  /** The squares of each ray a bishop slides along from each square, in generation order. */
  private static final long[][] BISHOP_RAYS = computeRays(BISHOP_STEPS);

  /** The squares of each ray a rook slides along from each square, in generation order. */
  private static final long[][] ROOK_RAYS = computeRays(ROOK_STEPS);

  /** The squares of each ray a queen slides along from each square, in generation order. */
  private static final long[][] QUEEN_RAYS = computeRays(QUEEN_STEPS);

  /** Whether each of the bishop's rays runs toward higher squares, in generation order. */
  private static final boolean[] BISHOP_ASCENDING = computeAscending(BISHOP_STEPS);

  /** Whether each of the rook's rays runs toward higher squares, in generation order. */
  private static final boolean[] ROOK_ASCENDING = computeAscending(ROOK_STEPS);

  /** Whether each of the queen's rays runs toward higher squares, in generation order. */
  private static final boolean[] QUEEN_ASCENDING = computeAscending(QUEEN_STEPS);

  /** The promotion piece types, in the order a promotion is generated. */
  private static final Piece.PieceType[] PROMOTION_TYPES = {
          Piece.PieceType.QUEEN, Piece.PieceType.ROOK, Piece.PieceType.BISHOP,
          Piece.PieceType.KNIGHT
  };

  /** Prevents instantiation, since this class holds only tables and static generation. */
  private MoveGenerator() {
  }

  /**
   * Writes the given side's pseudo-legal moves on the given board into the given array, from
   * index zero.
   *
   * @param board The board to generate on.
   * @param side The side whose moves are generated.
   * @param moves The array to write into, of length at least {@link #MAX_MOVES}.
   * @return The number of moves written.
   */
  public static int generate(final Board board, final Alliance side, final int[] moves) {
    return generate(board, side, moves, false);
  }

  /**
   * Writes the moves the given side's quiescence search considers into the given array, from
   * index zero: every capture, en passant captures and capturing promotions to each piece
   * included, and every promotion to a queen that captures nothing. They are written in the order
   * {@link #generate} writes them.
   *
   * @param board The board to generate on.
   * @param side The side whose moves are generated.
   * @param moves The array to write into, of length at least {@link #MAX_MOVES}.
   * @return The number of moves written.
   */
  public static int generateQuiescence(final Board board, final Alliance side, final int[] moves) {
    return generate(board, side, moves, true);
  }

  /**
   * Writes the given side's pseudo-legal moves, or only those {@link #generateQuiescence}
   * describes, into the given array, from index zero.
   *
   * @param board The board to generate on.
   * @param side The side whose moves are generated.
   * @param moves The array to write into, of length at least {@link #MAX_MOVES}.
   * @param quiescence Whether to write only the quiescence moves.
   * @return The number of moves written.
   */
  private static int generate(final Board board, final Alliance side, final int[] moves,
                              final boolean quiescence) {
    final long own = board.getOccupancy(side);
    final long occupied = board.getOccupancy();
    int count = 0;
    for (long remaining = own; remaining != 0L; remaining &= remaining - 1) {
      final int square = Long.numberOfTrailingZeros(remaining);
      count = addPieceMoves(board, board.getPiece(square), square, own, occupied, quiescence,
              moves, count);
    }
    return quiescence ? count : addCastles(board, side, moves, count);
  }

  /**
   * Writes the pseudo-legal moves of the given side's piece on the given square into the given
   * array, from index zero, followed by the side's castling moves if that piece is its king. Each
   * is a move {@link #generate} writes. A square that does not hold one of the side's pieces has
   * no moves.
   *
   * @param board The board to generate on.
   * @param side The side whose moves are generated.
   * @param square The square of the piece whose moves are generated.
   * @param moves The array to write into, of length at least {@link #MAX_MOVES}.
   * @return The number of moves written.
   */
  public static int generateFrom(final Board board, final Alliance side, final int square,
                                 final int[] moves) {
    final long own = board.getOccupancy(side);
    if ((own & (1L << square)) == 0L) {
      return 0;
    }
    final Piece piece = board.getPiece(square);
    final int count = addPieceMoves(board, piece, square, own, board.getOccupancy(), false,
            moves, 0);
    return piece.getPieceType() == Piece.PieceType.KING ? addCastles(board, side, moves, count)
            : count;
  }

  /**
   * Appends the moves of one piece, other than castling.
   *
   * @param board The board to generate on.
   * @param piece The piece whose moves are appended.
   * @param square The square the piece stands on.
   * @param own The squares of the moving side's pieces.
   * @param occupied The occupied squares.
   * @param quiescence Whether to append only the moves {@link #generateQuiescence} describes.
   * @param moves The array to append to.
   * @param count The number of moves already in the array.
   * @return The number of moves in the array afterwards.
   */
  private static int addPieceMoves(final Board board, final Piece piece, final int square,
                                   final long own, final long occupied, final boolean quiescence,
                                   final int[] moves, final int count) {
    return switch (piece.getPieceType()) {
      case PAWN -> addPawnMoves(board, (Pawn) piece, own, occupied, quiescence, moves, count);
      case KNIGHT -> addSteps(KNIGHT_TARGETS[square], square, own, occupied, quiescence, moves,
              count);
      case BISHOP -> addSlides(BISHOP_RAYS[square], BISHOP_ASCENDING,
              AttackDetector.bishopAttacks(square, occupied), square, own, occupied, quiescence,
              moves, count);
      case ROOK -> addSlides(ROOK_RAYS[square], ROOK_ASCENDING,
              AttackDetector.rookAttacks(square, occupied), square, own, occupied, quiescence,
              moves, count);
      case QUEEN -> addSlides(QUEEN_RAYS[square], QUEEN_ASCENDING,
              AttackDetector.bishopAttacks(square, occupied)
                      | AttackDetector.rookAttacks(square, occupied), square, own, occupied,
              quiescence, moves, count);
      case KING -> addSteps(KING_TARGETS[square], square, own, occupied, quiescence, moves,
              count);
    };
  }

  /**
   * Appends the moves of a knight or a king on the given square.
   *
   * @param targets The squares the piece reaches, in generation order.
   * @param origin The square the piece stands on.
   * @param own The squares of the moving side's pieces.
   * @param occupied The occupied squares.
   * @param capturesOnly Whether to leave out the moves that capture nothing.
   * @param moves The array to append to.
   * @param count The number of moves already in the array.
   * @return The number of moves in the array afterwards.
   */
  private static int addSteps(final int[] targets, final int origin, final long own,
                              final long occupied, final boolean capturesOnly, final int[] moves,
                              int count) {
    for (final int target : targets) {
      final long bit = 1L << target;
      if ((occupied & bit) == 0L) {
        if (!capturesOnly) {
          moves[count++] = MoveCode.of(origin, target, null, 0);
        }
      } else if ((own & bit) == 0L) {
        moves[count++] = MoveCode.of(origin, target, null, MoveCode.CAPTURE);
      }
    }
    return count;
  }

  /**
   * Appends the moves of a bishop, a rook or a queen on the given square, ray by ray in generation
   * order and along each ray outward from the piece.
   *
   * @param rays The squares of each ray the piece slides along, in generation order.
   * @param ascending Whether each ray runs toward higher squares, in the order of the rays.
   * @param attacks The squares the piece attacks.
   * @param origin The square the piece stands on.
   * @param own The squares of the moving side's pieces.
   * @param occupied The occupied squares.
   * @param capturesOnly Whether to leave out the moves that capture nothing.
   * @param moves The array to append to.
   * @param count The number of moves already in the array.
   * @return The number of moves in the array afterwards.
   */
  private static int addSlides(final long[] rays, final boolean[] ascending, final long attacks,
                               final int origin, final long own, final long occupied,
                               final boolean capturesOnly, final int[] moves, int count) {
    final long targets = attacks & ~own & (capturesOnly ? occupied : -1L);
    if (targets == 0L) {
      return count;
    }
    for (int direction = 0; direction < rays.length; direction++) {
      long reached = targets & rays[direction];
      if (ascending[direction]) {
        for (; reached != 0L; reached &= reached - 1) {
          final int target = Long.numberOfTrailingZeros(reached);
          moves[count++] = MoveCode.of(origin, target, null,
                  (occupied & (1L << target)) != 0L ? MoveCode.CAPTURE : 0);
        }
      } else {
        while (reached != 0L) {
          final int target = 63 - Long.numberOfLeadingZeros(reached);
          reached ^= 1L << target;
          moves[count++] = MoveCode.of(origin, target, null,
                  (occupied & (1L << target)) != 0L ? MoveCode.CAPTURE : 0);
        }
      }
    }
    return count;
  }

  /**
   * Appends the moves of the given pawn: its single advance, its two-square advance, and its two
   * diagonal captures, each promoting where it reaches the last rank, and its en passant capture.
   *
   * @param board The board to generate on.
   * @param pawn The pawn.
   * @param own The squares of the moving side's pieces.
   * @param occupied The occupied squares.
   * @param quiescence Whether to write only the captures and the quiet promotions to a queen.
   * @param moves The array to append to.
   * @param count The number of moves already in the array.
   * @return The number of moves in the array afterwards.
   */
  private static int addPawnMoves(final Board board, final Pawn pawn, final long own,
                                  final long occupied, final boolean quiescence, final int[] moves,
                                  int count) {
    final Alliance alliance = pawn.getPieceAllegiance();
    final boolean white = alliance.isWhite();
    final int origin = pawn.getPiecePosition();
    final int direction = alliance.getDirection();
    final int file = origin % BoardUtils.NUM_TILES_PER_ROW;
    final int rank = origin / BoardUtils.NUM_TILES_PER_ROW;

    final int advance = origin + direction * 8;
    if (BoardUtils.isValidTileCoordinate(advance) && (occupied & (1L << advance)) == 0L) {
      if (!quiescence) {
        count = addPawnMove(alliance, origin, advance, 0, moves, count);
      } else if (alliance.isPawnPromotionSquare(advance)) {
        moves[count++] = MoveCode.of(origin, advance, Piece.PieceType.QUEEN, 0);
      }
    }

    final int jump = origin + direction * 16;
    if (!quiescence && BoardUtils.isValidTileCoordinate(jump) && pawn.isFirstMove() &&
            ((rank == 1 && !white) || (rank == 6 && white)) &&
            (occupied & (1L << jump)) == 0L && (occupied & (1L << advance)) == 0L) {
      moves[count++] = MoveCode.of(origin, jump, null, MoveCode.PAWN_JUMP);
    }

    final int sevenCapture = origin + direction * 7;
    if (BoardUtils.isValidTileCoordinate(sevenCapture) &&
            !((file == 7 && white) || (file == 0 && !white))) {
      count = addPawnCapture(board, alliance, origin, sevenCapture,
              origin + alliance.getOppositeDirection(), own, occupied, moves, count);
    }

    final int nineCapture = origin + direction * 9;
    if (BoardUtils.isValidTileCoordinate(nineCapture) &&
            !((file == 0 && white) || (file == 7 && !white))) {
      count = addPawnCapture(board, alliance, origin, nineCapture,
              origin - alliance.getOppositeDirection(), own, occupied, moves, count);
    }
    return count;
  }

  /**
   * Appends a pawn's diagonal capture onto the given square, or its en passant capture when that
   * square is empty and the en passant pawn stands on the given square beside it.
   *
   * @param board The board to generate on.
   * @param alliance The pawn's alliance.
   * @param origin The pawn's square.
   * @param target The square the pawn captures on.
   * @param enPassantSquare The square an en passant pawn must stand on for this capture.
   * @param own The squares of the moving side's pieces.
   * @param occupied The occupied squares.
   * @param moves The array to append to.
   * @param count The number of moves already in the array.
   * @return The number of moves in the array afterwards.
   */
  private static int addPawnCapture(final Board board, final Alliance alliance, final int origin,
                                    final int target, final int enPassantSquare, final long own,
                                    final long occupied, final int[] moves, int count) {
    final long bit = 1L << target;
    if ((occupied & bit) != 0L) {
      if ((own & bit) == 0L) {
        count = addPawnMove(alliance, origin, target, MoveCode.CAPTURE, moves, count);
      }
      return count;
    }
    final Pawn enPassantPawn = board.getEnPassantPawn();
    if (enPassantPawn != null && enPassantPawn.getPiecePosition() == enPassantSquare &&
            enPassantPawn.getPieceAllegiance() != alliance) {
      moves[count++] = MoveCode.of(origin, target, null, MoveCode.CAPTURE | MoveCode.EN_PASSANT);
    }
    return count;
  }

  /**
   * Appends a pawn move onto the given square, as the four promotions when the square is on the
   * pawn's last rank.
   *
   * @param alliance The pawn's alliance.
   * @param origin The pawn's square.
   * @param target The square the pawn moves to.
   * @param flags The flags of the move.
   * @param moves The array to append to.
   * @param count The number of moves already in the array.
   * @return The number of moves in the array afterwards.
   */
  private static int addPawnMove(final Alliance alliance, final int origin, final int target,
                                 final int flags, final int[] moves, int count) {
    if (alliance.isPawnPromotionSquare(target)) {
      for (final Piece.PieceType promotionType : PROMOTION_TYPES) {
        moves[count++] = MoveCode.of(origin, target, promotionType, flags);
      }
    } else {
      moves[count++] = MoveCode.of(origin, target, null, flags);
    }
    return count;
  }

  /**
   * Appends the given side's castling moves, king side first, under the Chess960 rules, of which
   * standard chess is a case: the king has not castled, has either castling flag set, has not moved
   * and is not in check, and for each side of the board the piece on that side's
   * {@link Board#castlingRookSquare castling rook square} is an unmoved rook, every square from
   * the leftmost to the rightmost of the king's and the rook's origins and destinations is empty
   * but for the king and that rook, and no square the king crosses or arrives on is attacked. The
   * king arrives on the g-file or the c-file, which may be the square it stands on. Whether the
   * king is attacked once the rook has moved is left to the legality test.
   *
   * @param board The board to generate on.
   * @param side The side whose castling moves are appended.
   * @param moves The array to append to.
   * @param count The number of moves already in the array.
   * @return The number of moves in the array afterwards.
   */
  private static int addCastles(final Board board, final Alliance side, final int[] moves,
                                int count) {
    final King king = board.getKing(side);
    if (king.isCastled() ||
            !(king.isKingSideCastleCapable() || king.isQueenSideCastleCapable())) {
      return count;
    }
    final Alliance opponent = side.isWhite() ? Alliance.BLACK : Alliance.WHITE;
    final int kingSquare = king.getPiecePosition();
    if (!king.isFirstMove() ||
            AttackDetector.isSquareAttacked(kingSquare, opponent, board)) {
      return count;
    }
    final int backRank = side.isWhite() ? WHITE_BACK_RANK : BLACK_BACK_RANK;
    for (int wing = 0; wing < 2; wing++) {
      final boolean kingSide = wing == 0;
      final int rookSquare = board.castlingRookSquare(side.isWhite(), kingSide);
      if (rookSquare < 0 || !isUnmovedRook(board.getPiece(rookSquare))) {
        continue;
      }
      final int kingTarget = backRank + (kingSide ? KING_SIDE_KING_FILE : QUEEN_SIDE_KING_FILE);
      final int rookTarget = backRank + (kingSide ? KING_SIDE_ROOK_FILE : QUEEN_SIDE_ROOK_FILE);
      final int low = Math.min(Math.min(kingSquare, kingTarget), Math.min(rookSquare, rookTarget));
      final int high = Math.max(Math.max(kingSquare, kingTarget), Math.max(rookSquare, rookTarget));
      final long span = (-1L >>> (63 - high)) & (-1L << low);
      if ((board.getOccupancy() & span & ~(1L << kingSquare) & ~(1L << rookSquare)) != 0) {
        continue;
      }
      if (crossesAttackedSquare(board, kingSquare, kingTarget, opponent)) {
        continue;
      }
      moves[count++] = MoveCode.of(kingSquare, kingTarget, null, MoveCode.CASTLE);
    }
    return count;
  }

  /**
   * Returns whether any square a castling king crosses or arrives on, from beside its square to
   * its destination, is attacked by the given side. A king that does not move crosses no square.
   *
   * @param board The board to test on.
   * @param kingSquare The square the king stands on.
   * @param kingTarget The square the king arrives on.
   * @param opponent The side whose attacks are tested.
   * @return {@code true} if one of those squares is attacked.
   */
  private static boolean crossesAttackedSquare(final Board board, final int kingSquare,
                                               final int kingTarget, final Alliance opponent) {
    final int step = kingTarget > kingSquare ? 1 : -1;
    for (int square = kingSquare; square != kingTarget; ) {
      square += step;
      if (AttackDetector.isSquareAttacked(square, opponent, board)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Returns whether the given piece is a rook, of either side, that has not moved.
   *
   * @param piece The piece on a rook's home square, or {@code null}.
   * @return {@code true} if the piece is an unmoved rook.
   */
  private static boolean isUnmovedRook(final Piece piece) {
    return piece != null && piece.isFirstMove() && piece.getPieceType() == Piece.PieceType.ROOK;
  }

  /**
   * Computes, for every square, the squares a stepping piece reaches with the given steps,
   * leaving out steps that leave the board.
   *
   * @param steps The rank and file steps, in generation order.
   * @return The squares reached, indexed by square, in generation order.
   */
  private static int[][] computeSteps(final int[][] steps) {
    final int[][] targets = new int[BoardUtils.NUM_TILES][];
    for (int square = 0; square < BoardUtils.NUM_TILES; square++) {
      final int[] reached = new int[steps.length];
      int count = 0;
      for (final int[] step : steps) {
        final int rank = square / 8 + step[0];
        final int file = square % 8 + step[1];
        if (rank >= 0 && rank < 8 && file >= 0 && file < 8) {
          reached[count++] = rank * 8 + file;
        }
      }
      targets[square] = Arrays.copyOf(reached, count);
    }
    return targets;
  }

  /**
   * Computes, for every square, the squares of each ray a sliding piece follows with the given
   * steps, each ray running outward to the edge of the board.
   *
   * @param steps The rank and file steps, in generation order.
   * @return The rays, indexed by square and then by step, each as one bit per square.
   */
  private static long[][] computeRays(final int[][] steps) {
    final long[][] rays = new long[BoardUtils.NUM_TILES][steps.length];
    for (int square = 0; square < BoardUtils.NUM_TILES; square++) {
      for (int index = 0; index < steps.length; index++) {
        int rank = square / 8 + steps[index][0];
        int file = square % 8 + steps[index][1];
        while (rank >= 0 && rank < 8 && file >= 0 && file < 8) {
          rays[square][index] |= 1L << (rank * 8 + file);
          rank += steps[index][0];
          file += steps[index][1];
        }
      }
    }
    return rays;
  }

  /**
   * Computes whether each of the given steps leads toward higher squares.
   *
   * @param steps The rank and file steps, in generation order.
   * @return Whether each step raises the square index, in the order of the steps.
   */
  private static boolean[] computeAscending(final int[][] steps) {
    final boolean[] ascending = new boolean[steps.length];
    for (int index = 0; index < steps.length; index++) {
      ascending[index] = steps[index][0] * 8 + steps[index][1] > 0;
    }
    return ascending;
  }
}
