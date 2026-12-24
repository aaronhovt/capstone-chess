package engine.board;

import engine.Alliance;
import engine.piece.Bishop;
import engine.piece.King;
import engine.piece.Knight;
import engine.piece.Pawn;
import engine.piece.Piece;
import engine.piece.Queen;
import engine.piece.Rook;

import java.util.HashMap;
import java.util.Map;

/**
 * Reads a position in Forsyth-Edwards Notation into a {@link Board}: piece placement, side to
 * move, castling rights, en passant target, halfmove clock and fullmove number. The two counters
 * may be left out, and then default to those of a game that has just started.
 * <p>
 * A board records castling rights and a pawn's right to advance two squares through whether the
 * pieces have moved, which the notation does not record. So the castling field decides whether
 * each king and rook has moved, a pawn is unmoved only on its home rank, a knight, bishop or queen
 * is unmoved only on a square it starts the game on, and a king with no castling right standing
 * where castling would put it is taken to have castled.
 * <p>
 * The castling field may name a right in the X-FEN or the Shredder-FEN form, upper case for White
 * and lower case for Black, which together cover standard chess and Chess960: K or k names the
 * outermost rook of that side on its back rank on the h-file side of its king, Q or q the outermost
 * on the a-file side, and a file letter, A to H or a to h, the rook of that side on that file of
 * its back rank. A right is held only by a king standing on its back rank and a rook a letter
 * names there; a rook is unmoved only when it holds a right, and a king only when it holds one.
 * Other characters, and letters that name no rook, are ignored.
 *
 * @author Aaron Ho
 */
public class FenParser {

  /** The Forsyth-Edwards Notation string describing the standard chess starting position. */
  public static final String STARTING_POSITION_FEN =
          "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";

  /**
   * The number of ranks described by the piece placement field of a Forsyth-Edwards Notation
   * string.
   */
  private static final int NUM_RANKS = 8;

  /** The number of files described by each rank of a Forsyth-Edwards Notation string. */
  private static final int NUM_FILES = 8;

  /**
   * The minimum number of whitespace separated fields a usable Forsyth-Edwards Notation string must
   * contain.
   */
  private static final int MINIMUM_FIELD_COUNT = 4;

  /** The index of the halfmove clock field within a Forsyth-Edwards Notation string. */
  private static final int HALF_MOVE_CLOCK_FIELD = 4;

  /** The index of the fullmove number field within a Forsyth-Edwards Notation string. */
  private static final int FULL_MOVE_NUMBER_FIELD = 5;

  /** The number of plies in one full move, used to convert a fullmove number into a ply count. */
  private static final int PLIES_PER_FULL_MOVE = 2;

  /** The board coordinate of the first square of the white back rank (a1). */
  private static final int WHITE_BACK_RANK_ORIGIN = 56;

  /** The board coordinate of the first square of the black back rank (a8). */
  private static final int BLACK_BACK_RANK_ORIGIN = 0;

  /** The file on which each side's queen side knight begins the game (b). */
  private static final int QUEEN_SIDE_KNIGHT_FILE = 1;

  /** The file on which each side's king side knight begins the game (g). */
  private static final int KING_SIDE_KNIGHT_FILE = 6;

  /** The file on which each side's queen side bishop begins the game (c). */
  private static final int QUEEN_SIDE_BISHOP_FILE = 2;

  /** The file on which each side's king side bishop begins the game (f). */
  private static final int KING_SIDE_BISHOP_FILE = 5;

  /** The file on which each side's queen begins the game (d). */
  private static final int QUEEN_FILE = 3;

  /** The file on which each side's king stands after castling king side (g). */
  private static final int KING_SIDE_CASTLED_KING_FILE = 6;

  /** The file on which each side's king stands after castling queen side (c). */
  private static final int QUEEN_SIDE_CASTLED_KING_FILE = 2;

  /**
   * Private constructor to prevent instantiation of this utility class.
   *
   * @throws RuntimeException Always thrown to prevent instantiation.
   */
  private FenParser() {
    throw new RuntimeException("Not instantiatable!");
  }

  /**
   * The halfmove clock and fullmove number fields are optional. When present, the halfmove clock
   * is carried into the board for the fifty-move rule and the fullmove number is converted into
   * a ply count, which is odd when Black is to move. When absent, the halfmove clock defaults to
   * zero and the fullmove number to one.
   *
   * @param fen The Forsyth-Edwards Notation string to parse.
   * @return The board described by the given notation string.
   * @throws IllegalArgumentException If the notation string is malformed, a side does not have
   *     exactly one king, or the side not to move is in check.
   */
  public static Board parse(final String fen) {
    final String[] fields = fen.trim().split("\\s+");
    if (fields.length < MINIMUM_FIELD_COUNT) {
      throw new IllegalArgumentException("A FEN string requires at least four fields, found " +
              fields.length + ": " + fen);
    }
    final Alliance nextMoveMaker = parseMoveMaker(fields[1]);
    final Piece[] squares = new Piece[BoardUtils.NUM_TILES];
    final Map<Integer, Pawn> placedPawns = new HashMap<>();
    parsePiecePlacement(fields[0], fields[2], squares, placedPawns);
    final Pawn enPassantPawn = "-".equals(fields[3]) ? null :
            resolveEnPassantPawn(fields[3], nextMoveMaker, placedPawns);
    int halfMoveClock = 0;
    int fullMoveNumber = 1;
    if (fields.length > HALF_MOVE_CLOCK_FIELD) {
      halfMoveClock = parseCounter(fields[HALF_MOVE_CLOCK_FIELD], 0, "halfmove clock");
    }
    if (fields.length > FULL_MOVE_NUMBER_FIELD) {
      fullMoveNumber = parseCounter(fields[FULL_MOVE_NUMBER_FIELD], 1, "fullmove number");
    }
    final int plyCount =
            ((fullMoveNumber - 1) * PLIES_PER_FULL_MOVE) + (nextMoveMaker.isWhite() ? 0 : 1);
    final Board board = Board.of(squares, nextMoveMaker, enPassantPawn, halfMoveClock, plyCount);
    if (board.currentPlayer().getOpponent().isInCheck()) {
      throw new IllegalArgumentException(board.currentPlayer().getOpponent() +
              " is in check, but it is " + nextMoveMaker + "'s turn to move: " + fen);
    }
    return board;
  }

  /**
   * Parses the piece placement field of a Forsyth-Edwards Notation string and adds every piece
   * it describes to the given array, once the whole field has been read and the castling field
   * has decided which rooks hold a right. Ranks are listed from the eighth rank to the first,
   * which matches the coordinate ordering used by the engine, where coordinate zero is a8.
   *
   * @param placement The piece placement field of the notation string.
   * @param castlingRights The castling rights field of the notation string.
   * @param squares The array, indexed by square, collecting the pieces described by the notation
   *                string.
   * @param placedPawns A map recording every placed pawn by coordinate for later en passant
   *     resolution.
   * @throws IllegalArgumentException If a rank is missing, overfull, or contains an unrecognised
   *     symbol, or a side does not have exactly one king.
   */
  private static void parsePiecePlacement(final String placement,
                                          final String castlingRights,
                                          final Piece[] squares,
                                          final Map<Integer, Pawn> placedPawns) {
    final String[] ranks = placement.split("/");
    if (ranks.length != NUM_RANKS) {
      throw new IllegalArgumentException(
              "A FEN piece placement field requires eight ranks, found " + ranks.length + ": " +
              placement);
    }
    final char[] symbols = new char[BoardUtils.NUM_TILES];
    for (int rank = 0; rank < NUM_RANKS; rank++) {
      int file = 0;
      for (final char symbol : ranks[rank].toCharArray()) {
        if (Character.isDigit(symbol)) {
          file += Character.getNumericValue(symbol);
          continue;
        }
        if (file >= NUM_FILES) {
          throw new IllegalArgumentException("Rank " + (NUM_RANKS - rank) +
                  " describes more than eight files: " + ranks[rank]);
        }
        symbols[(rank * NUM_FILES) + file] = symbol;
        file++;
      }
      if (file != NUM_FILES) {
        throw new IllegalArgumentException("Rank " + (NUM_RANKS - rank) +
                " describes " + file + " files rather than eight: " + ranks[rank]);
      }
    }
    final boolean[] castlingRooks = castlingRooksOf(symbols, castlingRights);
    for (int coordinate = 0; coordinate < BoardUtils.NUM_TILES; coordinate++) {
      if (symbols[coordinate] != 0) {
        placePiece(symbols[coordinate], coordinate, castlingRooks, squares, placedPawns);
      }
    }
    requireOneKing(symbols, Alliance.WHITE, placement);
    requireOneKing(symbols, Alliance.BLACK, placement);
  }

  /**
   * Checks that a side has exactly one king.
   *
   * @param symbols The placement symbol on each square, zero for an empty square.
   * @param alliance The side to check.
   * @param placement The piece placement field of the notation string, used in the error message.
   * @throws IllegalArgumentException If the side has no king or more than one.
   */
  private static void requireOneKing(final char[] symbols, final Alliance alliance,
                                     final String placement) {
    final char king = alliance.isWhite() ? 'K' : 'k';
    int kings = 0;
    for (final char symbol : symbols) {
      if (symbol == king) {
        kings++;
      }
    }
    if (kings != 1) {
      throw new IllegalArgumentException("A FEN string requires one king for each side, found " +
              kings + " for " + alliance + ": " + placement);
    }
  }

  /**
   * Returns which squares hold a rook the castling field gives a right to, as the class
   * description explains.
   *
   * @param symbols The placement symbol on each square, zero for an empty square.
   * @param castlingRights The castling rights field of the notation string.
   * @return For each square, whether it holds a rook with a castling right.
   */
  private static boolean[] castlingRooksOf(final char[] symbols, final String castlingRights) {
    final boolean[] castlingRooks = new boolean[BoardUtils.NUM_TILES];
    for (final char right : castlingRights.toCharArray()) {
      final boolean white = Character.isUpperCase(right);
      final int backRank = white ? WHITE_BACK_RANK_ORIGIN : BLACK_BACK_RANK_ORIGIN;
      final char rook = white ? 'R' : 'r';
      final int kingFile = fileOf(symbols, backRank, white ? 'K' : 'k');
      if (kingFile < 0) {
        continue;
      }
      final char letter = Character.toLowerCase(right);
      final int rookFile;
      if (letter == 'k') {
        rookFile = outermostRookFile(symbols, backRank, rook, kingFile, true);
      } else if (letter == 'q') {
        rookFile = outermostRookFile(symbols, backRank, rook, kingFile, false);
      } else if (letter >= 'a' && letter < 'a' + NUM_FILES) {
        rookFile = letter - 'a';
      } else {
        rookFile = -1;
      }
      if (rookFile >= 0 && symbols[backRank + rookFile] == rook) {
        castlingRooks[backRank + rookFile] = true;
      }
    }
    return castlingRooks;
  }

  /**
   * Returns the file of the first square of a back rank holding the given symbol.
   *
   * @param symbols The placement symbol on each square, zero for an empty square.
   * @param backRank The first square of the back rank.
   * @param symbol The symbol to find.
   * @return The file, or -1 if no square of the rank holds the symbol.
   */
  private static int fileOf(final char[] symbols, final int backRank, final char symbol) {
    for (int file = 0; file < NUM_FILES; file++) {
      if (symbols[backRank + file] == symbol) {
        return file;
      }
    }
    return -1;
  }

  /**
   * Returns the file of the outermost rook of the given symbol on a back rank on one side of the
   * king.
   *
   * @param symbols The placement symbol on each square, zero for an empty square.
   * @param backRank The first square of the back rank.
   * @param rook The rook's placement symbol.
   * @param kingFile The file of the king.
   * @param kingSide {@code true} for the h-file side of the king, {@code false} for the a-file
   *                 side.
   * @return The rook's file, or -1 if there is no such rook.
   */
  private static int outermostRookFile(final char[] symbols, final int backRank, final char rook,
                                       final int kingFile, final boolean kingSide) {
    final int step = kingSide ? -1 : 1;
    for (int file = kingSide ? NUM_FILES - 1 : 0; file != kingFile; file += step) {
      if (symbols[backRank + file] == rook) {
        return file;
      }
    }
    return -1;
  }

  /**
   * Creates the piece denoted by a single placement symbol and stores it in the given array.
   * Uppercase symbols denote white pieces and lowercase symbols denote black pieces. Rooks and
   * kings are created with the first move status implied by the castling rights, and pawns are
   * created with the first move status implied by the rank they stand on.
   *
   * @param symbol The placement symbol describing the piece.
   * @param coordinate The board coordinate the piece occupies.
   * @param castlingRooks For each square, whether it holds a rook with a castling right.
   * @param squares The array, indexed by square, collecting the pieces described by the notation
   *                string.
   * @param placedPawns A map recording every placed pawn by coordinate for later en passant
   *     resolution.
   * @throws IllegalArgumentException If the placement symbol does not denote a chess piece.
   */
  private static void placePiece(final char symbol,
                                 final int coordinate,
                                 final boolean[] castlingRooks,
                                 final Piece[] squares,
                                 final Map<Integer, Pawn> placedPawns) {
    final Alliance alliance = Character.isUpperCase(symbol) ? Alliance.WHITE : Alliance.BLACK;
    switch (Character.toLowerCase(symbol)) {
      case 'p' -> {
        final boolean isUnmoved = isOnPawnHomeRank(alliance, coordinate);
        final Pawn pawn = new Pawn(alliance, coordinate, isUnmoved, isUnmoved ? 0 : 1);
        placedPawns.put(coordinate, pawn);
        squares[coordinate] = pawn;
      } case 'n' -> {
        final boolean isUnmoved = isOnHomeSquare(alliance, coordinate, 'n');
        squares[coordinate] = new Knight(alliance, coordinate, isUnmoved, isUnmoved ? 0 : 1);
      } case 'b' -> {
        final boolean isUnmoved = isOnHomeSquare(alliance, coordinate, 'b');
        squares[coordinate] = new Bishop(alliance, coordinate, isUnmoved, isUnmoved ? 0 : 1);
      } case 'r' -> {
        final boolean retainsRight = castlingRooks[coordinate];
        squares[coordinate] = new Rook(alliance, coordinate, retainsRight, retainsRight ? 0 : 1);
      } case 'q' -> {
        final boolean isUnmoved = isOnHomeSquare(alliance, coordinate, 'q');
        squares[coordinate] = new Queen(alliance, coordinate, isUnmoved, isUnmoved ? 0 : 1);
      }       case 'k' -> {
        final boolean kingSide = hasCastlingRook(castlingRooks, alliance, coordinate, true);
        final boolean queenSide = hasCastlingRook(castlingRooks, alliance, coordinate, false);
        final boolean retainsRight = kingSide || queenSide;
        squares[coordinate] = new King(alliance, coordinate, retainsRight,
                !retainsRight && isOnCastledSquare(alliance, coordinate), kingSide, queenSide);
      } default -> throw new IllegalArgumentException(
              "Unrecognised piece symbol in FEN: " + symbol);
    }
  }

  /**
   * Returns whether a pawn of the given side standing on the given square is on its home rank.
   * A pawn anywhere else is created as having moved.
   *
   * @param alliance The side of the pawn being placed.
   * @param coordinate The board coordinate the pawn occupies.
   * @return {@code true} if the pawn stands on its home rank, {@code false} otherwise.
   */
  private static boolean isOnPawnHomeRank(final Alliance alliance, final int coordinate) {
    return BoardUtils.rowOf(coordinate) == (alliance.isWhite() ? 6 : 1);
  }

  /**
   * Returns whether a knight, bishop, or queen of the given side stands on a square it begins the
   * game on. A piece anywhere else is created as having moved.
   *
   * @param alliance The side of the piece being placed.
   * @param coordinate The board coordinate the piece occupies.
   * @param symbol The lowercase placement symbol describing the piece.
   * @return {@code true} if the piece stands on one of its starting squares, {@code false}
   *     otherwise.
   */
  private static boolean isOnHomeSquare(final Alliance alliance, final int coordinate,
                                        final char symbol) {
    final int file = coordinate -
            (alliance.isWhite() ? WHITE_BACK_RANK_ORIGIN : BLACK_BACK_RANK_ORIGIN);
    if (file < 0 || file >= NUM_FILES) {
      return false;
    }
    return switch (symbol) {
      case 'n' -> file == QUEEN_SIDE_KNIGHT_FILE || file == KING_SIDE_KNIGHT_FILE;
      case 'b' -> file == QUEEN_SIDE_BISHOP_FILE || file == KING_SIDE_BISHOP_FILE;
      case 'q' -> file == QUEEN_FILE;
      default -> false;
    };
  }

  /**
   * Returns whether a king of the given side stands on its own home rank on a square a castling
   * move would have placed it on. A king with neither castling right standing on such a square is
   * created as having castled.
   *
   * @param alliance The side of the king being placed.
   * @param coordinate The board coordinate the king occupies.
   * @return {@code true} if the king stands on a castled king square, {@code false} otherwise.
   */
  private static boolean isOnCastledSquare(final Alliance alliance, final int coordinate) {
    final int file = coordinate -
            (alliance.isWhite() ? WHITE_BACK_RANK_ORIGIN : BLACK_BACK_RANK_ORIGIN);
    return file == KING_SIDE_CASTLED_KING_FILE || file == QUEEN_SIDE_CASTLED_KING_FILE;
  }

  /**
   * Returns whether a king standing on its own back rank has a rook with a castling right on that
   * rank on one side of it. Castling rights are only given to rooks on their side's back rank, so
   * such a rook belongs to the king's side.
   *
   * @param castlingRooks For each square, whether it holds a rook with a castling right.
   * @param alliance The side of the king.
   * @param kingSquare The square the king stands on.
   * @param kingSide {@code true} for the h-file side of the king, {@code false} for the a-file
   *                 side.
   * @return {@code true} if there is such a rook.
   */
  private static boolean hasCastlingRook(final boolean[] castlingRooks, final Alliance alliance,
                                         final int kingSquare, final boolean kingSide) {
    final int rankStart = kingSquare - (kingSquare % NUM_FILES);
    if (rankStart != (alliance.isWhite() ? WHITE_BACK_RANK_ORIGIN : BLACK_BACK_RANK_ORIGIN)) {
      return false;
    }
    final int from = kingSide ? kingSquare + 1 : rankStart;
    final int to = kingSide ? rankStart + NUM_FILES : kingSquare;
    for (int square = from; square < to; square++) {
      if (castlingRooks[square]) {
        return true;
      }
    }
    return false;
  }

  /**
   * Returns the pawn that may be captured en passant, given the en passant target square, the
   * square the capturing pawn moves to. The pawn stands one rank beyond that square, away from the
   * side about to move. The pawn returned is the one placed on the board, which the board compares
   * by identity.
   *
   * @param targetSquare The en passant target square in algebraic notation.
   * @param nextMoveMaker The side about to move.
   * @param placedPawns A map of every placed pawn by coordinate.
   * @return The pawn that may be captured en passant.
   * @throws IllegalArgumentException If the target square is unrecognised or no pawn stands beside
   *     it.
   */
  private static Pawn resolveEnPassantPawn(final String targetSquare,
                                           final Alliance nextMoveMaker,
                                           final Map<Integer, Pawn> placedPawns) {
    final int targetCoordinate = BoardUtils.squareOf(targetSquare.toLowerCase());
    if (targetCoordinate == -1) {
      throw new IllegalArgumentException(
              "Unrecognised en passant target square in FEN: " + targetSquare);
    }
    final int pawnCoordinate = nextMoveMaker.isWhite() ? targetCoordinate + NUM_FILES
            : targetCoordinate - NUM_FILES;
    final Pawn enPassantPawn = placedPawns.get(pawnCoordinate);
    if (enPassantPawn == null) {
      throw new IllegalArgumentException("No pawn stands beyond the en passant target square " +
              targetSquare + " in FEN");
    }
    return enPassantPawn;
  }

  /**
   * Parses the side to move field of a Forsyth-Edwards Notation string.
   *
   * @param field The side to move field of the notation string.
   * @return The side about to move.
   * @throws IllegalArgumentException If the field does not denote a side to move.
   */
  private static Alliance parseMoveMaker(final String field) {
    return switch (field.toLowerCase()) {
      case "w" -> Alliance.WHITE;
      case "b" -> Alliance.BLACK;
      default -> throw new IllegalArgumentException("Unrecognised side to move in FEN: " + field);
    };
  }

  /**
   * Parses one of the two trailing counter fields of a Forsyth-Edwards Notation string.
   *
   * @param field The field to parse.
   * @param minimum The smallest value the field is permitted to hold.
   * @param fieldName The name of the field, used in the error message.
   * @return The value the field holds.
   * @throws IllegalArgumentException If the field is not a whole number or falls below the minimum.
   */
  private static int parseCounter(final String field, final int minimum, final String fieldName) {
    final int value;
    try {
      value = Integer.parseInt(field);
    } catch (final NumberFormatException exception) {
      throw new IllegalArgumentException("Unrecognised " + fieldName + " in FEN: " + field);
    }
    if (value < minimum) {
      throw new IllegalArgumentException("A FEN " + fieldName + " may not fall below " + minimum +
              ", found " + value);
    }
    return value;
  }
}
