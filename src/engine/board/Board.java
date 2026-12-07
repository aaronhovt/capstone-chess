package engine.board;

import engine.Alliance;
import engine.network.Network;
import engine.piece.Bishop;
import engine.piece.King;
import engine.piece.Knight;
import engine.piece.Pawn;
import engine.piece.Piece;
import engine.piece.Queen;
import engine.piece.Rook;
import engine.player.BlackPlayer;
import engine.player.Player;
import engine.player.WhitePlayer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.List;


/**
 * A chess position: the piece on each square, with a bitboard for each piece type of each side,
 * the side to move, the en passant pawn, the halfmove clock, the ply count, the Zobrist hash, the
 * hashes of the positions reached before, and a {@link WhitePlayer} and a {@link BlackPlayer}.
 * <p>
 * A board is created through {@link #of}, {@link #createStandardBoard()} or {@link #copy()}, and
 * changes in place through {@link #makeMove(Move)}, {@link #makeMove(int)} and
 * {@link #makeNullMove()}, each reversed exactly by its unmake method. Moves and null moves must
 * be reversed in the opposite order to the one they were applied in. A board is not safe for use
 * by more than one thread.
 * <p>
 * Castling follows the Chess960 rules, of which standard chess is the case with the king on the
 * e-file and the rooks in the corners. When a board is built, each side's castling rook on each
 * side of the king is fixed as the outermost unmoved rook of that side on its back rank, provided
 * the king has not moved and stands on that rank, as {@link #castlingRookSquare} returns it.
 * <p>
 * The board also keeps the accumulators of the evaluation {@link Network}, one pair for each move
 * applied and not yet unmade. A move records what it changed, and the accumulators are brought
 * up to date from the pieces each move moved when {@link #evaluateNetwork()} or
 * {@link #getNetworkAccumulators()} reads them, except that a king move that changes its side's
 * {@link Network#kingKey} computes that side's accumulator again from every piece when the move
 * is made. A null move leaves them as they are.
 *
 * @author Aaron Ho
 * @author dareTo81
 */
public final class Board {

  /** The pieces on the board, indexed by square, with a {@code null} entry for an empty square. */
  private final Piece[] boardConfig;

  /**
   * The square of the rook of each castling right, fixed when the board is built, or -1 where
   * there is none, indexed as the Zobrist castling rights are: White king side, White queen side,
   * Black king side, Black queen side. A copy shares the array, which is never written.
   */
  private final int[] castlingRookSquares;

  /** The file a king castling on the king side arrives on (g). */
  private static final int KING_SIDE_CASTLE_FILE = 6;

  /**
   * The white pieces on the board in ascending square order, as of the last time
   * {@link #getWhitePieces()} rebuilt it. Rebuilt from whiteOccupancy when
   * {@link #whitePiecesStale} is set.
   */
  private final List<Piece> whitePieces = new ArrayList<>();

  /**
   * The black pieces on the board in ascending square order, as of the last time
   * {@link #getBlackPieces()} rebuilt it. Rebuilt from blackOccupancy when
   * {@link #blackPiecesStale} is set.
   */
  private final List<Piece> blackPieces = new ArrayList<>();

  /** Whether a white piece has been placed or removed since {@link #whitePieces} was rebuilt. */
  private boolean whitePiecesStale = true;

  /** Whether a black piece has been placed or removed since {@link #blackPieces} was rebuilt. */
  private boolean blackPiecesStale = true;

  /** The number of piece types, and so the number of bitboards each alliance holds. */
  private static final int PIECE_TYPE_COUNT = Piece.PieceType.values().length;

  /**
   * The squares holding each kind of piece, as one bit per square, indexed by
   * {@link #bitboardIndex}. Kept in step with {@link #boardConfig} by {@link #placePiece} and
   * {@link #removePiece}.
   */
  private final long[] pieceBitboards;

  /** The squares holding a white piece, kept as {@link #pieceBitboards} is. */
  private long whiteOccupancy;

  /** The squares holding a black piece, kept as {@link #pieceBitboards} is. */
  private long blackOccupancy;

  /**
   * The white king on the board, or {@code null} if white has no king. Recorded by
   * {@link #placePiece(Piece)}, so it is current whenever a make or unmake has finished.
   */
  private King whiteKing;

  /**
   * The black king on the board, or {@code null} if black has no king. Recorded by
   * {@link #placePiece(Piece)}, so it is current whenever a make or unmake has finished.
   */
  private King blackKing;

  /**
   * The player controlling the white pieces on the board, being the white player in the slot of
   * the current {@link #mutationDepth}.
   */
  private WhitePlayer whitePlayer;

  /**
   * The player controlling the black pieces on the board, being the black player in the slot of
   * the current {@link #mutationDepth}.
   */
  private BlackPlayer blackPlayer;

  /** The player whose turn it currently is to move. */
  public Player currentPlayer;

  /**
   * The pawn that has just advanced two squares, or {@code null} if the last move was not such
   * an advance.
   */
  private Pawn enPassantPawn;

  /**
   * The move applied through {@link #makeMove(Move)} that led to the current position, the null
   * move if there is none, or {@code null} if the last move was applied through
   * {@link #makeMove(int)}.
   */
  private Move transitionMove;

  /** The Zobrist hash of the current position. */
  private long zobristHash;

  /** The number of plies since the last pawn move or capture, tracked for the fifty-move rule. */
  private int halfMoveClock;

  /**
   * The undo records for null moves applied through {@link #makeNullMove()} but not yet unmade,
   * the most recent first.
   */
  private final Deque<NullMoveUndo> nullMoveUndoStack = new ArrayDeque<>();

  /** The initial number of slots in {@link #whitePlayerSlots} and {@link #blackPlayerSlots}. */
  private static final int PLAYER_SLOT_CAPACITY = 64;

  /**
   * The white player for each depth of mutation, indexed by {@link #mutationDepth}. Applying a
   * move or a null move moves to the slot above, reusing the player there through
   * {@link Player#reset()} or creating one if the slot is empty. Reversing it steps back to the
   * slot below, whose player still describes that position, including any legal move list it had
   * computed, since a mutation only ever writes the slot above. Grown by replacement when full.
   */
  private WhitePlayer[] whitePlayerSlots = new WhitePlayer[PLAYER_SLOT_CAPACITY];

  /**
   * The black player for each depth of mutation, indexed by {@link #mutationDepth}, kept in the
   * same way as {@link #whitePlayerSlots}.
   */
  private BlackPlayer[] blackPlayerSlots = new BlackPlayer[PLAYER_SLOT_CAPACITY];

  /** The number of moves and null moves applied to this board and not yet unmade. */
  private int mutationDepth;

  /**
   * The last move applied through {@link #makeMove(int)} and not yet reversed, as a
   * {@link MoveCode}, or {@link MoveCode#NONE} if there is none. It is the transition move while
   * {@link #transitionMove} is {@code null}.
   */
  private int transitionCode = MoveCode.NONE;

  /** The initial length of the arrays holding what each move applied as an int replaced. */
  private static final int UNDO_CAPACITY = 64;

  /**
   * The {@link #transitionCode} each move applied through {@link #makeMove(int)} replaced,
   * indexed by the {@link #mutationDepth} before the move. Grown by replacement when full,
   * together with the arrays below.
   */
  private int[] priorTransitionCodes = new int[UNDO_CAPACITY];

  /**
   * The moved piece, as it stood before the move, of each move applied through
   * {@link #makeMove(int)}, indexed by the {@link #mutationDepth} before the move.
   */
  private Piece[] priorMovedPieces = new Piece[UNDO_CAPACITY];

  /**
   * The piece captured by each move applied through {@link #makeMove(int)}, or {@code null},
   * indexed by the {@link #mutationDepth} before the move.
   */
  private Piece[] capturedPieces = new Piece[UNDO_CAPACITY];

  /**
   * The castling rook, as it stood before the move, of each castling move applied through
   * {@link #makeMove(int)}, indexed by the {@link #mutationDepth} before the move.
   */
  private Piece[] priorCastleRooks = new Piece[UNDO_CAPACITY];

  /**
   * The en passant pawn each move applied through {@link #makeMove(int)} replaced, indexed by the
   * {@link #mutationDepth} before the move.
   */
  private Pawn[] priorEnPassantPawns = new Pawn[UNDO_CAPACITY];

  /**
   * The Zobrist hash each move applied through {@link #makeMove(int)} replaced, indexed by the
   * {@link #mutationDepth} before the move.
   */
  private long[] priorHashes = new long[UNDO_CAPACITY];

  /**
   * The halfmove clock each move applied through {@link #makeMove(int)} replaced, indexed by the
   * {@link #mutationDepth} before the move.
   */
  private int[] priorHalfMoveClocks = new int[UNDO_CAPACITY];

  /**
   * The transition move each move applied through {@link #makeMove(int)} replaced, indexed by the
   * {@link #mutationDepth} before the move.
   */
  private Move[] priorTransitionMoves = new Move[UNDO_CAPACITY];

  /**
   * How many null moves applied through {@link #makeNullMove()} have not yet been unmade. While
   * this is greater than zero, {@link #makeMove(Move)} and {@link #unmakeMove()} leave
   * {@link #positionHistory} alone and {@link #repetitionCount()} reports one, so no position
   * below a null move is counted toward or scored as a repetition.
   */
  private int nullMoveDepth;

  /** The initial capacity of {@link #positionHistory}. */
  private static final int POSITION_HISTORY_CAPACITY = 256;

  /**
   * The Zobrist hash of every position reached along this board's make and unmake path, oldest
   * first, held in the first {@link #positionHistorySize} entries. Appended to by
   * {@link #makeMove(int)} and truncated by {@link #unmakeMove(int)}. Grown by replacement when
   * full.
   */
  private long[] positionHistory;

  /** The number of entries of {@link #positionHistory} in use. */
  private int positionHistorySize;

  /** The evaluation network whose accumulators the board keeps. */
  private static final Network NETWORK = Network.get();

  /** The size of one side's accumulator. */
  private static final int HIDDEN = NETWORK.hidden();

  /** The number of values in one accumulator pair: White's accumulator followed by Black's. */
  private static final int ACCUMULATOR_PAIR = 2 * HIDDEN;

  /**
   * The initial number of accumulators {@link #whiteAccumulators} and {@link #blackAccumulators}
   * each hold.
   */
  private static final int NETWORK_SLOT_CAPACITY = 8;

  /**
   * White's network accumulators, one for the position the board was built in and one for each
   * move applied since and not yet unmade, the current position's at index {@link #networkDepth}.
   * Only the slots up to {@link #networkComputedDepth} hold their position's values. Grown by
   * replacement when full, together with the arrays below.
   */
  private short[][] whiteAccumulators = new short[NETWORK_SLOT_CAPACITY][HIDDEN];

  /** Black's network accumulators, indexed as {@link #whiteAccumulators} is. */
  private short[][] blackAccumulators = new short[NETWORK_SLOT_CAPACITY][HIDDEN];

  /**
   * The packed move that leads to the position of each accumulator slot, indexed as
   * {@link #whiteAccumulators} is. Slot 0 has none.
   */
  private int[] networkMoves = new int[NETWORK_SLOT_CAPACITY];

  /** The moved piece, as it stood before the move, of each move in {@link #networkMoves}. */
  private Piece[] networkMovedPieces = new Piece[NETWORK_SLOT_CAPACITY];

  /** The piece captured by each move in {@link #networkMoves}, or {@code null}. */
  private Piece[] networkCapturedPieces = new Piece[NETWORK_SLOT_CAPACITY];

  /**
   * White's king key in the position of each accumulator slot, indexed as
   * {@link #whiteAccumulators} is.
   */
  private int[] whiteKingKeys = new int[NETWORK_SLOT_CAPACITY];

  /**
   * Black's king key in the position of each accumulator slot, indexed as
   * {@link #whiteAccumulators} is.
   */
  private int[] blackKingKeys = new int[NETWORK_SLOT_CAPACITY];

  /**
   * Whether the move of each slot in {@link #networkMoves} changed its side's king key, so that
   * the slot's accumulator of that side was computed from every piece when the move was made and
   * is not updated from the slot below.
   */
  private boolean[] networkKingRefreshed = new boolean[NETWORK_SLOT_CAPACITY];

  /** The number of moves applied to this board and not yet unmade, not counting null moves. */
  private int networkDepth;

  /**
   * The highest accumulator slot up to which every slot holds the accumulators of its position,
   * never greater than {@link #networkDepth}.
   */
  private int networkComputedDepth;

  /** The piece types of the back rank in the starting position, from the a-file to the h-file. */
  private static final Piece.PieceType[] BACK_RANK = {
          Piece.PieceType.ROOK, Piece.PieceType.KNIGHT, Piece.PieceType.BISHOP,
          Piece.PieceType.QUEEN, Piece.PieceType.KING, Piece.PieceType.BISHOP,
          Piece.PieceType.KNIGHT, Piece.PieceType.ROOK };

  /**
   * The board of the starting position, which {@link #createStandardBoard()} copies. It must be
   * declared after {@link #BACK_RANK}, which its initializer reads.
   */
  private static final Board STANDARD_BOARD = createStandardBoardImpl();

  /**
   * Creates a board holding the given pieces, with the given side to move, en passant pawn and
   * move counters, and computes its Zobrist hash and network accumulators.
   *
   * @param squares The pieces indexed by square, {@code null} for an empty square.
   * @param sideToMove The side to move.
   * @param enPassantPawn The pawn that may be captured en passant, or {@code null}.
   * @param halfMoveClock The number of plies since the last pawn move or capture.
   * @param plyCount The number of plies already played.
   */
  private Board(final Piece[] squares, final Alliance sideToMove, final Pawn enPassantPawn,
                final int halfMoveClock, final int plyCount) {
    this.boardConfig = squares.clone();
    this.pieceBitboards = new long[2 * PIECE_TYPE_COUNT];
    for (final Piece piece : this.boardConfig) {
      if (piece != null) {
        setBit(piece);
      }
    }
    establishKings();
    this.castlingRookSquares = new int[] {
            outermostUnmovedRook(this.whiteKing, true),
            outermostUnmovedRook(this.whiteKing, false),
            outermostUnmovedRook(this.blackKing, true),
            outermostUnmovedRook(this.blackKing, false)};
    this.enPassantPawn = enPassantPawn;
    refreshPlayers(sideToMove);
    this.transitionMove = Move.nullMove();
    this.zobristHash = ZobristHashing.calculateBoardHash(this);
    this.halfMoveClock = halfMoveClock;
    this.plyCount = plyCount;
    this.positionHistory = new long[POSITION_HISTORY_CAPACITY];
    this.positionHistory[0] = this.zobristHash;
    this.positionHistorySize = 1;
    startNetworkAccumulators();
  }

  /**
   * Returns a board holding the given pieces, with the given side to move, en passant pawn and
   * move counters. Each piece must stand at the square it is indexed by. The array is copied. The
   * board's position history holds only this position.
   *
   * @param squares The pieces indexed by square, {@code null} for an empty square, of length
   *                {@link BoardUtils#NUM_TILES}.
   * @param sideToMove The side to move.
   * @param enPassantPawn The pawn that may be captured en passant, or {@code null}.
   * @param halfMoveClock The number of plies since the last pawn move or capture.
   * @param plyCount The number of plies already played.
   * @return The board.
   * @throws RuntimeException If either side has no king among the pieces.
   */
  public static Board of(final Piece[] squares, final Alliance sideToMove,
                         final Pawn enPassantPawn, final int halfMoveClock, final int plyCount) {
    return new Board(squares, sideToMove, enPassantPawn, halfMoveClock, plyCount);
  }

  /**
   * Creates a board in the same position as the given board, as {@link #copy()} describes. The
   * two boards share their pieces, which are immutable, and nothing else.
   *
   * @param source The board to copy.
   */
  private Board(final Board source) {
    this.boardConfig = source.boardConfig.clone();
    this.castlingRookSquares = source.castlingRookSquares;
    this.pieceBitboards = source.pieceBitboards.clone();
    this.whiteOccupancy = source.whiteOccupancy;
    this.blackOccupancy = source.blackOccupancy;
    this.whiteKing = source.whiteKing;
    this.blackKing = source.blackKing;
    this.enPassantPawn = source.enPassantPawn;
    this.transitionMove = source.transitionMove;
    this.transitionCode = source.transitionCode;
    this.zobristHash = source.zobristHash;
    this.halfMoveClock = source.halfMoveClock;
    this.plyCount = source.plyCount;
    this.positionHistory = source.positionHistory.clone();
    this.positionHistorySize = source.positionHistorySize;
    refreshPlayers(source.currentPlayer.getAlliance());
    startNetworkAccumulators();
  }

  /**
   * Returns the square of the outermost rook of the given king's side that stands unmoved on that
   * side's back rank on the given side of the king, read from this board's pieces.
   *
   * @param king The king, or {@code null}.
   * @param kingSide {@code true} for the side of the h-file, {@code false} for that of the a-file.
   * @return The rook's square, or -1 if there is no such rook, or the king is missing, has moved,
   *         or does not stand on its back rank.
   */
  private int outermostUnmovedRook(final King king, final boolean kingSide) {
    if (king == null || !king.isFirstMove()) {
      return -1;
    }
    final Alliance side = king.getPieceAllegiance();
    final int kingSquare = king.getPiecePosition();
    final int backRank = side.isWhite() ? BoardUtils.NUM_TILES - BoardUtils.NUM_TILES_PER_ROW : 0;
    if (kingSquare < backRank || kingSquare >= backRank + BoardUtils.NUM_TILES_PER_ROW) {
      return -1;
    }
    final int step = kingSide ? -1 : 1;
    for (int square = kingSide ? backRank + BoardUtils.NUM_TILES_PER_ROW - 1 : backRank;
         square != kingSquare; square += step) {
      final Piece piece = this.boardConfig[square];
      if (piece != null && piece.getPieceType() == Piece.PieceType.ROOK &&
              piece.getPieceAllegiance() == side && piece.isFirstMove()) {
        return square;
      }
    }
    return -1;
  }

  /**
   * Returns the square of the rook a castling right belongs to, as fixed when the board was built.
   * The right is held only while that rook and its king have not moved, as
   * {@link ZobristHashing#canCastle} reports.
   *
   * @param white {@code true} for White's right, {@code false} for Black's.
   * @param kingSide {@code true} for the king side right, {@code false} for the queen side right.
   * @return The rook's square, or -1 if the board was built without that right.
   */
  public int castlingRookSquare(final boolean white, final boolean kingSide) {
    return this.castlingRookSquares[(white ? 0 : 2) + (kingSide ? 0 : 1)];
  }

  /**
   * Returns an independent board in the same position as this one, with the same position
   * history, so that repetitions of positions reached before the copy are still found. The copy
   * has no move to unmake. A {@link Move} created on this board may be applied to the copy while
   * it stands in the same position.
   *
   * @return A copy of this board.
   */
  public Board copy() {
    return new Board(this);
  }

  /**
   * Returns the board as eight lines of eight symbols from a8 to h1, each followed by a space:
   * the piece letter, uppercase for white and lowercase for black, or a dash for an empty square.
   *
   * @return A string representation of the board.
   */
  @Override
  public String toString() {
    final StringBuilder text = new StringBuilder();
    for (int row = 0; row < BoardUtils.NUM_TILES_PER_ROW; row++) {
      for (int file = 0; file < BoardUtils.NUM_TILES_PER_ROW; file++) {
        final Piece piece = this.boardConfig[row * BoardUtils.NUM_TILES_PER_ROW + file];
        final char letter = piece == null ? '-' : piece.getPieceType().toString().charAt(0);
        text.append(piece != null && piece.getPieceAllegiance().isBlack() ?
                Character.toLowerCase(letter) : letter).append(' ');
      }
      text.append('\n');
    }
    return text.toString();
  }

  /**
   * Returns the black pieces currently on the board, in ascending square order. The returned
   * collection belongs to this board and changes when the board does, so it must not be modified
   * and must not be iterated across a change to the board.
   *
   * @return A collection of black pieces.
   */
  public Collection<Piece> getBlackPieces() {
    if (this.blackPiecesStale) {
      rebuildPieces(this.blackPieces, this.blackOccupancy);
      this.blackPiecesStale = false;
    }
    return this.blackPieces;
  }

  /**
   * Returns the white pieces currently on the board, in ascending square order. The returned
   * collection belongs to this board and changes when the board does, so it must not be modified
   * and must not be iterated across a change to the board.
   *
   * @return A collection of white pieces.
   */
  public Collection<Piece> getWhitePieces() {
    if (this.whitePiecesStale) {
      rebuildPieces(this.whitePieces, this.whiteOccupancy);
      this.whitePiecesStale = false;
    }
    return this.whitePieces;
  }

  /**
   * Returns a new list of the pieces on the board: White's in ascending square order, then
   * Black's.
   *
   * @return The pieces.
   */
  public Collection<Piece> getAllPieces() {
    final List<Piece> allPieces = new ArrayList<>();
    allPieces.addAll(getWhitePieces());
    allPieces.addAll(getBlackPieces());
    return allPieces;
  }

  /**
   * Refills the given list with the pieces on the given squares, in ascending square order.
   *
   * @param pieces The list to refill.
   * @param occupancy The squares whose pieces to list, as one bit per square.
   */
  private void rebuildPieces(final List<Piece> pieces, final long occupancy) {
    pieces.clear();
    for (long remaining = occupancy; remaining != 0L; remaining &= remaining - 1) {
      pieces.add(this.boardConfig[Long.numberOfTrailingZeros(remaining)]);
    }
  }

  /**
   * Returns a new list of the pseudo-legal moves of both sides in the current position, White's
   * and then Black's, each as {@link Player#getPseudoLegalMoves()} returns them.
   * {@link #isLegal(Move)} tests whether a move of the side to move is legal.
   *
   * @return The moves.
   */
  public Collection<Move> getAllPseudoLegalMoves() {
    final List<Move> allMoves = new ArrayList<>();
    allMoves.addAll(this.whitePlayer.getPseudoLegalMoves());
    allMoves.addAll(this.blackPlayer.getPseudoLegalMoves());
    return allMoves;
  }

  /**
   * Returns how many times the current position has been reached along this board's make and
   * unmake path, counting the present occurrence. Returns one while a null move applied through
   * {@link #makeNullMove()} is still in effect. Only the positions reached since the last pawn
   * move or capture, as given by the halfmove clock, are compared.
   *
   * @return The number of occurrences of the current position.
   */
  public int repetitionCount() {
    if (this.nullMoveDepth > 0) {
      return 1;
    }
    final int oldest = Math.max(0, this.positionHistorySize - 1 - this.halfMoveClock);
    int count = 0;
    for (int index = this.positionHistorySize - 1; index >= oldest; index--) {
      if (this.positionHistory[index] == this.zobristHash) {
        count++;
      }
    }
    return Math.max(count, 1);
  }

  /**
   * Returns whether the current position has occurred three or more times, as
   * {@link #repetitionCount()} counts. Positions are compared by Zobrist hash, which tells a
   * position after a two-square pawn advance apart from the same position reached otherwise, even
   * when no en passant capture is possible.
   *
   * @return {@code true} if the position has been repeated threefold.
   */
  public boolean isThreefoldRepetition() {
    return repetitionCount() >= 3;
  }

  /**
   * Returns whether one hundred plies, meaning fifty full moves, have passed with no pawn move
   * and no capture.
   *
   * @return {@code true} if the fifty-move rule applies.
   */
  public boolean isFiftyMoveRule() {
    return this.halfMoveClock >= 100;
  }

  /**
   * Returns whether the material left on the board makes checkmate impossible for both sides:
   * no pawn, rook or queen remains, and the minor pieces are either bishops all standing on
   * squares of one colour, or a single knight. Two knights are not included, since a mate with
   * them can still be reached.
   *
   * @return {@code true} if neither side can deliver checkmate.
   */
  public boolean isInsufficientMaterial() {
    int knightCount = 0;
    int bishopCount = 0;
    int bishopSquareColors = 0;
    for (final Piece piece : getAllPieces()) {
      switch (piece.getPieceType()) {
        case PAWN, ROOK, QUEEN -> {
          return false;
        }
        case KNIGHT -> knightCount++;
        case BISHOP -> {
          bishopCount++;
          final int position = piece.getPiecePosition();
          bishopSquareColors |= 1 << (((position / 8) + (position % 8)) % 2);
        }
        default -> { }
      }
    }
    if (knightCount == 0) {
      return bishopSquareColors != 3;
    }
    return knightCount == 1 && bishopCount == 0;
  }

  /**
   * Returns the player of White in the current position.
   *
   * @return The white player.
   */
  public WhitePlayer whitePlayer() {
    return this.whitePlayer;
  }

  /**
   * Returns the player of Black in the current position.
   *
   * @return The black player.
   */
  public BlackPlayer blackPlayer() {
    return this.blackPlayer;
  }

  /**
   * Returns the player of the side to move in the current position.
   *
   * @return The player.
   */
  public Player currentPlayer() {
    return this.currentPlayer;
  }

  /**
   * Returns the piece on the given square.
   *
   * @param coordinate The square, 0 to 63.
   * @return The piece, or {@code null} if the square is empty.
   * @throws ArrayIndexOutOfBoundsException If the coordinate lies outside 0 to 63.
   */
  public Piece getPiece(final int coordinate) {
    return this.boardConfig[coordinate];
  }

  /**
   * Returns the squares holding the given side's pieces of the given type. Bit n stands for
   * square n, the numbering {@link #getPiece(int)} uses.
   *
   * @param alliance The side of the pieces.
   * @param pieceType The type of the pieces.
   * @return The squares holding those pieces, as one bit per square.
   */
  public long getPieces(final Alliance alliance, final Piece.PieceType pieceType) {
    return this.pieceBitboards[bitboardIndex(alliance, pieceType)];
  }

  /**
   * Returns the squares holding any of the given side's pieces. Bit n stands for square n.
   *
   * @param alliance The side of the pieces.
   * @return The squares holding that side's pieces, as one bit per square.
   */
  public long getOccupancy(final Alliance alliance) {
    return alliance.isWhite() ? this.whiteOccupancy : this.blackOccupancy;
  }

  /**
   * Returns the squares holding any piece. Bit n stands for square n.
   *
   * @return The occupied squares, as one bit per square.
   */
  public long getOccupancy() {
    return this.whiteOccupancy | this.blackOccupancy;
  }

  /**
   * Returns the given side's king.
   *
   * @param alliance The side.
   * @return The king, or {@code null} if that side has no king on the board.
   */
  public King getKing(final Alliance alliance) {
    return alliance.isWhite() ? this.whiteKing : this.blackKing;
  }

  /**
   * Returns the pawn that has just advanced two squares. It is set after every such advance,
   * whether or not a capture en passant is possible.
   *
   * @return The pawn, or {@code null} if the last move was not a two-square pawn advance.
   */
  public Pawn getEnPassantPawn() {
    return this.enPassantPawn;
  }

  /**
   * Returns the move that led to the current position, if it was applied through
   * {@link #makeMove(Move)}. {@link #getTransitionCode()} returns it however it was applied.
   *
   * @return The move, the null move if there is none or it was a null move, or {@code null} if
   *         the move was applied through {@link #makeMove(int)}.
   */
  public Move getTransitionMove() {
    return this.transitionMove;
  }

  /**
   * Returns the move that led to the current position as a {@link MoveCode}, however it was
   * applied.
   *
   * @return The packed transition move, or {@link MoveCode#NONE} if it was the null move or no
   *         move has been applied.
   */
  public int getTransitionCode() {
    return this.transitionMove != null ? MoveCode.of(this.transitionMove) : this.transitionCode;
  }

  /**
   * Returns the Zobrist hash of the current position, as {@link ZobristHashing} describes it.
   *
   * @return The hash.
   */
  public long getZobristHash() {
    return this.zobristHash;
  }

  /**
   * Returns the number of plies played since the last pawn move or capture. A null move counts as
   * a ply.
   *
   * @return The current halfmove clock.
   */
  public int getHalfMoveClock() {
    return this.halfMoveClock;
  }

  /**
   * Returns the ply count the board was built with plus the moves made since and not unmade. A
   * null move does not count.
   *
   * @return The current ply count.
   */
  public int getPlyCount() {
    return this.plyCount;
  }

  /**
   * Returns the low 32 bits of the Zobrist hash. {@code Board} does not override
   * {@code equals}, so two boards are equal only if they are the same object.
   *
   * @return The hash code.
   */
  @Override
  public int hashCode() {
    return (int) this.zobristHash;
  }

  /**
   * The ply count, as {@link #getPlyCount()} returns it.
   */
  private int plyCount;

  /**
   * Applies the given move to this board in place, as {@link #makeMove(int)} applies its packed
   * form, and records the move as the transition move. The players of the position before the
   * move are kept for {@link #unmakeMove()} to restore, but any player obtained after the move
   * describes a later position once that move is unmade and another is made.
   *
   * @param move A move of the side to move in this board's current position.
   */
  public void makeMove(final Move move) {
    makeMove(MoveCode.of(move));
    this.transitionMove = move;
  }

  /**
   * Reverses the most recent move, restoring this board's pieces, state, and players to exactly
   * what they were beforehand. The move may have been applied through {@link #makeMove(Move)} or
   * {@link #makeMove(int)}.
   *
   * @throws IllegalStateException If no move is applied, or a null move was applied after the
   *                               most recent move and is still applied.
   */
  public void unmakeMove() {
    final int move = getTransitionCode();
    if (this.mutationDepth == 0 || move == MoveCode.NONE) {
      throw new IllegalStateException("No move to unmake.");
    }
    unmakeMove(move);
  }

  /**
   * Passes the turn to the opponent without moving a piece, for the search. The side to move
   * changes, the en passant pawn is cleared, the halfmove clock advances, the transition move
   * becomes the null move, and the players are refreshed; {@link #unmakeNullMove()} reverses it.
   * The ply count and the network accumulators are unchanged.
   * <p>
   * The position history is not changed. While a null move is applied, positions reached by moves
   * made after it are not recorded, and {@link #repetitionCount()} returns one.
   */
  public void makeNullMove() {
    final NullMoveUndo undo = new NullMoveUndo(this.enPassantPawn, this.zobristHash,
            this.halfMoveClock, this.transitionMove, this.currentPlayer.getAlliance());
    final Alliance nextMover = this.currentPlayer.getOpponent().getAlliance();

    long hash = ZobristHashing.updateHashSideToMove(this.zobristHash);
    if (this.enPassantPawn != null) {
      hash = ZobristHashing.updateHashEnPassant(hash, this.enPassantPawn.getPiecePosition() % 8);
    }

    this.zobristHash = hash;
    this.enPassantPawn = null;
    this.halfMoveClock = this.halfMoveClock + 1;
    this.transitionMove = Move.nullMove();
    this.mutationDepth++;
    refreshPlayers(nextMover);
    this.nullMoveUndoStack.push(undo);
    this.nullMoveDepth++;
  }

  /**
   * Reverses the most recent null move applied through {@link #makeNullMove()}, restoring this
   * board to exactly what it was beforehand. Every move made after that null move must have been
   * unmade.
   *
   * @throws IllegalStateException If no null move is applied.
   */
  public void unmakeNullMove() {
    if (this.nullMoveUndoStack.isEmpty()) {
      throw new IllegalStateException("No null move on the undo stack to unmake.");
    }
    final NullMoveUndo undo = this.nullMoveUndoStack.pop();
    this.enPassantPawn = undo.priorEnPassantPawn();
    this.zobristHash = undo.priorZobristHash();
    this.halfMoveClock = undo.priorHalfMoveClock();
    this.transitionMove = undo.priorTransitionMove();
    this.mutationDepth--;
    restorePlayers(undo.priorMoveMaker());
    this.nullMoveDepth--;
  }

  /**
   * Returns whether the given move is legal for the side to move, meaning it does not leave that
   * side's own king attacked, as {@link #isLegal(int)} answers for its packed form.
   *
   * @param move A move of the side to move in this board's current position.
   * @return {@code true} if the move leaves the moving side's king unattacked, {@code false}
   *     otherwise.
   */
  public boolean isLegal(final Move move) {
    return isLegal(MoveCode.of(move));
  }

  /**
   * Applies the given packed move to this board in place: relocates the pieces and updates the
   * bitboards, Zobrist hash, en passant pawn, halfmove clock, players, repetition history, ply
   * count, and records it for the network accumulators. The move is reversed by
   * {@link #unmakeMove(int)}, and moves and null moves applied by any of the board's methods must
   * be reversed in the opposite order to the one they were applied in. After this move
   * {@link #getTransitionMove()} returns {@code null} and {@link #getTransitionCode()} returns the
   * move.
   *
   * @param move A move {@link MoveGenerator} generates for the side to move in this position.
   */
  public void makeMove(final int move) {
    final int depth = this.mutationDepth;
    ensureUndoCapacity();
    final int origin = MoveCode.origin(move);
    final int destination = MoveCode.destination(move);
    final Piece moved = this.boardConfig[origin];
    final Alliance mover = moved.getPieceAllegiance();
    final long hash = hashAfter(move, moved);

    this.priorTransitionCodes[depth] = this.transitionCode;
    this.priorTransitionMoves[depth] = this.transitionMove;
    this.priorEnPassantPawns[depth] = this.enPassantPawn;
    this.priorHashes[depth] = this.zobristHash;
    this.priorHalfMoveClocks[depth] = this.halfMoveClock;
    this.priorMovedPieces[depth] = moved;
    if (MoveCode.isCastle(move)) {
      this.priorCastleRooks[depth] = this.boardConfig[castleRookOrigin(destination)];
      this.capturedPieces[depth] = null;
      this.halfMoveClock++;
    } else {
      this.priorCastleRooks[depth] = null;
      this.capturedPieces[depth] = this.boardConfig[captureSquare(move)];
      this.halfMoveClock = moved.getPieceType() == Piece.PieceType.PAWN ||
              this.capturedPieces[depth] != null ? 0 : this.halfMoveClock + 1;
    }
    recordNetworkMove(move, moved, this.capturedPieces[depth]);
    movePieces(move, moved, this.capturedPieces[depth]);
    if (this.networkKingRefreshed[this.networkDepth]) {
      refreshKingMoverAccumulator(mover.isWhite());
    }

    this.enPassantPawn = MoveCode.isPawnJump(move) ? (Pawn) this.boardConfig[destination] : null;
    this.zobristHash = hash;
    this.transitionMove = null;
    this.transitionCode = move;
    this.mutationDepth++;
    refreshPlayers(mover.isWhite() ? Alliance.BLACK : Alliance.WHITE);
    if (this.nullMoveDepth == 0) {
      if (this.positionHistorySize == this.positionHistory.length) {
        this.positionHistory = Arrays.copyOf(this.positionHistory, this.positionHistory.length * 2);
      }
      this.positionHistory[this.positionHistorySize++] = this.zobristHash;
    }
    this.plyCount++;
  }

  /**
   * Reverses the given packed move, which must be the move most recently applied through
   * {@link #makeMove(int)} and not yet reversed, with no later mutation still applied, restoring
   * this board's pieces, state, and players to exactly what they were beforehand.
   *
   * @param move The move to reverse.
   */
  public void unmakeMove(final int move) {
    if (this.nullMoveDepth == 0) {
      this.positionHistorySize--;
    }
    this.mutationDepth--;
    this.networkDepth--;
    if (this.networkComputedDepth > this.networkDepth) {
      this.networkComputedDepth = this.networkDepth;
    }
    final int depth = this.mutationDepth;
    final Piece moved = this.priorMovedPieces[depth];
    restorePieces(move, moved, this.capturedPieces[depth], this.priorCastleRooks[depth]);
    this.zobristHash = this.priorHashes[depth];
    this.enPassantPawn = this.priorEnPassantPawns[depth];
    this.halfMoveClock = this.priorHalfMoveClocks[depth];
    this.transitionMove = this.priorTransitionMoves[depth];
    this.transitionCode = this.priorTransitionCodes[depth];
    restorePlayers(moved.getPieceAllegiance());
    this.plyCount--;
  }

  /**
   * Returns whether the given packed move is legal for the side to move, meaning it does not
   * leave that side's own king attacked. Only the pieces are moved to answer, and they are
   * restored before this method returns, so the players and their cached move lists are left as
   * they were.
   *
   * @param move A move {@link MoveGenerator} generates for the side to move in this position.
   * @return {@code true} if the move leaves the moving side's king unattacked, {@code false}
   *     otherwise.
   */
  public boolean isLegal(final int move) {
    final int origin = MoveCode.origin(move);
    final int destination = MoveCode.destination(move);
    final Piece moved = this.boardConfig[origin];
    final Alliance opponentAlliance = this.currentPlayer.getOpponent().getAlliance();
    final int kingSquare = moved.getPieceType() == Piece.PieceType.KING ?
            destination : this.currentPlayer.getPlayerKing().getPiecePosition();
    final Piece captured = MoveCode.isCastle(move) ? null : this.boardConfig[captureSquare(move)];
    final Piece castleRook = MoveCode.isCastle(move) ?
            this.boardConfig[castleRookOrigin(destination)] : null;
    movePieces(move, moved, captured);
    try {
      return !AttackDetector.isSquareAttacked(kingSquare, opponentAlliance, this);
    } finally {
      restorePieces(move, moved, captured, castleRook);
    }
  }

  /**
   * Moves the pieces for the given packed move: removes the moved piece and any captured piece,
   * places the moved piece, or the promotion piece, on its destination, and moves the rook of a
   * castling move. A castling move lifts both king and rook before placing either, so the two may
   * land on each other's squares or stay where they stand.
   *
   * @param move The move.
   * @param moved The piece on the move's origin square.
   * @param captured The piece the move captures, or {@code null}.
   */
  private void movePieces(final int move, final Piece moved, final Piece captured) {
    final int origin = MoveCode.origin(move);
    final int destination = MoveCode.destination(move);
    final Alliance mover = moved.getPieceAllegiance();
    removePiece(origin);
    if (MoveCode.isCastle(move)) {
      removePiece(castleRookOrigin(destination));
      placePiece(Piece.moved(Piece.PieceType.KING, mover, destination, true));
      placePiece(Piece.moved(Piece.PieceType.ROOK, mover, castleRookDestination(destination),
              false));
      return;
    }
    if (captured != null) {
      removePiece(captured.getPiecePosition());
    }
    final Piece.PieceType promotionType = MoveCode.promotionType(move);
    placePiece(Piece.moved(promotionType != null ? promotionType : moved.getPieceType(), mover,
            destination, false));
  }

  /**
   * Reverses {@link #movePieces}, putting back the given pieces as they stood before the move.
   *
   * @param move The move.
   * @param moved The moved piece as it stood before the move.
   * @param captured The piece the move captured, or {@code null}.
   * @param castleRook The castling rook as it stood before the move, or {@code null}.
   */
  private void restorePieces(final int move, final Piece moved, final Piece captured,
                             final Piece castleRook) {
    final int destination = MoveCode.destination(move);
    removePiece(destination);
    if (MoveCode.isCastle(move)) {
      removePiece(castleRookDestination(destination));
      placePiece(moved);
      placePiece(castleRook);
      return;
    }
    placePiece(moved);
    if (captured != null) {
      placePiece(captured);
    }
  }

  /**
   * Returns the square holding the piece the given packed move captures, being the en passant
   * pawn's square for an en passant capture and the destination otherwise.
   *
   * @param move The move.
   * @return The square of the captured piece, which is empty if the move does not capture.
   */
  private int captureSquare(final int move) {
    return MoveCode.isEnPassant(move) ?
            this.enPassantPawn.getPiecePosition() : MoveCode.destination(move);
  }

  /**
   * Returns the square the rook of a castling move leaves: the rook of the castling right of the
   * side and wing the king's destination belongs to.
   *
   * @param kingDestination The king's destination, on the g-file or the c-file of its back rank.
   * @return The rook's origin.
   */
  int castleRookOrigin(final int kingDestination) {
    final boolean white =
            kingDestination >= BoardUtils.NUM_TILES - BoardUtils.NUM_TILES_PER_ROW;
    return castlingRookSquare(white,
            kingDestination % BoardUtils.NUM_TILES_PER_ROW == KING_SIDE_CASTLE_FILE);
  }

  /**
   * Returns the square the rook of a castling move arrives on: the f-file beside a king arriving on
   * the g-file, and the d-file beside one arriving on the c-file.
   *
   * @param kingDestination The king's destination, on the g-file or the c-file of its back rank.
   * @return The rook's destination.
   */
  static int castleRookDestination(final int kingDestination) {
    return kingDestination % BoardUtils.NUM_TILES_PER_ROW == KING_SIDE_CASTLE_FILE ?
            kingDestination - 1 : kingDestination + 1;
  }

  /**
   * Returns the Zobrist hash the given packed move leaves, computed from this board before the
   * move.
   *
   * @param move The move.
   * @param moved The piece on the move's origin square.
   * @return The hash after the move.
   */
  private long hashAfter(final int move, final Piece moved) {
    final int origin = MoveCode.origin(move);
    final int destination = MoveCode.destination(move);
    final boolean white = moved.getPieceAllegiance().isWhite();
    long hash = this.zobristHash;

    if (MoveCode.isCastle(move)) {
      final int rookOrigin = castleRookOrigin(destination);
      hash = ZobristHashing.updateHashCastle(hash, moved, this.boardConfig[rookOrigin], origin,
              destination, rookOrigin, castleRookDestination(destination));
      hash = ZobristHashing.updateHashSideToMove(hash);
      if (this.enPassantPawn != null) {
        hash = ZobristHashing.updateHashEnPassant(hash, this.enPassantPawn.getPiecePosition() % 8);
      }
      if (ZobristHashing.canCastle(this, white, true)) {
        hash = ZobristHashing.updateHashCastlingRight(hash, white ? 0 : 2);
      }
      if (ZobristHashing.canCastle(this, white, false)) {
        hash = ZobristHashing.updateHashCastlingRight(hash, white ? 1 : 3);
      }
      return hash;
    }

    final Piece captured = MoveCode.isCapture(move) ? this.boardConfig[captureSquare(move)] : null;
    if (captured != null) {
      hash = ZobristHashing.updateHashPieceCapture(hash, captured);
    }
    hash = ZobristHashing.updateHashPieceMove(hash, moved, origin, destination);
    hash = ZobristHashing.updateHashSideToMove(hash);
    if (moved.getPieceType() == Piece.PieceType.KING) {
      if (ZobristHashing.canCastle(this, white, true)) {
        hash = ZobristHashing.updateHashCastlingRight(hash, white ? 0 : 2);
      }
      if (ZobristHashing.canCastle(this, white, false)) {
        hash = ZobristHashing.updateHashCastlingRight(hash, white ? 1 : 3);
      }
    } else if (moved.getPieceType() == Piece.PieceType.ROOK) {
      hash = clearRookCastlingRight(hash, white, origin);
    }
    if (captured != null && captured.getPieceType() == Piece.PieceType.ROOK) {
      hash = clearRookCastlingRight(hash, captured.getPieceAllegiance().isWhite(),
              captured.getPiecePosition());
    }
    if (this.enPassantPawn != null) {
      hash = ZobristHashing.updateHashEnPassant(hash, this.enPassantPawn.getPiecePosition() % 8);
    }
    if (MoveCode.isPawnJump(move)) {
      hash = ZobristHashing.updateHashEnPassant(hash, destination % 8);
    }
    final Piece.PieceType promotionType = MoveCode.promotionType(move);
    if (promotionType != null) {
      hash = ZobristHashing.updateHashPromotion(hash, (Pawn) moved,
              Piece.moved(promotionType, moved.getPieceAllegiance(), destination, false),
              destination);
    }
    return hash;
  }

  /**
   * Removes from the given hash the castling right a rook on the given square stands for, if the
   * square is that right's {@link #castlingRookSquare} and the board still holds the right.
   *
   * @param hash The hash.
   * @param white Whether the rook is white.
   * @param rookSquare The rook's square.
   * @return The hash without that right.
   */
  private long clearRookCastlingRight(final long hash, final boolean white, final int rookSquare) {
    if (rookSquare == castlingRookSquare(white, true) &&
            ZobristHashing.canCastle(this, white, true)) {
      return ZobristHashing.updateHashCastlingRight(hash, white ? 0 : 2);
    }
    if (rookSquare == castlingRookSquare(white, false) &&
            ZobristHashing.canCastle(this, white, false)) {
      return ZobristHashing.updateHashCastlingRight(hash, white ? 1 : 3);
    }
    return hash;
  }

  /**
   * Returns the evaluation network's score of the current position.
   *
   * @return The evaluation in centipawns from the side to move's point of view.
   */
  public int evaluateNetwork() {
    if (this.networkComputedDepth < this.networkDepth) {
      refreshNetworkAccumulators();
    }
    final short[] white = this.whiteAccumulators[this.networkDepth];
    final short[] black = this.blackAccumulators[this.networkDepth];
    final int pieceCount = Long.bitCount(this.whiteOccupancy | this.blackOccupancy);
    return this.currentPlayer.getAlliance().isWhite() ?
            NETWORK.evaluate(white, black, pieceCount) :
            NETWORK.evaluate(black, white, pieceCount);
  }

  /**
   * Returns a copy of the network accumulators of the current position as the board keeps them,
   * White's accumulator followed by Black's.
   *
   * @return The accumulator pair.
   */
  public int[] getNetworkAccumulators() {
    if (this.networkComputedDepth < this.networkDepth) {
      refreshNetworkAccumulators();
    }
    return accumulatorPair(this.whiteAccumulators[this.networkDepth],
            this.blackAccumulators[this.networkDepth]);
  }

  /**
   * Returns the network accumulators of the current position computed from its pieces, White's
   * accumulator followed by Black's, which {@link #getNetworkAccumulators()} must equal.
   *
   * @return The accumulator pair.
   */
  public int[] computeNetworkAccumulators() {
    final short[] white = new short[HIDDEN];
    final short[] black = new short[HIDDEN];
    computeNetworkAccumulators(white, black);
    return accumulatorPair(white, black);
  }

  /**
   * Returns White's and Black's accumulators joined into one array, White's first.
   *
   * @param white White's accumulator.
   * @param black Black's accumulator.
   * @return The accumulator pair, {@link #ACCUMULATOR_PAIR} values.
   */
  private static int[] accumulatorPair(final short[] white, final short[] black) {
    final int[] pair = new int[ACCUMULATOR_PAIR];
    for (int i = 0; i < HIDDEN; i++) {
      pair[i] = white[i];
      pair[HIDDEN + i] = black[i];
    }
    return pair;
  }

  /**
   * Writes the network accumulators of the current position, computed from its pieces, into the
   * given accumulators.
   *
   * @param white White's accumulator, written.
   * @param black Black's accumulator, written.
   */
  private void computeNetworkAccumulators(final short[] white, final short[] black) {
    computeNetworkAccumulator(true, white, currentKingKey(true));
    computeNetworkAccumulator(false, black, currentKingKey(false));
  }

  /**
   * Writes one side's network accumulator of the current position, computed from its pieces with
   * the given king key, into the given accumulator.
   *
   * @param perspectiveWhite {@code true} for White's accumulator, {@code false} for Black's.
   * @param accumulator The accumulator, written.
   * @param kingKey The side's king key in the current position.
   */
  private void computeNetworkAccumulator(final boolean perspectiveWhite, final short[] accumulator,
                                         final int kingKey) {
    NETWORK.reset(accumulator);
    for (final Piece piece : this.boardConfig) {
      if (piece != null) {
        NETWORK.add(accumulator, Network.featureIndex(perspectiveWhite,
                piece.getPieceAllegiance().isWhite(), piece.getPieceType().ordinal(),
                piece.getPiecePosition(), kingKey));
      }
    }
  }

  /**
   * Returns one side's king key in the current position.
   *
   * @param white {@code true} for White's key, {@code false} for Black's.
   * @return The key, or 0 if the side has no king on the board.
   */
  private int currentKingKey(final boolean white) {
    final King king = white ? this.whiteKing : this.blackKing;
    return king == null ? 0 : NETWORK.kingKey(white, king.getPiecePosition());
  }

  /**
   * Sets the king keys and computes the accumulators of slot 0 from the current position, which
   * the board must hold with no move applied.
   */
  private void startNetworkAccumulators() {
    this.whiteKingKeys[0] = currentKingKey(true);
    this.blackKingKeys[0] = currentKingKey(false);
    computeNetworkAccumulators(this.whiteAccumulators[0], this.blackAccumulators[0]);
  }

  /**
   * Records the given move in the next accumulator slot and advances {@link #networkDepth} to it,
   * leaving the slot's accumulators to be computed when they are read, except that a king move
   * that changes its side's king key marks that side's accumulator to be computed from every
   * piece once the move is made.
   *
   * @param move The move being applied.
   * @param moved The piece on the move's origin square.
   * @param captured The piece the move captures, or {@code null}.
   */
  private void recordNetworkMove(final int move, final Piece moved, final Piece captured) {
    final int slot = this.networkDepth + 1;
    if (slot == this.whiteAccumulators.length) {
      growNetworkSlots();
    }
    this.networkMoves[slot] = move;
    this.networkMovedPieces[slot] = moved;
    this.networkCapturedPieces[slot] = captured;
    int whiteKey = this.whiteKingKeys[slot - 1];
    int blackKey = this.blackKingKeys[slot - 1];
    boolean refreshed = false;
    if (moved.getPieceType() == Piece.PieceType.KING) {
      final boolean white = moved.getPieceAllegiance().isWhite();
      final int key = NETWORK.kingKey(white, MoveCode.destination(move));
      if (white) {
        refreshed = key != whiteKey;
        whiteKey = key;
      } else {
        refreshed = key != blackKey;
        blackKey = key;
      }
    }
    this.whiteKingKeys[slot] = whiteKey;
    this.blackKingKeys[slot] = blackKey;
    this.networkKingRefreshed[slot] = refreshed;
    this.networkDepth = slot;
  }

  /**
   * Computes from every piece the current slot's accumulator of the side whose king move changed
   * its king key, once the move's pieces stand where the move puts them.
   *
   * @param white {@code true} if the king moved was White's.
   */
  private void refreshKingMoverAccumulator(final boolean white) {
    final int slot = this.networkDepth;
    if (white) {
      computeNetworkAccumulator(true, this.whiteAccumulators[slot], this.whiteKingKeys[slot]);
    } else {
      computeNetworkAccumulator(false, this.blackAccumulators[slot], this.blackKingKeys[slot]);
    }
  }

  /**
   * Computes the accumulators of every slot above {@link #networkComputedDepth} up to
   * {@link #networkDepth}, each from the slot below it, and advances
   * {@link #networkComputedDepth} to {@link #networkDepth}.
   */
  private void refreshNetworkAccumulators() {
    for (int slot = this.networkComputedDepth + 1; slot <= this.networkDepth; slot++) {
      updateNetworkAccumulators(slot);
    }
    this.networkComputedDepth = this.networkDepth;
  }

  /**
   * Writes the network accumulators of the given slot from those of the slot below it and the
   * move recorded for the slot, leaving alone an accumulator already computed from every piece
   * when the move was made.
   *
   * @param to The slot to write, greater than zero.
   */
  private void updateNetworkAccumulators(final int to) {
    final int from = to - 1;
    final int move = this.networkMoves[to];
    final Piece moved = this.networkMovedPieces[to];
    final Piece captured = this.networkCapturedPieces[to];
    final int origin = MoveCode.origin(move);
    final int destination = MoveCode.destination(move);
    final boolean white = moved.getPieceAllegiance().isWhite();
    final int movedType = moved.getPieceType().ordinal();
    final Piece.PieceType promotionType = MoveCode.promotionType(move);
    final int placedType = promotionType != null ? promotionType.ordinal() : movedType;
    for (int side = 0; side < 2; side++) {
      final boolean perspectiveWhite = side == 0;
      if (perspectiveWhite == white && this.networkKingRefreshed[to]) {
        continue;
      }
      final short[][] accumulators = perspectiveWhite ? this.whiteAccumulators :
              this.blackAccumulators;
      final int key = perspectiveWhite ? this.whiteKingKeys[to] : this.blackKingKeys[to];
      final short[] source = accumulators[from];
      final short[] target = accumulators[to];
      final int removed = Network.featureIndex(perspectiveWhite, white, movedType, origin, key);
      final int added = Network.featureIndex(perspectiveWhite, white, placedType, destination,
              key);
      if (MoveCode.isCastle(move)) {
        final int rookType = Piece.PieceType.ROOK.ordinal();
        NETWORK.castle(source, target, removed,
                Network.featureIndex(perspectiveWhite, white, rookType,
                        castleRookOrigin(destination), key), added,
                Network.featureIndex(perspectiveWhite, white, rookType,
                        castleRookDestination(destination), key));
      } else if (captured != null) {
        NETWORK.capture(source, target, removed,
                Network.featureIndex(perspectiveWhite, !white, captured.getPieceType().ordinal(),
                        captured.getPiecePosition(), key), added);
      } else {
        NETWORK.move(source, target, removed, added);
      }
    }
  }

  /** Doubles the number of accumulator slots, keeping the slots in use. */
  private void growNetworkSlots() {
    this.whiteAccumulators = grownAccumulators(this.whiteAccumulators);
    this.blackAccumulators = grownAccumulators(this.blackAccumulators);
    final int length = this.whiteAccumulators.length;
    this.networkMoves = Arrays.copyOf(this.networkMoves, length);
    this.networkMovedPieces = Arrays.copyOf(this.networkMovedPieces, length);
    this.networkCapturedPieces = Arrays.copyOf(this.networkCapturedPieces, length);
    this.whiteKingKeys = Arrays.copyOf(this.whiteKingKeys, length);
    this.blackKingKeys = Arrays.copyOf(this.blackKingKeys, length);
    this.networkKingRefreshed = Arrays.copyOf(this.networkKingRefreshed, length);
  }

  /**
   * Returns the given accumulators followed by as many newly allocated ones.
   *
   * @param accumulators The accumulators to keep, each {@link #HIDDEN} values.
   * @return The accumulators, twice as many.
   */
  private static short[][] grownAccumulators(final short[][] accumulators) {
    final short[][] grown = Arrays.copyOf(accumulators, accumulators.length * 2);
    for (int slot = accumulators.length; slot < grown.length; slot++) {
      grown[slot] = new short[HIDDEN];
    }
    return grown;
  }

  /**
   * Grows the arrays holding what each move applied as an int replaced when the current
   * {@link #mutationDepth} has no slot in them.
   */
  private void ensureUndoCapacity() {
    if (this.mutationDepth < this.priorTransitionCodes.length) {
      return;
    }
    final int length = this.priorTransitionCodes.length * 2;
    this.priorTransitionCodes = Arrays.copyOf(this.priorTransitionCodes, length);
    this.priorMovedPieces = Arrays.copyOf(this.priorMovedPieces, length);
    this.capturedPieces = Arrays.copyOf(this.capturedPieces, length);
    this.priorCastleRooks = Arrays.copyOf(this.priorCastleRooks, length);
    this.priorEnPassantPawns = Arrays.copyOf(this.priorEnPassantPawns, length);
    this.priorHashes = Arrays.copyOf(this.priorHashes, length);
    this.priorHalfMoveClocks = Arrays.copyOf(this.priorHalfMoveClocks, length);
    this.priorTransitionMoves = Arrays.copyOf(this.priorTransitionMoves, length);
  }

  /**
   * Makes the players in the slot of the current {@link #mutationDepth} describe this board's
   * current position, creating them if the slot is empty and resetting them otherwise, and makes
   * them the board's players. Called when a board is built or copied and when a move or a null
   * move is applied. Reversing a move or a null move goes through {@link #restorePlayers}
   * instead.
   * <p>
   * Neither creating nor resetting a {@link Player} computes its legal move list or its check
   * status; both are computed at most once per side, only if something asks for them.
   *
   * @param moveMaker The alliance to move in the resulting position.
   */
  private void refreshPlayers(final Alliance moveMaker) {
    if (this.mutationDepth == this.whitePlayerSlots.length) {
      this.whitePlayerSlots = Arrays.copyOf(this.whitePlayerSlots, this.mutationDepth * 2);
      this.blackPlayerSlots = Arrays.copyOf(this.blackPlayerSlots, this.mutationDepth * 2);
    }
    if (this.whitePlayerSlots[this.mutationDepth] == null) {
      this.whitePlayerSlots[this.mutationDepth] = new WhitePlayer(this);
      this.blackPlayerSlots[this.mutationDepth] = new BlackPlayer(this);
    } else {
      this.whitePlayerSlots[this.mutationDepth].reset();
      this.blackPlayerSlots[this.mutationDepth].reset();
    }
    restorePlayers(moveMaker);
  }

  /**
   * Makes the players in the slot of the current {@link #mutationDepth} the board's players.
   *
   * @param moveMaker The alliance to move in the current position.
   */
  private void restorePlayers(final Alliance moveMaker) {
    this.whitePlayer = this.whitePlayerSlots[this.mutationDepth];
    this.blackPlayer = this.blackPlayerSlots[this.mutationDepth];
    this.currentPlayer = moveMaker.choosePlayerByAlliance(this.whitePlayer, this.blackPlayer);
  }

  /**
   * Places a piece on the board at its own reported position, adding it to the board's piece
   * configuration and bitboards, marking the appropriate alliance's piece list for rebuilding,
   * and recording it as that alliance's king if it is one. The square must be empty.
   *
   * @param piece The piece to place, at the square given by its own position.
   */
  private void placePiece(final Piece piece) {
    this.boardConfig[piece.getPiecePosition()] = piece;
    setBit(piece);
    if (piece.getPieceType() == Piece.PieceType.KING) {
      recordKing((King) piece);
    }
  }

  /**
   * Removes whatever piece occupies the given square, if any, from the board's piece
   * configuration and bitboards, and marks the appropriate alliance's piece list for rebuilding.
   *
   * @param coordinate The square to clear.
   */
  private void removePiece(final int coordinate) {
    final Piece piece = this.boardConfig[coordinate];
    if (piece == null) {
      return;
    }
    this.boardConfig[coordinate] = null;
    final long bit = 1L << coordinate;
    this.pieceBitboards[bitboardIndex(piece.getPieceAllegiance(), piece.getPieceType())] &= ~bit;
    if (piece.getPieceAllegiance().isWhite()) {
      this.whiteOccupancy &= ~bit;
      this.whitePiecesStale = true;
    } else {
      this.blackOccupancy &= ~bit;
      this.blackPiecesStale = true;
    }
  }

  /**
   * Sets the bit of the given piece's square in its bitboard and its alliance's occupancy, and
   * marks that alliance's piece list for rebuilding.
   *
   * @param piece The piece to record, at the square given by its own position.
   */
  private void setBit(final Piece piece) {
    final long bit = 1L << piece.getPiecePosition();
    this.pieceBitboards[bitboardIndex(piece.getPieceAllegiance(), piece.getPieceType())] |= bit;
    if (piece.getPieceAllegiance().isWhite()) {
      this.whiteOccupancy |= bit;
      this.whitePiecesStale = true;
    } else {
      this.blackOccupancy |= bit;
      this.blackPiecesStale = true;
    }
  }

  /**
   * Returns the index in {@link #pieceBitboards} of the bitboard for the given alliance's pieces
   * of the given type.
   *
   * @param alliance The alliance of the pieces.
   * @param pieceType The type of the pieces.
   * @return The index of that bitboard.
   */
  private static int bitboardIndex(final Alliance alliance, final Piece.PieceType pieceType) {
    return (alliance.isWhite() ? 0 : PIECE_TYPE_COUNT) + pieceType.ordinal();
  }

  /**
   * Returns a new board in the starting position, with White to move.
   *
   * @return The board.
   */
  public static Board createStandardBoard() {
    return STANDARD_BOARD.copy();
  }

  /**
   * Creates the board of the starting position, with every piece unmoved and both kings holding
   * both castling flags.
   *
   * @return The board.
   */
  private static Board createStandardBoardImpl() {
    final int row = BoardUtils.NUM_TILES_PER_ROW;
    final Piece[] squares = new Piece[BoardUtils.NUM_TILES];
    for (int file = 0; file < row; file++) {
      squares[file] = unmovedPiece(BACK_RANK[file], Alliance.BLACK, file);
      squares[row + file] = new Pawn(Alliance.BLACK, row + file, 0);
      squares[6 * row + file] = new Pawn(Alliance.WHITE, 6 * row + file, 0);
      squares[7 * row + file] = unmovedPiece(BACK_RANK[file], Alliance.WHITE, 7 * row + file);
    }
    return new Board(squares, Alliance.WHITE, null, 0, 0);
  }

  /**
   * Creates a piece of the given type that has not moved, a king holding both castling flags.
   *
   * @param type The type of the piece.
   * @param alliance The side of the piece.
   * @param square The square the piece stands on.
   * @return The piece.
   */
  private static Piece unmovedPiece(final Piece.PieceType type, final Alliance alliance,
                                    final int square) {
    return switch (type) {
      case PAWN -> new Pawn(alliance, square, 0);
      case KNIGHT -> new Knight(alliance, square, 0);
      case BISHOP -> new Bishop(alliance, square, 0);
      case ROOK -> new Rook(alliance, square, 0);
      case QUEEN -> new Queen(alliance, square, 0);
      case KING -> new King(alliance, square, true, true);
    };
  }

  /**
   * Records the king of each side from the pieces on the board. A side with no king on the board
   * is left with a {@code null} king.
   */
  private void establishKings() {
    for (final Piece piece : this.boardConfig) {
      if (piece != null && piece.getPieceType() == Piece.PieceType.KING) {
        recordKing((King) piece);
      }
    }
  }

  /**
   * Records the given king as the current king of its side.
   *
   * @param king The king to record.
   */
  private void recordKing(final King king) {
    if (king.getPieceAllegiance().isWhite()) {
      this.whiteKing = king;
    } else {
      this.blackKing = king;
    }
  }
}