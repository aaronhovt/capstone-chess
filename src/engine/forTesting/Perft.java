package engine.forTesting;

import engine.Alliance;
import engine.forBoard.AttackDetector;
import engine.forBoard.Board;
import engine.forBoard.BoardUtils;
import engine.forBoard.Move;
import engine.forBoard.MoveCode;
import engine.forBoard.MoveGenerator;
import engine.forBoard.ZobristHashing;
import engine.forPiece.King;
import engine.forPiece.Pawn;
import engine.forPiece.Piece;
import engine.forPlayer.Player;
import engine.forPlayer.forAI.StaticExchangeEvaluator;

import java.util.Arrays;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;

/**
 * Counts the leaf nodes of the legal move tree of a position to a given depth (perft), the count
 * that published reference values check move generation and move making against. It also breaks
 * a count down by root move (divide), compares the incrementally updated Zobrist hash with one
 * computed from scratch at every node, runs the other consistency walks {@link PerftSuite} uses,
 * and writes moves in long algebraic notation.
 * <p>
 * Every walk makes and unmakes moves on the one board it is given, through
 * {@link Board#makeMove(Move)} and {@link Board#unmakeMove()}, and leaves it as it was.
 *
 * @author Aaron Ho
 */
public class Perft {

  /**
   * The long algebraic notation used for a move that has no origin square, matching the null move
   * convention.
   */
  private static final String NULL_MOVE_NOTATION = "0000";

  /**
   * Private constructor to prevent instantiation of this utility class.
   *
   * @throws RuntimeException Always thrown to prevent instantiation.
   */
  private Perft() {
    throw new RuntimeException("Not instantiatable!");
  }

  /**
   * Returns the number of leaf nodes of the legal move tree of the given position at exactly the
   * given depth. Positions at smaller depths are not counted, a position with no legal move before
   * that depth contributes nothing, and a depth of zero counts the position itself as one node.
   * Each generated move is made and counted only if it does not leave the mover in check. The board
   * is left as it was, also when the walk throws.
   *
   * @param board The position from which to count. Mutated during the walk and restored before
   *              this method returns.
   * @param depth The number of plies to walk before counting.
   * @return The number of leaf nodes at the requested depth.
   */
  public static long perft(final Board board, final int depth) {
    if (depth <= 0) {
      return 1L;
    }
    long nodes = 0L;
    for (final Move move : board.currentPlayer().getPseudoLegalMoves()) {
      board.makeMove(move);
      try {
        if (!board.currentPlayer().getOpponent().isInCheck()) {
          nodes += depth == 1 ? 1L : perft(board, depth - 1);
        }
      } finally {
        board.unmakeMove();
      }
    }
    return nodes;
  }

  /**
   * Counts the leaf nodes reachable from the given position at exactly the given depth, as
   * {@link #perft} does, but generating moves with {@link MoveGenerator} and applying them through
   * {@link Board#makeMove(int)} and {@link Board#unmakeMove(int)}.
   *
   * @param board The position from which to count. Mutated during the walk and restored before
   *              this method returns.
   * @param depth The number of plies to walk before counting.
   * @return The number of leaf nodes at the requested depth.
   */
  public static long perftInt(final Board board, final int depth) {
    return depth <= 0 ? 1L : perftInt(board, depth, new int[depth + 1][MoveGenerator.MAX_MOVES]);
  }

  /**
   * Counts the leaf nodes reachable from the given position at exactly the given depth with
   * packed moves, writing each depth's moves into its own row of the given buffers.
   *
   * @param board The position from which to count.
   * @param depth The number of plies to walk before counting, at least one.
   * @param buffers The move arrays, indexed by remaining depth.
   * @return The number of leaf nodes at the requested depth.
   */
  private static long perftInt(final Board board, final int depth, final int[][] buffers) {
    final int[] moves = buffers[depth];
    final int count = MoveGenerator.generate(board, board.currentPlayer().getAlliance(), moves);
    long nodes = 0L;
    for (int index = 0; index < count; index++) {
      final int move = moves[index];
      board.makeMove(move);
      try {
        if (!board.currentPlayer().getOpponent().isInCheck()) {
          nodes += depth == 1 ? 1L : perftInt(board, depth - 1, buffers);
        }
      } finally {
        board.unmakeMove(move);
      }
    }
    return nodes;
  }

  /**
   * Counts the leaf nodes contributed by each legal move available in the given position.
   * The subtotals sum to the perft value of the same position at the same depth, so comparing
   * this breakdown against a reference engine identifies the branch responsible for a discrepancy.
   * Moves are keyed by long algebraic notation and ordered by that notation for readable output.
   *
   * @param board The position whose root moves are to be broken down. Mutated during the walk and
   *              restored before this method returns.
   * @param depth The number of plies to walk before counting, which must be at least one.
   * @return An ordered map of long algebraic notation to the node count contributed by that move.
   */
  public static Map<String, Long> divide(final Board board, final int depth) {
    final Map<String, Long> subtotals = new TreeMap<>();
    if (depth <= 0) {
      return subtotals;
    }
    for (final Move move : board.currentPlayer().getPseudoLegalMoves()) {
      board.makeMove(move);
      try {
        if (board.currentPlayer().getOpponent().isInCheck()) {
          continue;
        }
        final long nodes = depth == 1 ? 1L : perft(board, depth - 1);
        subtotals.merge(longAlgebraicNotation(move, board), nodes, Long::sum);
      } finally {
        board.unmakeMove();
      }
    }
    return subtotals;
  }

  /**
   * Returns the number of legal moves in the given position, the perft value at depth one.
   *
   * @param board The position whose legal moves are to be counted. Mutated during the count and
   *              restored before this method returns.
   * @return The number of legal moves available to the player about to move.
   */
  public static int countLegalMoves(final Board board) {
    int legalMoves = 0;
    for (final Move move : board.currentPlayer().getPseudoLegalMoves()) {
      if (board.isLegal(move)) {
        legalMoves++;
      }
    }
    return legalMoves;
  }

  /**
   * Walks the legal move tree to the given depth and returns a copy of the first position whose
   * incrementally updated Zobrist hash differs from the hash computed from scratch.
   *
   * @param board The position from which to begin the walk. Mutated during the walk and restored
   *              before this method returns.
   * @param depth The number of plies to walk.
   * @return A copy of the first position whose hash is inconsistent, or {@code null} if every
   *         position agrees.
   */
  public static Board findZobristDivergence(final Board board, final int depth) {
    if (board.getZobristHash() != ZobristHashing.calculateBoardHash(board)) {
      return board.copy();
    }
    if (depth <= 0) {
      return null;
    }
    for (final Move move : board.currentPlayer().getPseudoLegalMoves()) {
      board.makeMove(move);
      try {
        if (board.currentPlayer().getOpponent().isInCheck()) {
          continue;
        }
        final Board divergentBoard = findZobristDivergence(board, depth - 1);
        if (divergentBoard != null) {
          return divergentBoard;
        }
      } finally {
        board.unmakeMove();
      }
    }
    return null;
  }

  /**
   * Walks the legal move tree and returns a description of the first position whose
   * Forsyth-Edwards Notation, written by {@link FenWriter} and read back by {@link FenParser},
   * gives a board with a different Zobrist hash, halfmove clock or number of legal moves, or a
   * board that {@link FenWriter} writes differently.
   *
   * @param board The position from which to begin the walk. Mutated during the walk and restored
   *              before this method returns.
   * @param depth The number of plies to walk.
   * @return A description of the first fault found, or {@code null} if every position checks out.
   */
  public static String findFenDivergence(final Board board, final int depth) {
    final String fenFault = describeFenFault(board);
    if (fenFault != null) {
      return fenFault + System.lineSeparator() + board;
    }
    if (depth <= 0) {
      return null;
    }
    for (final Move move : board.currentPlayer().getPseudoLegalMoves()) {
      board.makeMove(move);
      try {
        if (board.currentPlayer().getOpponent().isInCheck()) {
          continue;
        }
        final String fault = findFenDivergence(board, depth - 1);
        if (fault != null) {
          return fault;
        }
      } finally {
        board.unmakeMove();
      }
    }
    return null;
  }

  /**
   * Walks the legal move tree and returns a description of the first position whose network
   * accumulators, as the board keeps them from move to move, differ from those computed from its
   * pieces. Each position is checked on arriving at it, after a null move from it when the side to
   * move is not in check, and again after its moves have been unmade.
   *
   * @param board The position from which to begin the walk. Mutated during the walk and restored
   *              before this method returns.
   * @param depth The number of plies to walk.
   * @return A description of the first fault found, or {@code null} if every position checks out.
   */
  public static String findNetworkDivergence(final Board board, final int depth) {
    if (!Arrays.equals(board.getNetworkAccumulators(), board.computeNetworkAccumulators())) {
      return "The kept network accumulators differ from those computed from the pieces" +
              System.lineSeparator() + board;
    }
    if (!board.currentPlayer().isInCheck()) {
      board.makeNullMove();
      final boolean equal =
              Arrays.equals(board.getNetworkAccumulators(), board.computeNetworkAccumulators());
      board.unmakeNullMove();
      if (!equal) {
        return "After a null move, the kept network accumulators differ from those computed " +
                "from the pieces" + System.lineSeparator() + board;
      }
    }
    if (depth <= 0) {
      return null;
    }
    for (final Move move : board.currentPlayer().getPseudoLegalMoves()) {
      board.makeMove(move);
      try {
        if (board.currentPlayer().getOpponent().isInCheck()) {
          continue;
        }
        final String fault = findNetworkDivergence(board, depth - 1);
        if (fault != null) {
          return fault;
        }
      } finally {
        board.unmakeMove();
      }
    }
    if (!Arrays.equals(board.getNetworkAccumulators(), board.computeNetworkAccumulators())) {
      return "After unmaking every move, the kept network accumulators differ from those " +
              "computed from the pieces" + System.lineSeparator() + board;
    }
    return null;
  }

  /**
   * Checks that the given board survives a round trip through {@link FenWriter} and
   * {@link FenParser}.
   *
   * @param board The board to check. Mutated while its legal moves are counted and restored before
   *              this method returns.
   * @return A description of the first difference found, or {@code null} if the round trip is
   *     exact.
   */
  private static String describeFenFault(final Board board) {
    final String fen = FenWriter.write(board);
    final Board parsed;
    try {
      parsed = FenParser.parse(fen);
    } catch (final IllegalArgumentException exception) {
      return "The written FEN " + fen + " could not be parsed: " + exception.getMessage();
    }
    if (parsed.getZobristHash() != board.getZobristHash()) {
      return "The written FEN " + fen + " parses to a board with a different Zobrist hash";
    }
    if (parsed.getHalfMoveClock() != board.getHalfMoveClock()) {
      return "The written FEN " + fen + " parses to a board with halfmove clock " +
              parsed.getHalfMoveClock() + " rather than " + board.getHalfMoveClock();
    }
    final int legalMoves = countLegalMoves(board);
    final int parsedLegalMoves = countLegalMoves(parsed);
    if (parsedLegalMoves != legalMoves) {
      return "The written FEN " + fen + " parses to a board with " + parsedLegalMoves +
              " legal moves rather than " + legalMoves;
    }
    final String rewritten = FenWriter.write(parsed);
    if (!rewritten.equals(fen)) {
      return "The written FEN " + fen + " parses to a board written as " + rewritten;
    }
    return null;
  }

  /**
   * Walks the legal move tree and returns a description of the first position at which either
   * {@link Board#copy()} or a {@link Board#makeNullMove()} and {@link Board#unmakeNullMove()}
   * round trip fails to reproduce the position it was given, or at which the board's bitboards or
   * piece lists disagree with its pieces, checked on arriving at each position and again after its
   * moves have been unmade, or at which unmaking a move does not restore the position's player
   * objects, or at which either side's legal move list does not describe the moves
   * {@link MoveGenerator} writes for it, or
   * at which applying, testing or reversing a move as a packed int disagrees with doing so as a
   * {@link Move}. Nothing in the engine calls either
   * of those yet, so this rather than a node count is what validates them.
   *
   * @param board The position from which to begin the walk. Mutated during the walk and restored
   *              before this method returns.
   * @param depth The number of plies to walk.
   * @return A description of the first fault found, or {@code null} if every position checks out.
   */
  public static String findMutationDivergence(final Board board, final int depth) {
    final String bitboardFault = describeBitboardFault(board);
    if (bitboardFault != null) {
      return bitboardFault + System.lineSeparator() + board;
    }
    final String generatorFault = describeGeneratorFault(board);
    if (generatorFault != null) {
      return generatorFault + System.lineSeparator() + board;
    }
    final String copyFault = describeCopyFault(board);
    if (copyFault != null) {
      return copyFault + System.lineSeparator() + board;
    }
    final String nullMoveFault = describeNullMoveFault(board);
    if (nullMoveFault != null) {
      return nullMoveFault + System.lineSeparator() + board;
    }
    if (depth <= 0) {
      return null;
    }
    final Player whitePlayer = board.whitePlayer();
    final Player blackPlayer = board.blackPlayer();
    final Player currentPlayer = board.currentPlayer();
    final int[] codes = new int[MoveGenerator.MAX_MOVES];
    MoveGenerator.generate(board, currentPlayer.getAlliance(), codes);
    int moveIndex = 0;
    for (final Move move : board.currentPlayer().getPseudoLegalMoves()) {
      final String playerFault =
              describePlayerFault(board, whitePlayer, blackPlayer, currentPlayer);
      if (playerFault != null) {
        return "After unmaking a move: " + playerFault + System.lineSeparator() + board;
      }
      final String intMoveFault = describeIntMoveFault(board, move, codes[moveIndex++]);
      if (intMoveFault != null) {
        return move + ": " + intMoveFault + System.lineSeparator() + board;
      }
      board.makeMove(move);
      try {
        if (board.currentPlayer().getOpponent().isInCheck()) {
          continue;
        }
        final String fault = findMutationDivergence(board, depth - 1);
        if (fault != null) {
          return fault;
        }
      } finally {
        board.unmakeMove();
      }
    }
    String unmadeFault = describeBitboardFault(board);
    if (unmadeFault == null) {
      unmadeFault = describePlayerFault(board, whitePlayer, blackPlayer, currentPlayer);
    }
    if (unmadeFault != null) {
      return "After unmaking every move: " + unmadeFault + System.lineSeparator() + board;
    }
    return null;
  }

  /**
   * Checks that, for each side, the player's legal move list holds one move for each move
   * {@link MoveGenerator} writes, in the same order, each with the squares, promotion and flags of
   * the packed move it was converted from, and that the generator's quiescence moves are exactly
   * the captures and queen promotions among its moves, in order.
   *
   * @param board The board to check.
   * @return A description of the first difference found, or {@code null} if the lists agree.
   */
  private static String describeGeneratorFault(final Board board) {
    final int[] generated = new int[MoveGenerator.MAX_MOVES];
    for (final Player player : new Player[] { board.whitePlayer(), board.blackPlayer() }) {
      final int count = MoveGenerator.generate(board, player.getAlliance(), generated);
      int index = 0;
      for (final Move move : player.getPseudoLegalMoves()) {
        if (index == count) {
          return "The generator writes " + count + " " + player.getAlliance() + " moves, " +
                  "expected " + player.getPseudoLegalMoves().size() + ".";
        }
        final String fault = describeCodeFault(move, generated[index]);
        if (fault != null) {
          return player.getAlliance() + " move " + index + " (" + move + "): " + fault;
        }
        index++;
      }
      if (index != count) {
        return "The generator writes " + count + " " + player.getAlliance() + " moves, " +
                "expected " + index + ".";
      }
      final int[] quiescence = new int[MoveGenerator.MAX_MOVES];
      final int quiescenceCount =
              MoveGenerator.generateQuiescence(board, player.getAlliance(), quiescence);
      int expected = 0;
      for (int i = 0; i < count; i++) {
        final int move = generated[i];
        if (!MoveCode.isCapture(move) &&
                MoveCode.promotionType(move) != Piece.PieceType.QUEEN) {
          continue;
        }
        if (expected == quiescenceCount || quiescence[expected] != move) {
          return "The " + player.getAlliance() + " quiescence moves differ at index " + expected +
                  " from the captures and queen promotions among all its moves.";
        }
        expected++;
      }
      if (expected != quiescenceCount) {
        return "The generator writes " + quiescenceCount + " " + player.getAlliance() +
                " quiescence moves, expected " + expected + ".";
      }
    }
    return null;
  }

  /**
   * Checks that applying the given packed move through {@link Board#makeMove(int)} records it as
   * the transition code and leaves bitboards that agree with the pieces, that
   * {@link Board#unmakeMove(int)} and {@link Board#isLegal(int)} each restore the board exactly,
   * with pieces and players compared by identity, that the static exchange score of the packed
   * move agrees with that of the move, and that {@link AttackDetector#givesCheck} answers whether
   * making the move gives check.
   *
   * @param board The board, standing in the position the move belongs to. Restored before this
   *              method returns.
   * @param move The move.
   * @param code The packed move equal to it.
   * @return A description of the first difference found, or {@code null} if every check passes.
   */
  private static String describeIntMoveFault(final Board board, final Move move, final int code) {
    final Snapshot before = Snapshot.of(board);
    board.isLegal(code);
    final StaticExchangeEvaluator exchange = StaticExchangeEvaluator.get();
    if (exchange.evaluate(board, move) != exchange.evaluate(board, code)) {
      return "the static exchange score of the packed move is " +
              exchange.evaluate(board, code) + ", expected " + exchange.evaluate(board, move) + ".";
    }
    final String unmovedFault = before.describeIdentityDifference(Snapshot.of(board));
    if (unmovedFault != null) {
      return "isLegal(int) did not restore the board: " + unmovedFault;
    }

    final boolean predictedCheck = AttackDetector.givesCheck(board, code);
    board.makeMove(code);
    try {
      if (board.getTransitionCode() != code) {
        return "makeMove(int) left transition code " + board.getTransitionCode() + ".";
      }
      if (predictedCheck != board.currentPlayer().isInCheck()) {
        return "givesCheck(int) answers " + predictedCheck + ".";
      }
      final String bitboardFault = describeBitboardFault(board);
      if (bitboardFault != null) {
        return "makeMove(int): " + bitboardFault;
      }
    } finally {
      board.unmakeMove(code);
    }
    final String restoreFault = before.describeIdentityDifference(Snapshot.of(board));
    if (restoreFault != null) {
      return "unmakeMove(int) did not restore the board: " + restoreFault;
    }
    return describeBitboardFault(board);
  }

  /**
   * The observable state of a board at one moment.
   *
   * @param pieces The piece on each square, or {@code null}.
   * @param hash The Zobrist hash.
   * @param enPassantPawn The en passant pawn, or {@code null}.
   * @param halfMoveClock The halfmove clock.
   * @param plyCount The ply count.
   * @param repetitionCount The repetition count.
   * @param transitionMove The transition move.
   * @param transitionCode The transition code.
   * @param whitePlayer The white player.
   * @param blackPlayer The black player.
   * @param currentPlayer The player to move.
   * @param whiteKing The white king.
   * @param blackKing The black king.
   */
  private record Snapshot(Piece[] pieces, long hash, Pawn enPassantPawn, int halfMoveClock,
                          int plyCount, int repetitionCount, Move transitionMove,
                          int transitionCode, Player whitePlayer, Player blackPlayer,
                          Player currentPlayer, King whiteKing, King blackKing) {

    /**
     * Records the given board's state.
     *
     * @param board The board.
     * @return Its state.
     */
    static Snapshot of(final Board board) {
      final Piece[] pieces = new Piece[BoardUtils.NUM_TILES];
      for (int square = 0; square < BoardUtils.NUM_TILES; square++) {
        pieces[square] = board.getPiece(square);
      }
      return new Snapshot(pieces, board.getZobristHash(), board.getEnPassantPawn(),
              board.getHalfMoveClock(), board.getPlyCount(), board.repetitionCount(),
              board.getTransitionMove(), board.getTransitionCode(), board.whitePlayer(),
              board.blackPlayer(), board.currentPlayer(), board.getKing(Alliance.WHITE),
              board.getKing(Alliance.BLACK));
    }

    /**
     * Describes the first way the given state differs from this one, comparing pieces, kings,
     * the en passant pawn, the transition move and the players by identity.
     *
     * @param other The other state.
     * @return A description of the difference, or {@code null} if there is none.
     */
    String describeIdentityDifference(final Snapshot other) {
      for (int square = 0; square < BoardUtils.NUM_TILES; square++) {
        if (this.pieces[square] != other.pieces[square]) {
          return "the piece on " + BoardUtils.squareName(square) + " differs.";
        }
      }
      if (this.whiteKing != other.whiteKing || this.blackKing != other.blackKing) {
        return "a king differs.";
      }
      if (this.enPassantPawn != other.enPassantPawn) {
        return "the en passant pawn differs.";
      }
      if (this.transitionMove != other.transitionMove
              || this.transitionCode != other.transitionCode) {
        return "the transition move differs.";
      }
      if (this.whitePlayer != other.whitePlayer || this.blackPlayer != other.blackPlayer) {
        return "a player differs.";
      }
      return describeCountDifference(other);
    }

    /**
     * Describes the first way the given state's hash, clocks, counts or side to move differ from
     * this one's.
     *
     * @param other The other state.
     * @return A description of the difference, or {@code null} if there is none.
     */
    private String describeCountDifference(final Snapshot other) {
      if (this.hash != other.hash) {
        return "the hash differs.";
      }
      if (this.halfMoveClock != other.halfMoveClock) {
        return "the halfmove clock differs.";
      }
      if (this.plyCount != other.plyCount || this.repetitionCount != other.repetitionCount) {
        return "the ply or repetition count differs.";
      }
      if (this.currentPlayer.getAlliance() != other.currentPlayer.getAlliance()) {
        return "the side to move differs.";
      }
      return null;
    }
  }

  /**
   * Checks that a packed move describes the given move.
   *
   * @param move The move.
   * @param code The packed move generated in its place.
   * @return A description of the first difference found, or {@code null} if they agree.
   */
  private static String describeCodeFault(final Move move, final int code) {
    final Piece promotion = move.getPromotionPiece();
    if (MoveCode.origin(code) != move.getCurrentCoordinate() ||
            MoveCode.destination(code) != move.getDestinationCoordinate()) {
      return "generated " + BoardUtils.squareName(MoveCode.origin(code)) +
              BoardUtils.squareName(MoveCode.destination(code)) + ".";
    }
    if (MoveCode.promotionType(code) != (promotion == null ? null : promotion.getPieceType())) {
      return "generated promotion " + MoveCode.promotionType(code) + ".";
    }
    if (MoveCode.isCapture(code) != move.isAttack()) {
      return "generated the capture flag as " + MoveCode.isCapture(code) + ".";
    }
    if (MoveCode.isEnPassant(code) != MoveCode.isEnPassant(MoveCode.of(move))) {
      return "generated the en passant flag as " + MoveCode.isEnPassant(code) + ".";
    }
    if (MoveCode.isCastle(code) != move.isCastlingMove()) {
      return "generated the castle flag as " + MoveCode.isCastle(code) + ".";
    }
    if (MoveCode.isPawnJump(code) != MoveCode.isPawnJump(MoveCode.of(move))) {
      return "generated the pawn jump flag as " + MoveCode.isPawnJump(code) + ".";
    }
    return null;
  }

  /**
   * Checks that the given board's players are the given player objects.
   *
   * @param board The board to check.
   * @param whitePlayer The white player the board must have.
   * @param blackPlayer The black player the board must have.
   * @param currentPlayer The player to move the board must have.
   * @return A description of the first difference found, or {@code null} if the players are the
   *     same.
   */
  private static String describePlayerFault(final Board board, final Player whitePlayer,
                                            final Player blackPlayer, final Player currentPlayer) {
    if (board.whitePlayer() != whitePlayer) {
      return "The white player is not the one the position had before.";
    }
    if (board.blackPlayer() != blackPlayer) {
      return "The black player is not the one the position had before.";
    }
    if (board.currentPlayer() != currentPlayer) {
      return "The player to move is not the one the position had before.";
    }
    return null;
  }

  /**
   * Checks that the given board's bitboards, occupancies and piece lists agree with the piece on
   * every square. Each piece list must hold that side's pieces in ascending square order.
   *
   * @param board The board to check.
   * @return A description of the first disagreement found, or {@code null} if they all agree.
   */
  private static String describeBitboardFault(final Board board) {
    for (final Alliance alliance : Alliance.values()) {
      final Iterator<Piece> listed =
              (alliance.isWhite() ? board.getWhitePieces() : board.getBlackPieces()).iterator();
      for (int coordinate = 0; coordinate < BoardUtils.NUM_TILES; coordinate++) {
        final Piece piece = board.getPiece(coordinate);
        if (piece != null && piece.getPieceAllegiance() == alliance &&
                (!listed.hasNext() || listed.next() != piece)) {
          return "Piece list of " + alliance + " differs at square " +
                  BoardUtils.squareName(coordinate) + ".";
        }
      }
      if (listed.hasNext()) {
        return "Piece list of " + alliance + " holds a piece not on the board.";
      }
    }
    for (final Alliance alliance : Alliance.values()) {
      long occupancy = 0L;
      for (final Piece.PieceType pieceType : Piece.PieceType.values()) {
        long expected = 0L;
        for (int coordinate = 0; coordinate < BoardUtils.NUM_TILES; coordinate++) {
          final Piece piece = board.getPiece(coordinate);
          if (piece != null && piece.getPieceAllegiance() == alliance
                  && piece.getPieceType() == pieceType) {
            expected |= 1L << coordinate;
          }
        }
        if (board.getPieces(alliance, pieceType) != expected) {
          return "Bitboard of " + alliance + " " + pieceType + " is " +
                  Long.toHexString(board.getPieces(alliance, pieceType)) + ", expected " +
                  Long.toHexString(expected) + ".";
        }
        occupancy |= expected;
      }
      if (board.getOccupancy(alliance) != occupancy) {
        return "Occupancy of " + alliance + " is " +
                Long.toHexString(board.getOccupancy(alliance)) + ", expected " +
                Long.toHexString(occupancy) + ".";
      }
    }
    return null;
  }

  /**
   * Checks that a copy of the given board reproduces it exactly. A copy shares its source's
   * pieces, so pieces are compared by identity.
   *
   * @param board The board to copy and compare against.
   * @return A description of the first difference found, or {@code null} if the copy is faithful.
   */
  private static String describeCopyFault(final Board board) {
    final Board clone = board.copy();
    if (clone.getZobristHash() != board.getZobristHash()) {
      return "Copy carries hash " + clone.getZobristHash() + ", expected " +
              board.getZobristHash() + ".";
    }
    if (clone.getZobristHash() != ZobristHashing.calculateBoardHash(clone)) {
      return "Copy carries a hash that disagrees with a hash recalculated from its own position.";
    }
    if (clone.currentPlayer().getAlliance() != board.currentPlayer().getAlliance()) {
      return "Copy has the wrong side to move.";
    }
    if (clone.getHalfMoveClock() != board.getHalfMoveClock()) {
      return "Copy carries halfmove clock " + clone.getHalfMoveClock() +
              ", expected " + board.getHalfMoveClock() + ".";
    }
    if (clone.getEnPassantPawn() != board.getEnPassantPawn()) {
      return "Copy carries a different en passant pawn.";
    }
    for (int coordinate = 0; coordinate < BoardUtils.NUM_TILES; coordinate++) {
      if (clone.getPiece(coordinate) != board.getPiece(coordinate)) {
        return "Copy differs at square " + BoardUtils.squareName(coordinate) + ".";
      }
    }
    final String bitboardFault = describeBitboardFault(clone);
    if (bitboardFault != null) {
      return "Copy: " + bitboardFault;
    }
    if (clone.currentPlayer().getPseudoLegalMoves().size()
            != board.currentPlayer().getPseudoLegalMoves().size()) {
      return "Copy generates a different number of legal moves for the player to move.";
    }
    return null;
  }

  /**
   * Checks that a null move applied to the given board produces a consistent position and that
   * unmaking it restores the board exactly. The hash after the null move is checked against a
   * hash recalculated from scratch, which is the same standard {@link #findZobristDivergence}
   * holds real moves to.
   *
   * @param board The board to null move and restore. Restored before this method returns.
   * @return A description of the first fault found, or {@code null} if the round trip is exact.
   */
  private static String describeNullMoveFault(final Board board) {
    final Pawn priorEnPassantPawn = board.getEnPassantPawn();
    final long priorZobristHash = board.getZobristHash();
    final int priorHalfMoveClock = board.getHalfMoveClock();
    final Move priorTransitionMove = board.getTransitionMove();
    final Alliance priorMoveMaker = board.currentPlayer().getAlliance();
    final Player priorWhitePlayer = board.whitePlayer();
    final Player priorBlackPlayer = board.blackPlayer();
    final Player priorCurrentPlayer = board.currentPlayer();

    board.makeNullMove();
    try {
      if (board.currentPlayer().getAlliance() == priorMoveMaker) {
        return "Null move left the same side to move.";
      }
      if (board.getEnPassantPawn() != null) {
        return "Null move left an en passant pawn set.";
      }
      if (board.getHalfMoveClock() != priorHalfMoveClock + 1) {
        return "Null move did not advance the halfmove clock by one.";
      }
      if (board.getZobristHash() != ZobristHashing.calculateBoardHash(board)) {
        return "Null move produced a hash that disagrees with a hash recalculated from scratch.";
      }
    } finally {
      board.unmakeNullMove();
    }

    if (board.getZobristHash() != priorZobristHash) {
      return "Unmaking the null move did not restore the hash.";
    }
    if (board.getEnPassantPawn() != priorEnPassantPawn) {
      return "Unmaking the null move did not restore the en passant pawn.";
    }
    if (board.getHalfMoveClock() != priorHalfMoveClock) {
      return "Unmaking the null move did not restore the halfmove clock.";
    }
    if (board.getTransitionMove() != priorTransitionMove) {
      return "Unmaking the null move did not restore the transition move.";
    }
    if (board.currentPlayer().getAlliance() != priorMoveMaker) {
      return "Unmaking the null move did not restore the side to move.";
    }
    final String playerFault =
            describePlayerFault(board, priorWhitePlayer, priorBlackPlayer, priorCurrentPlayer);
    if (playerFault != null) {
      return "Unmaking the null move: " + playerFault;
    }
    return null;
  }

  /**
   * Returns a move in long algebraic notation: the origin square, the destination square, and for
   * a promotion the lowercase letter of the piece promoted to, read from the board after the move.
   *
   * @param move The move to render.
   * @param resultingBoard The board produced by executing the move.
   * @return The long algebraic notation of the move.
   */
  public static String longAlgebraicNotation(final Move move, final Board resultingBoard) {
    final int origin = move.getCurrentCoordinate();
    if (!BoardUtils.isValidTileCoordinate(origin)) {
      return NULL_MOVE_NOTATION;
    }
    final int destination = move.getDestinationCoordinate();
    final String notation = BoardUtils.squareName(origin) +
            BoardUtils.squareName(destination);
    final Piece placedPiece = resultingBoard.getPiece(destination);
    if (move.getMovedPiece().getPieceType() == Piece.PieceType.PAWN &&
            placedPiece != null && placedPiece.getPieceType() != Piece.PieceType.PAWN) {
      return notation + placedPiece.getPieceType().toString().toLowerCase();
    }
    return notation;
  }
}