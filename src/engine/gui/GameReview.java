package engine.gui;

import engine.Alliance;
import engine.board.Board;
import engine.board.BoardUtils;
import engine.board.Move;
import engine.board.MoveCode;
import engine.search.AlphaBeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A review of the main line of a game: a score for each of its positions, found by searching, and
 * from those a judgement of its weak moves.
 *
 * <p>A move is judged by how far it shifts the evaluation bar against the player who made it,
 * from the score of the position before it to the score of the position after it. A move that is
 * the engine's first choice is never judged weak.
 *
 * <p>{@link #evaluate} finds the scores and may run on any thread, since it reads nothing of the
 * move tree. {@link #apply} writes the review into the tree and must be called, like the
 * constructor, on the thread that changes the tree.
 *
 * @author Aaron Ho
 */
final class GameReview {

  /** The most moves in a line added to show a better move. */
  private static final int LONGEST_LINE = 6;

  /** The comment on the last move of each line a review adds, a command no list shows. */
  private static final String LINE_MARK = "[%review]";

  /** One or more scores in a row in a comment, with the space around them. */
  private static final Pattern SCORE = Pattern.compile(
          "(?:\\s*\\[%eval [^\\]]*\\])+\\s*");

  /**
   * A comment a review puts on a move: its score, then for a weak move the judgement, if the
   * review also marked the move with it, and the better move.
   */
  private static final Pattern REMARK = Pattern.compile(
          "\\[%eval [^\\]]*\\] (?:(Inaccuracy|Mistake|Blunder)\\. )?\\S+ was better\\.");

  /** The tree the game is in. */
  private final MoveTree tree;

  /** The moves of the main line, in order. */
  private final List<MoveTree.Node> moves = new ArrayList<>();

  /** The position the search is to look at next, at first the one at the end of the main line. */
  private final Board position;

  /** The evaluation of the position before each move, then that of the last position. */
  private final Evaluation[] evaluations;

  /** Whether the review has been cancelled. */
  private volatile boolean cancelled;

  /**
   * Creates a review of the main line as it stands now.
   *
   * @param tree The tree the game is in.
   */
  GameReview(final MoveTree tree) {
    this.tree = tree;
    for (MoveTree.Node move = tree.getStart().getFirstReply(); move != null;
            move = move.getFirstReply()) {
      this.moves.add(move);
    }
    this.position = tree.positionAfter(tree.getMainLineEnd());
    this.evaluations = new Evaluation[this.moves.size() + 1];
  }

  /**
   * Returns the number of positions the review looks at.
   *
   * @return The number of moves of the main line, plus one.
   */
  int getPositionCount() {
    return this.evaluations.length;
  }

  /**
   * Scores every position of the main line, the last first, searching each in which the game has
   * not ended. A search ends early once the next depth would not finish in time even if it took
   * no longer than the last. Returns early once the review is cancelled and the running search
   * has ended. It may be called once.
   *
   * @param engine The engine to search with, set to find one line, which nothing else may use
   *               meanwhile. Its iteration listener is replaced and any stop requested of it
   *               before is withdrawn.
   * @param millis The most milliseconds to search each position for.
   * @param progress Receives the number of positions scored so far, after each one.
   */
  void evaluate(final AlphaBeta engine, final long millis, final IntConsumer progress) {
    for (int index = this.moves.size(); index >= 0; index--) {
      engine.clearStopRequest();
      if (this.cancelled) {
        return;
      }
      this.evaluations[index] = evaluation(engine, millis);
      progress.accept(this.evaluations.length - index);
      if (index > 0) {
        this.position.unmakeMove();
      }
    }
  }

  /**
   * Cancels the review. The search running at the time is not stopped by this, so the engine must
   * be asked to stop after it. It may be called from any thread.
   */
  void cancel() {
    this.cancelled = true;
  }

  /**
   * Returns whether the review has been cancelled, in which case it must not be applied.
   *
   * @return {@code true} if it has.
   */
  boolean isCancelled() {
    return this.cancelled;
  }

  /**
   * Writes the review into the tree in place of any earlier one. Each move of the main line is
   * given its score in a comment, in place of any score already there. A weak move is also marked
   * with its judgement's glyph, unless it has one of the glyphs with a symbol already, and the
   * better move is named in the comment and added as a side line of up to {@link #LONGEST_LINE}
   * moves, unless there is a side line that begins with it. Every other comment, glyph and side
   * line is kept, and so is a line of an earlier review that has been added to or that leads to
   * the position being played. The position being played stays the same.
   */
  void apply() {
    removeRemarks(this.tree.getStart(), true);
    final MoveTree.Node played = this.tree.getPlayed();
    final MoveTree.Node lineEnd = this.tree.getLineEnd();
    final Board board = this.tree.positionAfter(played);
    for (int index = 0; index < this.moves.size(); index++) {
      addRemark(index, board);
    }
    this.tree.goTo(played, board);
    this.tree.chooseLine(lineEnd);
  }

  /**
   * Counts what the review found in one side's moves.
   *
   * @param side The side.
   * @return The counts.
   */
  Summary summary(final Alliance side) {
    int count = 0;
    int firstChoices = 0;
    final int[] judged = new int[Judgement.values().length];
    for (int index = 0; index < this.moves.size(); index++) {
      if (isWhiteMove(index) != side.isWhite()) {
        continue;
      }
      count++;
      if (isFirstChoice(index)) {
        firstChoices++;
      }
      final Judgement judgement = judgement(index);
      if (judgement != null) {
        judged[judgement.ordinal()]++;
      }
    }
    return new Summary(count, firstChoices, judged[Judgement.INACCURACY.ordinal()],
            judged[Judgement.MISTAKE.ordinal()], judged[Judgement.BLUNDER.ordinal()]);
  }

  /**
   * Scores the position to look at, by a search unless the game has ended there.
   *
   * @param engine The engine to search with.
   * @param millis The most milliseconds to search for.
   * @return The evaluation.
   */
  private Evaluation evaluation(final AlphaBeta engine, final long millis) {
    if (this.position.currentPlayer().isInCheckMate()) {
      return new Evaluation(this.position.currentPlayer().getAlliance().isWhite() ?
              -AlphaBeta.MATE_VALUE : AlphaBeta.MATE_VALUE, new int[0]);
    }
    if (hasEnded(this.position)) {
      return new Evaluation(0, new int[0]);
    }
    final long[] lastFinish = new long[1];
    engine.setIterationListener(iteration -> {
      if (isLastDepth(lastFinish[0], iteration.millis(), millis)) {
        engine.requestStop();
      }
      lastFinish[0] = iteration.millis();
    });
    engine.execute(this.position.copy(), Table.TIME_LIMITED_DEPTH, AlphaBeta.UNLIMITED_NODES,
            millis, millis);
    return new Evaluation(engine.getLastScore(), engine.getLastPrincipalVariation());
  }

  /**
   * Returns whether a search should end with the depth it has just finished, because another
   * would not finish in time even if it took no longer.
   *
   * @param start The milliseconds into the search at which the depth was started.
   * @param finish The milliseconds into the search at which it was finished.
   * @param limit The most milliseconds the search may take.
   * @return {@code true} if it should.
   */
  static boolean isLastDepth(final long start, final long finish, final long limit) {
    return finish + (finish - start) > limit;
  }

  /**
   * Returns whether the game ends in a position, by mate, stalemate or a draw.
   *
   * @param board The position.
   * @return {@code true} if it does.
   */
  private static boolean hasEnded(final Board board) {
    return BoardUtils.isEndOfGame(board) || BoardUtils.isDrawnPosition(board);
  }

  /**
   * Returns whether White made a move of the main line.
   *
   * @param index The move's place in the main line, from zero.
   * @return {@code true} if White made it.
   */
  private boolean isWhiteMove(final int index) {
    return (this.tree.getStartPlyCount() + index) % 2 == 0;
  }

  /**
   * Returns whether a move of the main line is the one the engine would have played.
   *
   * @param index The move's place in the main line, from zero.
   * @return {@code true} if it is.
   */
  private boolean isFirstChoice(final int index) {
    final int[] variation = this.evaluations[index].variation();
    return variation.length > 0 &&
            variation[0] == MoveCode.of(this.moves.get(index).getMove());
  }

  /**
   * Returns the judgement of a move of the main line.
   *
   * @param index The move's place in the main line, from zero.
   * @return The judgement, or {@code null} if the move is not weak.
   */
  private Judgement judgement(final int index) {
    if (this.evaluations[index].variation().length == 0 || isFirstChoice(index)) {
      return null;
    }
    final double whiteLoss = EnginePanel.whiteShare(this.evaluations[index].whiteScore()) -
            EnginePanel.whiteShare(this.evaluations[index + 1].whiteScore());
    final double loss = isWhiteMove(index) ? whiteLoss : -whiteLoss;
    Judgement judgement = null;
    for (final Judgement candidate : Judgement.values()) {
      if (loss >= candidate.leastLoss) {
        judgement = candidate;
      }
    }
    return judgement;
  }

  /**
   * Puts the review of one move of the main line into the tree. The position being played in the
   * tree may change.
   *
   * @param index The move's place in the main line, from zero.
   * @param board The board, in the position being played, which is kept in it.
   */
  private void addRemark(final int index, final Board board) {
    final MoveTree.Node move = this.moves.get(index);
    final int score = this.evaluations[index + 1].whiteScore();
    if (Math.abs(score) == AlphaBeta.MATE_VALUE) {
      return;
    }
    final StringBuilder remark = new StringBuilder("[%eval ")
            .append(EnginePanel.scoreText(score).replace("+", "")).append(']');
    final Judgement judgement = judgement(index);
    if (judgement != null) {
      if (move.getGlyphs().stream()
              .noneMatch(code -> code >= 1 && code <= MoveTree.GLYPH_SYMBOLS.size())) {
        move.addGlyph(judgement.glyph);
        remark.append(' ').append(judgement.word).append('.');
      }
      this.tree.goTo(move.getParent(), board);
      remark.append(' ').append(addBetterLine(this.evaluations[index].variation(), board))
              .append(" was better.");
    }
    move.addComment(remark.toString());
  }

  /**
   * Adds the first moves of a line as a side line from the position being played in the tree,
   * unless there is a side line there that begins with the same move.
   *
   * @param variation The packed moves of the line, the first a legal move of the position.
   * @param board The board, in the position being played, which is kept in it.
   * @return The notation of the line's first move.
   */
  private String addBetterLine(final int[] variation, final Board board) {
    final MoveTree.Node from = this.tree.getPlayed();
    for (final MoveTree.Node reply : from.getSideReplies()) {
      if (MoveCode.of(reply.getMove()) == variation[0]) {
        return reply.getNotation();
      }
    }
    for (int length = 0; length < Math.min(variation.length, LONGEST_LINE); length++) {
      final Move move = hasEnded(board) ? null : Table.legalMove(board, variation[length]);
      if (move == null) {
        break;
      }
      this.tree.play(move, board, false);
    }
    this.tree.getPlayed().addComment(LINE_MARK);
    MoveTree.Node first = this.tree.getPlayed();
    while (first.getParent() != from) {
      first = first.getParent();
    }
    return first.getNotation();
  }

  /**
   * Takes what earlier reviews added out of a line and the side lines that leave it, and on the
   * main line every score as well.
   *
   * @param first The first move of the line, or the start.
   * @param mainLine Whether the line is the main line.
   */
  private void removeRemarks(final MoveTree.Node first, final boolean mainLine) {
    for (MoveTree.Node move = first; move != null; move = move.getFirstReply()) {
      final List<String> kept = new ArrayList<>();
      for (final String comment : move.getComments()) {
        final Matcher remark = REMARK.matcher(comment);
        if (remark.matches()) {
          if (remark.group(1) != null) {
            move.removeGlyph(
                    Judgement.valueOf(remark.group(1).toUpperCase(Locale.ROOT)).glyph);
          }
        } else if (!mainLine) {
          kept.add(comment);
        } else {
          final String rest = SCORE.matcher(comment).replaceAll(" ").strip();
          if (!rest.isEmpty() && !rest.equals(LINE_MARK)) {
            kept.add(SCORE.matcher(comment).find() ? rest : comment);
          }
        }
      }
      move.setComments(kept);
      for (final MoveTree.Node side : List.copyOf(move.getSideReplies())) {
        if (isReviewLine(side) && !MoveTree.isOnLineTo(side, this.tree.getPlayed())) {
          this.tree.remove(side);
        } else {
          removeRemarks(side, false);
        }
      }
    }
  }

  /**
   * Returns whether a side line is just as a review added it: no longer than a review makes one,
   * with nothing on its moves but the mark on the last, and with no side line leaving it.
   *
   * @param first The first move of the side line.
   * @return {@code true} if it is.
   */
  private static boolean isReviewLine(final MoveTree.Node first) {
    MoveTree.Node move = first;
    for (int length = 1; length <= LONGEST_LINE; length++) {
      if (!move.getCommentsBefore().isEmpty() || !move.getGlyphs().isEmpty() ||
              !move.getSideReplies().isEmpty()) {
        return false;
      }
      if (move.getFirstReply() == null) {
        return move.getComments().equals(List.of(LINE_MARK));
      }
      if (!move.getComments().isEmpty()) {
        return false;
      }
      move = move.getFirstReply();
    }
    return false;
  }

  /** The judgements of weak moves, the least weak first. */
  private enum Judgement {

    /** A move that shifts the bar by a tenth of its length. */
    INACCURACY("Inaccuracy", 6, 0.10),

    /** A move that shifts the bar by a fifth of its length. */
    MISTAKE("Mistake", 2, 0.20),

    /** A move that shifts the bar by three tenths of its length. */
    BLUNDER("Blunder", 4, 0.30);

    /** The judgement as written in a comment. */
    private final String word;

    /** The code of the glyph that marks the move. */
    private final int glyph;

    /** The least shift of the bar the judgement is given for, as a share of its length. */
    private final double leastLoss;

    /**
     * Creates a judgement.
     *
     * @param word The judgement as written in a comment.
     * @param glyph The code of the glyph that marks the move.
     * @param leastLoss The least shift of the bar it is given for, as a share of its length.
     */
    Judgement(final String word, final int glyph, final double leastLoss) {
      this.word = word;
      this.glyph = glyph;
      this.leastLoss = leastLoss;
    }
  }

  /**
   * What the review found in one side's moves.
   *
   * @param moves The number of moves the side made.
   * @param firstChoices The number of those that are the engine's first choice.
   * @param inaccuracies The number judged inaccuracies.
   * @param mistakes The number judged mistakes.
   * @param blunders The number judged blunders.
   */
  record Summary(int moves, int firstChoices, int inaccuracies, int mistakes, int blunders) {
  }

  /**
   * What a search found of a position.
   *
   * @param whiteScore The score from White's point of view, as {@link AlphaBeta} scores positions.
   * @param variation The packed moves of the best line, empty if the game has ended.
   */
  private record Evaluation(int whiteScore, int[] variation) {
  }
}
