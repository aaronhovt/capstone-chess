package engine.gui;

import engine.board.Board;
import engine.board.Move;
import engine.board.MoveCode;
import engine.player.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The moves of a game and its side lines, as a tree that grows from the position the game began
 * from. The first reply to each move continues the line that move is on and every other reply
 * begins a side line, so the first replies from the start make up the main line.
 *
 * <p>The tree also holds the move that led to the position being played and the line being
 * followed, a run of moves from the start to a move with no reply. The line followed always
 * passes through the move last passed to {@link #follow}, {@link #chooseLine} or {@link #goTo},
 * or last recorded by {@link #play}.
 *
 * <p>Each move may have comments and numeric annotation glyphs, the codes Portable Game Notation
 * gives to remarks such as "good move". The start may have comments, on the game as a whole.
 *
 * @author Aaron Ho
 */
final class MoveTree {

  /** The symbols written for the glyphs with codes 1 to 6, in the order of their codes. */
  static final List<String> GLYPH_SYMBOLS = List.of("!", "?", "!!", "??", "!?", "?!");

  /** A copy of the position the game began from, never changed. */
  private final Board startPosition;

  /** The node that stands for the position the game began from, which no move led to. */
  private final Node start;

  /** The move that led to the position being played, or the start. */
  private Node played;

  /** The last move of the line being followed, or the start if there are no moves. */
  private Node lineEnd;

  /**
   * Creates a tree with no moves.
   *
   * @param position The position the game begins from, which is copied.
   */
  MoveTree(final Board position) {
    this.startPosition = position.copy();
    this.start = new Node(null, null, "");
    this.played = this.start;
    this.lineEnd = this.start;
  }

  /**
   * Returns the node that stands for the position the game began from.
   *
   * @return The start, which has no move and no parent.
   */
  Node getStart() {
    return this.start;
  }

  /**
   * Returns the move that led to the position being played.
   *
   * @return The move, or the start if no move led to it.
   */
  Node getPlayed() {
    return this.played;
  }

  /**
   * Returns the last move of the line being followed.
   *
   * @return The move, or the start if there are no moves.
   */
  Node getLineEnd() {
    return this.lineEnd;
  }

  /**
   * Returns the ply count of the position the game began from.
   *
   * @return The ply count.
   */
  int getStartPlyCount() {
    return this.startPosition.getPlyCount();
  }

  /**
   * Returns a new board in the position a move led to.
   *
   * @param node The move, or the start.
   * @return The board.
   */
  Board positionAfter(final Node node) {
    final Board position = this.startPosition.copy();
    makeMoves(position, this.start, node);
    return position;
  }

  /**
   * Returns the last move of the main line.
   *
   * @return The move, or the start if there are no moves.
   */
  Node getMainLineEnd() {
    return endOfLine(this.start);
  }

  /**
   * Returns the notations of the moves of the main line.
   *
   * @return The notations, in the order of the moves, not changed as the tree changes.
   */
  List<String> getMainLineNotations() {
    final List<String> notations = new ArrayList<>();
    for (Node node = this.start.getFirstReply(); node != null; node = node.getFirstReply()) {
      notations.add(node.notation);
    }
    return List.copyOf(notations);
  }

  /**
   * Returns whether a move is on the main line.
   *
   * @param node The move, or the start.
   * @return {@code true} if it is on the main line or is the start.
   */
  boolean isOnMainLine(final Node node) {
    return isOnLineTo(node, getMainLineEnd());
  }

  /**
   * Returns the move after the given one on the line being followed.
   *
   * @param node A move on the line being followed, or the start.
   * @return The next move, or {@code null} if the given one ends the line.
   */
  Node next(final Node node) {
    if (node == this.lineEnd) {
      return null;
    }
    Node next = this.lineEnd;
    while (next.parent != node) {
      next = next.parent;
    }
    return next;
  }

  /**
   * Makes the line being followed pass through a move. If it does not already, it becomes the
   * line that leads to the move and goes on with the first reply to each move from there.
   *
   * @param node The move, or the start.
   */
  void follow(final Node node) {
    if (!isOnLineTo(node, this.lineEnd)) {
      chooseLine(node);
    }
  }

  /**
   * Makes the line being followed the one that leads to a move and goes on with the first reply
   * to each move from there.
   *
   * @param node The move, or the start.
   */
  void chooseLine(final Node node) {
    this.lineEnd = endOfLine(node);
  }

  /**
   * Makes a move on the given board, records it with its notation and makes the position after it
   * the one being played. A move already recorded there is used again. Any other is added after
   * the replies already there, so that it begins a side line unless it is the first.
   *
   * @param move The move, a legal move of the position being played.
   * @param board The board, in the position being played.
   * @param first Whether the move becomes the first reply, turning the one that was into a side
   *              line.
   */
  void play(final Move move, final Board board, final boolean first) {
    final String notation = move.toNotation(board);
    board.makeMove(move);
    Node reply = null;
    for (final Node candidate : this.played.replies) {
      if (MoveCode.of(candidate.move) == MoveCode.of(move)) {
        reply = candidate;
      }
    }
    if (reply == null) {
      reply = new Node(this.played, move, notation + checkSign(board.currentPlayer()));
      this.played.replies.add(reply);
    }
    if (first) {
      makeFirst(reply);
    }
    this.played = reply;
    follow(reply);
  }

  /**
   * Makes the position after a move the one being played, unmaking and making moves on the given
   * board to reach it.
   *
   * @param node The move, or the start.
   * @param board The board, in the position being played.
   */
  void goTo(final Node node, final Board board) {
    while (!isOnLineTo(this.played, node)) {
      board.unmakeMove();
      this.played = this.played.parent;
    }
    makeMoves(board, this.played, node);
    this.played = node;
    follow(node);
  }

  /**
   * Makes the line that leads to a move the main line up to that move. Each move that was the
   * first reply in its place begins a side line instead.
   *
   * @param node The move, or the start.
   */
  void makeMainLine(final Node node) {
    for (Node move = node; move != this.start; move = move.parent) {
      makeFirst(move);
    }
  }

  /**
   * Removes a move and every move after it, side lines included. If the line being followed passed
   * through the move, it goes on from the move before it with the first reply to each move.
   *
   * @param node The move, which must not lead to the position being played.
   */
  void remove(final Node node) {
    if (isOnLineTo(node, this.played)) {
      throw new IllegalArgumentException("The move leads to the position being played");
    }
    node.parent.replies.remove(node);
    if (isOnLineTo(node, this.lineEnd)) {
      chooseLine(node.parent);
    }
  }

  /**
   * Returns the sign that marks a move after which the given player is mated or in check.
   *
   * @param toMove The player to move after the move.
   * @return "#" for mate, "+" for check, or an empty string.
   */
  private static String checkSign(final Player toMove) {
    if (toMove.isInCheckMate()) {
      return "#";
    }
    return toMove.isInCheck() ? "+" : "";
  }

  /**
   * Returns whether one move is on the line that leads to another.
   *
   * @param node The move looked for, or the start.
   * @param end The move the line leads to, or the start.
   * @return {@code true} if they are the same move or the first leads to the second.
   */
  static boolean isOnLineTo(final Node node, final Node end) {
    Node move = end;
    while (move.depth > node.depth) {
      move = move.parent;
    }
    return move == node;
  }

  /**
   * Makes the moves that lead from one position to a later one on a board.
   *
   * @param board The board, in the first position.
   * @param from The move that led to the first position, or the start.
   * @param to The move that led to the later position.
   */
  private static void makeMoves(final Board board, final Node from, final Node to) {
    final List<Move> moves = new ArrayList<>();
    for (Node node = to; node != from; node = node.parent) {
      moves.add(node.move);
    }
    for (final Move move : moves.reversed()) {
      board.makeMove(move);
    }
  }

  /**
   * Returns the move reached by taking the first reply to each move until there is none.
   *
   * @param node The move to begin from, or the start.
   * @return The last move, which is the given one if it has no reply.
   */
  private static Node endOfLine(final Node node) {
    Node end = node;
    while (end.getFirstReply() != null) {
      end = end.getFirstReply();
    }
    return end;
  }

  /**
   * Puts a move before the other replies to the move it answers.
   *
   * @param node The move.
   */
  private static void makeFirst(final Node node) {
    node.parent.replies.remove(node);
    node.parent.replies.addFirst(node);
  }

  /** A move in the tree, or the start. */
  static final class Node {

    /** The move this one answers, or {@code null} for the start. */
    private final Node parent;

    /** The move, or {@code null} for the start. */
    private final Move move;

    /** The move's notation with its check or mate sign, empty for the start. */
    private final String notation;

    /** The number of moves from the start up to and including this one. */
    private final int depth;

    /** The replies to this move, the one that continues its line first. */
    private final List<Node> replies = new ArrayList<>();

    /** The comments to be read before the move. */
    private final List<String> commentsBefore = new ArrayList<>();

    /** The comments on the move, to be read after it. */
    private final List<String> comments = new ArrayList<>();

    /** The codes of the move's glyphs. */
    private final List<Integer> glyphs = new ArrayList<>();

    /**
     * Creates a node with no replies.
     *
     * @param parent The move it answers, or {@code null} for the start.
     * @param move The move, or {@code null} for the start.
     * @param notation The move's notation.
     */
    private Node(final Node parent, final Move move, final String notation) {
      this.parent = parent;
      this.move = move;
      this.notation = notation;
      this.depth = parent == null ? 0 : parent.depth + 1;
    }

    /**
     * Returns the move this one answers.
     *
     * @return The move before this one, or {@code null} for the start.
     */
    Node getParent() {
      return this.parent;
    }

    /**
     * Returns the move.
     *
     * @return The move, or {@code null} for the start.
     */
    Move getMove() {
      return this.move;
    }

    /**
     * Returns the move's notation.
     *
     * @return The notation with its check or mate sign, empty for the start.
     */
    String getNotation() {
      return this.notation;
    }

    /**
     * Returns the number of moves from the start up to and including this one.
     *
     * @return The number of moves, zero for the start.
     */
    int getDepth() {
      return this.depth;
    }

    /**
     * Returns the reply that continues this move's line.
     *
     * @return The first reply, or {@code null} if there is none.
     */
    Node getFirstReply() {
      return this.replies.isEmpty() ? null : this.replies.getFirst();
    }

    /**
     * Returns the replies that begin side lines.
     *
     * @return Every reply but the first, as a view that cannot be changed.
     */
    List<Node> getSideReplies() {
      return this.replies.isEmpty() ? List.of() :
              Collections.unmodifiableList(this.replies.subList(1, this.replies.size()));
    }

    /**
     * Adds a comment to be read before the move, after those already there.
     *
     * @param comment The comment, with no closing brace.
     */
    void addCommentBefore(final String comment) {
      this.commentsBefore.add(comment);
    }

    /**
     * Returns the comments to be read before the move.
     *
     * @return The comments, in order, as a view that cannot be changed.
     */
    List<String> getCommentsBefore() {
      return Collections.unmodifiableList(this.commentsBefore);
    }

    /**
     * Adds a comment on the move, or for the start on the game, after those already there.
     *
     * @param comment The comment, with no closing brace.
     */
    void addComment(final String comment) {
      this.comments.add(comment);
    }

    /**
     * Returns the comments on the move, or for the start on the game.
     *
     * @return The comments, in order, as a view that cannot be changed.
     */
    List<String> getComments() {
      return Collections.unmodifiableList(this.comments);
    }

    /**
     * Replaces the comments on the move, or for the start on the game.
     *
     * @param replacements The new comments, in order, each with no closing brace.
     */
    void setComments(final List<String> replacements) {
      this.comments.clear();
      this.comments.addAll(replacements);
    }

    /**
     * Adds a glyph to the move, after those already there. Does nothing if the move has it.
     *
     * @param code The glyph's code, from 0 to 255.
     */
    void addGlyph(final int code) {
      if (!this.glyphs.contains(code)) {
        this.glyphs.add(code);
      }
    }

    /**
     * Removes a glyph from the move. Does nothing if the move does not have it.
     *
     * @param code The glyph's code.
     */
    void removeGlyph(final int code) {
      this.glyphs.remove(Integer.valueOf(code));
    }

    /**
     * Returns the codes of the move's glyphs.
     *
     * @return The codes, in the order added, as a view that cannot be changed.
     */
    List<Integer> getGlyphs() {
      return Collections.unmodifiableList(this.glyphs);
    }
  }
}
