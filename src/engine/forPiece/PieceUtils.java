package engine.forPiece;

import engine.Alliance;
import engine.forBoard.BoardUtils;

/**
 * The moved pieces that {@link Piece#moved} returns, built once when this class is loaded, so that
 * making a move creates no piece. There is one table for each piece type, indexed by side and
 * then by square, and the king table has a further index for whether the king has castled.
 * <p>
 * Every piece in the tables is marked as having moved. A pawn, knight, bishop, rook or queen has a
 * move count of 1, and a king has neither castling flag.
 *
 * @author dareTo81
 * @author Aaron Ho
 */
enum PieceUtils {

  /** The only instance. */
  Instance;

  /** The number of alliances, and so the number of rows in each table. */
  private static final int ALLIANCE_COUNT = 2;

  /** The moved queens, indexed by {@link #allianceIndex} and then by square. */
  private final Queen[][] ALL_POSSIBLE_QUEENS = PieceUtils.createAllPossibleMovedQueens();

  /** The moved rooks, indexed by {@link #allianceIndex} and then by square. */
  private final Rook[][] ALL_POSSIBLE_ROOKS = PieceUtils.createAllPossibleMovedRooks();

  /** The moved knights, indexed by {@link #allianceIndex} and then by square. */
  private final Knight[][] ALL_POSSIBLE_KNIGHTS = PieceUtils.createAllPossibleMovedKnights();

  /** The moved bishops, indexed by {@link #allianceIndex} and then by square. */
  private final Bishop[][] ALL_POSSIBLE_BISHOPS = PieceUtils.createAllPossibleMovedBishops();

  /** The moved pawns, indexed by {@link #allianceIndex} and then by square. */
  private final Pawn[][] ALL_POSSIBLE_PAWNS = PieceUtils.createAllPossibleMovedPawns();

  /**
   * The moved kings, indexed by {@link #allianceIndex}, then by one for a king that has castled
   * and zero otherwise, and then by square. None has a castling flag.
   */
  private final King[][][] ALL_POSSIBLE_KINGS = PieceUtils.createAllPossibleMovedKings();

  /**
   * Returns the moved pawn of the given side standing on the given square.
   *
   * @param alliance The side.
   * @param destinationCoordinate The square, 0 to 63.
   * @return The pawn, which is shared.
   */
  Pawn getMovedPawn(final Alliance alliance,
                    final int destinationCoordinate) {
    return ALL_POSSIBLE_PAWNS[allianceIndex(alliance)][destinationCoordinate];
  }

  /**
   * Returns the moved knight of the given side standing on the given square.
   *
   * @param alliance The side.
   * @param destinationCoordinate The square, 0 to 63.
   * @return The knight, which is shared.
   */
  Knight getMovedKnight(final Alliance alliance,
                        final int destinationCoordinate) {
    return ALL_POSSIBLE_KNIGHTS[allianceIndex(alliance)][destinationCoordinate];
  }

  /**
   * Returns the moved bishop of the given side standing on the given square.
   *
   * @param alliance The side.
   * @param destinationCoordinate The square, 0 to 63.
   * @return The bishop, which is shared.
   */
  Bishop getMovedBishop(final Alliance alliance,
                        final int destinationCoordinate) {
    return ALL_POSSIBLE_BISHOPS[allianceIndex(alliance)][destinationCoordinate];
  }

  /**
   * Returns the moved rook of the given side standing on the given square.
   *
   * @param alliance The side.
   * @param destinationCoordinate The square, 0 to 63.
   * @return The rook, which is shared.
   */
  Rook getMovedRook(final Alliance alliance,
                    final int destinationCoordinate) {
    return ALL_POSSIBLE_ROOKS[allianceIndex(alliance)][destinationCoordinate];
  }

  /**
   * Returns the moved queen of the given side standing on the given square.
   *
   * @param alliance The side.
   * @param destinationCoordinate The square, 0 to 63.
   * @return The queen, which is shared.
   */
  Queen getMovedQueen(final Alliance alliance,
                      final int destinationCoordinate) {
    return ALL_POSSIBLE_QUEENS[allianceIndex(alliance)][destinationCoordinate];
  }

  /**
   * Returns the moved king of the given side standing on the given square, which has castled
   * exactly when {@code castling} is {@code true} and has neither castling flag.
   *
   * @param alliance The side.
   * @param destinationCoordinate The square, 0 to 63.
   * @param castling Whether the move that reached the square castles.
   * @return The king, which is shared.
   */
  King getMovedKing(final Alliance alliance, final int destinationCoordinate,
                    final boolean castling) {
    return ALL_POSSIBLE_KINGS[allianceIndex(alliance)][castling ? 1 : 0][destinationCoordinate];
  }

  /**
   * Returns the first index of each table for the given side's pieces.
   *
   * @param alliance The side.
   * @return 0 for White, 1 for Black.
   */
  private static int allianceIndex(final Alliance alliance) {
    return alliance.isWhite() ? 0 : 1;
  }

  /**
   * Builds the table of moved pawns.
   *
   * @return The table, indexed by {@link #allianceIndex} and then by square.
   */
  private static Pawn[][] createAllPossibleMovedPawns() {
    final Pawn[][] pieces = new Pawn[ALLIANCE_COUNT][BoardUtils.NUM_TILES];
    for(final Alliance alliance : Alliance.values()) {
      for(int i = 0; i < BoardUtils.NUM_TILES; i++) {
        pieces[allianceIndex(alliance)][i] = new Pawn(alliance, i, false, 1);
      }
    }
    return pieces;
  }

  /**
   * Builds the table of moved knights.
   *
   * @return The table, indexed by {@link #allianceIndex} and then by square.
   */
  private static Knight[][] createAllPossibleMovedKnights() {
    final Knight[][] pieces = new Knight[ALLIANCE_COUNT][BoardUtils.NUM_TILES];
    for(final Alliance alliance : Alliance.values()) {
      for(int i = 0; i < BoardUtils.NUM_TILES; i++) {
        pieces[allianceIndex(alliance)][i] = new Knight(alliance, i, false, 1);
      }
    }
    return pieces;
  }

  /**
   * Builds the table of moved bishops.
   *
   * @return The table, indexed by {@link #allianceIndex} and then by square.
   */
  private static Bishop[][] createAllPossibleMovedBishops() {
    final Bishop[][] pieces = new Bishop[ALLIANCE_COUNT][BoardUtils.NUM_TILES];
    for(final Alliance alliance : Alliance.values()) {
      for(int i = 0; i < BoardUtils.NUM_TILES; i++) {
        pieces[allianceIndex(alliance)][i] = new Bishop(alliance, i, false, 1);
      }
    }
    return pieces;
  }

  /**
   * Builds the table of moved rooks.
   *
   * @return The table, indexed by {@link #allianceIndex} and then by square.
   */
  private static Rook[][] createAllPossibleMovedRooks() {
    final Rook[][] pieces = new Rook[ALLIANCE_COUNT][BoardUtils.NUM_TILES];
    for(final Alliance alliance : Alliance.values()) {
      for(int i = 0; i < BoardUtils.NUM_TILES; i++) {
        pieces[allianceIndex(alliance)][i] = new Rook(alliance, i, false, 1);
      }
    }
    return pieces;
  }

  /**
   * Builds the table of moved queens.
   *
   * @return The table, indexed by {@link #allianceIndex} and then by square.
   */
  private static Queen[][] createAllPossibleMovedQueens() {
    final Queen[][] pieces = new Queen[ALLIANCE_COUNT][BoardUtils.NUM_TILES];
    for(final Alliance alliance : Alliance.values()) {
      for(int i = 0; i < BoardUtils.NUM_TILES; i++) {
        pieces[allianceIndex(alliance)][i] = new Queen(alliance, i, false, 1);
      }
    }
    return pieces;
  }

  /**
   * Builds the table of moved kings.
   *
   * @return The table, indexed by {@link #allianceIndex}, then by one for a castled king and zero
   *     otherwise, and then by square.
   */
  private static King[][][] createAllPossibleMovedKings() {
    final King[][][] pieces = new King[ALLIANCE_COUNT][2][BoardUtils.NUM_TILES];
    for(final Alliance alliance : Alliance.values()) {
      for(int i = 0; i < BoardUtils.NUM_TILES; i++) {
        pieces[allianceIndex(alliance)][0][i] = new King(alliance, i, false, false, false, false);
        pieces[allianceIndex(alliance)][1][i] = new King(alliance, i, false, true, false, false);
      }
    }
    return pieces;
  }
}
