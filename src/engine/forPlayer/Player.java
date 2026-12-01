package engine.forPlayer;

import engine.Alliance;
import engine.forBoard.AttackDetector;
import engine.forBoard.Board;
import engine.forBoard.Move;
import engine.forBoard.MoveGenerator;
import engine.forPiece.King;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static engine.forPiece.Piece.PieceType.KING;

/**
 * One side's view of a board's position: its king, its pseudo-legal moves, and whether it is in
 * check, checkmate or stalemate. {@link WhitePlayer} and {@link BlackPlayer} are the two sides.
 * <p>
 * A player computes its check status and its moves the first time each is asked for, and keeps
 * them until {@link #reset()}. Only {@link Board} creates and resets players. It reuses a player
 * object for later positions, so a caller should ask the board for its players again after every
 * move. Moves are applied by the board, through {@link Board#makeMove(Move)}.
 *
 * @author Aaron Ho
 * @author dareTo81
 */
public abstract class Player {

  /** The board this player belongs to. */
  protected final Board board;

  /** This player's king in the position this player describes. */
  protected King playerKing;

  /**
   * This player's pseudo-legal moves, as {@link #getLegalMoves()} returns them, or {@code null}
   * until that method is first called after this player was created or reset.
   */
  protected Collection<Move> legalMoves;

  /**
   * Whether this player is in check, or {@code null} until {@link #isInCheck()} first computes it
   * or a caller records it after this player was created or reset.
   */
  private Boolean inCheck;

  /**
   * Creates the player of one side of the given board, reading its king from the board.
   *
   * @param board The board.
   * @throws RuntimeException If the board has no king of this player's side.
   */
  Player(final Board board) {
    this.board = board;
    this.playerKing = establishKing();
  }

  /**
   * Makes this player describe its board's current position, as if newly created: the king is
   * read again and the kept check status and moves are discarded. Called only by {@link Board},
   * when it reuses this player for a position reached by a move or a null move.
   *
   * @throws RuntimeException If the board has no king of this player's side.
   */
  public void reset() {
    this.playerKing = establishKing();
    this.inCheck = null;
    this.legalMoves = null;
  }

  /**
   * Returns whether this player's king is attacked, computing the answer on the first call and
   * keeping it, unless a caller has recorded it through {@link #recordInCheck} or
   * {@link #recordNotInCheck}.
   *
   * @return {@code true} if this player is in check.
   */
  public boolean isInCheck() {
    if (this.inCheck == null) {
      final Alliance opponentAlliance = getAlliance().isWhite() ? Alliance.BLACK : Alliance.WHITE;
      this.inCheck = AttackDetector.isSquareAttacked(
              this.playerKing.getPiecePosition(), opponentAlliance, this.board);
    }
    return this.inCheck;
  }

  /**
   * Records that this player is not in check, so that {@link #isInCheck()} answers {@code false}
   * without testing until this player is next reset. The caller must know that this player is not
   * in check.
   */
  public void recordNotInCheck() {
    this.inCheck = Boolean.FALSE;
  }

  /**
   * Records whether this player is in check, so that {@link #isInCheck()} answers with it without
   * testing until this player is next reset. The caller must know the answer is correct.
   *
   * @param inCheck Whether this player is in check.
   */
  public void recordInCheck(final boolean inCheck) {
    this.inCheck = inCheck;
  }

  /**
   * Returns whether this player is checkmated: in check with no legal move. Ask it only of the
   * side to move.
   *
   * @return {@code true} if this player is checkmated.
   * @throws IllegalStateException If this player is in check and is not the side to move.
   */
  public boolean isInCheckMate() {
    return isInCheck() && !hasEscapeMoves();
  }

  /**
   * Returns whether this player is stalemated: not in check, with no legal move. Ask it only of
   * the side to move.
   *
   * @return {@code true} if this player is stalemated.
   * @throws IllegalStateException If this player is not in check and is not the side to move.
   */
  public boolean isInStaleMate() {
    return !isInCheck() && !hasEscapeMoves();
  }

  /**
   * Returns whether this player's king has castled.
   *
   * @return {@code true} if the king has castled.
   */
  public boolean isCastled() {
    return this.playerKing.isCastled();
  }

  /**
   * Returns this player's king in the position this player describes.
   *
   * @return The king.
   */
  public King getPlayerKing() {
    return this.playerKing;
  }

  /**
   * Returns the board's king of this player's side.
   *
   * @return The king.
   * @throws RuntimeException If the board has no king of this player's side.
   */
  private King establishKing() {
    final King king = this.board.getKing(getAlliance());
    if (king == null) {
      throw new RuntimeException("No " + getAlliance() + " king on the board.");
    }
    return king;
  }

  /**
   * Returns whether any of this player's pseudo-legal moves is legal, testing each with
   * {@link Board#isLegal(Move)} until one is.
   *
   * @return {@code true} if this player has a legal move.
   * @throws IllegalStateException If this player is not the side to move on its own board.
   */
  private boolean hasEscapeMoves() {
    if (this.board.currentPlayer() != this) {
      throw new IllegalStateException(
              "Escape moves can only be tested for the side to move, not for " + getAlliance() + ".");
    }
    for (final Move move : getLegalMoves()) {
      if (this.board.isLegal(move)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Returns this player's pseudo-legal moves in the position this player describes, castling
   * included, computing them on the first call and keeping them. Despite the name, the moves are
   * not tested for legality: a move may leave this player's own king attacked, and
   * {@link Board#isLegal(Move)} tests that. They are the moves {@link MoveGenerator#generate}
   * writes for this player's side, in the same order, each converted by {@link Move#fromCode}.
   *
   * @return An unmodifiable collection of the pseudo-legal moves.
   */
  public Collection<Move> getLegalMoves() {
    if (this.legalMoves == null) {
      final int[] codes = new int[MoveGenerator.MAX_MOVES];
      final int count = MoveGenerator.generate(this.board, getAlliance(), codes);
      final List<Move> moves = new ArrayList<>(count);
      for (int index = 0; index < count; index++) {
        moves.add(Move.fromCode(this.board, codes[index]));
      }
      this.legalMoves = Collections.unmodifiableList(moves);
    }
    return this.legalMoves;
  }

  /**
   * Returns the side this player plays.
   *
   * @return The side.
   */
  public abstract Alliance getAlliance();

  /**
   * Returns the board's current player of the other side, which describes the board's current
   * position rather than necessarily the position this player describes.
   *
   * @return The other side's player.
   */
  public abstract Player getOpponent();
}