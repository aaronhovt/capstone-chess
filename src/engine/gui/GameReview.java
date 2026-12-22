package engine.gui;

import engine.Alliance;
import engine.board.Board;
import engine.board.BoardUtils;
import engine.board.Move;
import engine.board.MoveCode;
import engine.piece.Piece;
import engine.search.AlphaBeta;
import engine.search.StaticExchangeEvaluator;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A review of the main line of a game: a score for each of its positions, found by searching, and
 * from those a judgement of its weak moves and of its brilliant and great ones.
 *
 * <p>A move is judged weak by how far it shifts the evaluation bar against the player who made
 * it, from the score of the position before it to the score of the position after it. A move that
 * is the engine's first choice is never judged weak.
 *
 * <p>A brilliant or great move is the best or nearly so and leaves its player at least close to
 * even. A brilliant one gives up a piece that another move would have kept, when the next best
 * move is not already winning easily. A great one is the engine's first choice with every other
 * move much worse, and neither takes back on the square of the move before nor simply wins a
 * piece. An only legal move and a move that mates are neither.
 *
 * <p>{@link #evaluate} finds the scores and may run on any thread, since it reads nothing of the
 * move tree that changes. {@link #apply} writes the review into the tree and must be called, like
 * the constructor, on the thread that changes the tree.
 *
 * @author Aaron Ho
 */
final class GameReview {

  /** The most moves in a line added to show a better move. */
  private static final int LONGEST_LINE = 6;

  /** The comment on the last move of each line a review adds, a command no list shows. */
  private static final String LINE_MARK = "[%review]";

  /** The furthest a good move may shift the bar against its player, as a share of its length. */
  private static final double MOST_GOOD_LOSS = 0.02;

  /** The least share of the bar a good move leaves its player. */
  private static final double LEAST_GOOD_SHARE = 0.45;

  /** The share of the bar the next best move must leave less than for a move to be brilliant. */
  private static final double EASY_WIN_SHARE = 0.90;

  /** The least a great move is better than the next best, as a share of the bar's length. */
  private static final double LEAST_GREAT_GAIN = 0.20;

  /** The least material that counts as a piece won or given up, less than a rook for a bishop. */
  private static final int PIECE_MATERIAL = 300;

  /** One or more scores in a row in a comment, with the space around them. */
  private static final Pattern SCORE = Pattern.compile(
          "(?:\\s*\\[%eval [^\\]]*\\])+\\s*");

  /**
   * A comment a review puts on a judged move: its score, then for a good move the judgement, or
   * for a weak move the judgement, if the review also marked the move with it, and the better
   * move.
   */
  private static final Pattern REMARK = Pattern.compile(
          "\\[%eval [^\\]]*\\] (?:(Brilliant move|Great move)\\.|" +
          "(?:(Inaccuracy|Mistake|Blunder)\\. )?\\S+ was better\\.)");

  /** The tree the game is in. */
  private final MoveTree tree;

  /** The moves of the main line, in order. */
  private final List<MoveTree.Node> moves = new ArrayList<>();

  /** The position the search is to look at next, at first the one at the end of the main line. */
  private final Board position;

  /** The evaluation of the position before each move, then that of the last position. */
  private final Evaluation[] evaluations;

  /** The judgement of each brilliant or great move, {@code null} for every other move. */
  private final Judgement[] goodMoves;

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
    this.goodMoves = new Judgement[this.moves.size()];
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
   * not ended, and finds the brilliant and great moves. A position where the move played may be
   * one is searched a second time, for up to two thirds as long, to score the next best move. A
   * search ends early once the next depth would not finish in time even if it took no longer than
   * the last. Returns early once the review is cancelled and the running search has ended. It may
   * be called once.
   *
   * @param engine The engine to search with, which nothing else may use meanwhile. Its iteration
   *               listener and number of lines are replaced and any stop requested of it before is
   *               withdrawn.
   * @param millis The most milliseconds to search each position for the first time.
   * @param progress Receives the number of positions scored so far, after each one.
   */
  void evaluate(final AlphaBeta engine, final long millis, final IntConsumer progress) {
    for (int index = this.moves.size(); index >= 0; index--) {
      engine.clearStopRequest();
      if (this.cancelled) {
        return;
      }
      this.evaluations[index] = evaluation(engine, millis);
      if (index < this.moves.size()) {
        this.goodMoves[index] = goodJudgement(engine, millis * 2 / 3, index);
      }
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
   * given its score in a comment, in place of any score already there. A brilliant, great or weak
   * move is also marked with its judgement's glyph, unless it has one of the glyphs with a symbol
   * already. For a weak move the better move is named in the comment and added as a side line of up
   * to {@link #LONGEST_LINE} moves, unless there is a side line that begins with it. Every other
   * comment, glyph and side line is kept, and so is a line of an earlier review that has been added
   * to or that leads to the position being played. The position being played stays the same.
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
    return new Summary(count, firstChoices, judged[Judgement.BRILLIANT.ordinal()],
            judged[Judgement.GREAT.ordinal()], judged[Judgement.INACCURACY.ordinal()],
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
    search(engine, 1, millis);
    return new Evaluation(engine.getLastScore(), engine.getLastPrincipalVariation());
  }

  /**
   * Searches the position to look at, until the time is up or the next depth would not finish in
   * time.
   *
   * @param engine The engine to search with.
   * @param lineCount The number of lines to find, no more than there are legal moves.
   * @param millis The most milliseconds to search for.
   * @return The lines of the deepest depth finished, best first.
   */
  private AlphaBeta.Iteration[] search(final AlphaBeta engine, final int lineCount,
                                       final long millis) {
    final AlphaBeta.Iteration[] lines = new AlphaBeta.Iteration[lineCount];
    final long[] lastFinish = new long[1];
    engine.setMultiPv(lineCount);
    engine.setIterationListener(iteration -> {
      lines[iteration.line() - 1] = iteration;
      if (iteration.line() < lineCount) {
        return;
      }
      if (isLastDepth(lastFinish[0], iteration.millis(), millis)) {
        engine.requestStop();
      }
      lastFinish[0] = iteration.millis();
    });
    engine.execute(this.position.copy(), Table.TIME_LIMITED_DEPTH, AlphaBeta.UNLIMITED_NODES,
            millis, millis);
    return lines;
  }

  /**
   * Returns whether a move of the main line is brilliant or great. It searches for the next best
   * move if the move may be one. The position to look at must be the one before the move, and it
   * and the position after the move must have been scored.
   *
   * @param engine The engine to search with.
   * @param millis The most milliseconds to search for.
   * @param index The move's place in the main line, from zero.
   * @return The judgement, or {@code null} if it is neither or the review has been cancelled.
   */
  private Judgement goodJudgement(final AlphaBeta engine, final long millis, final int index) {
    final double before = moverShare(index, index);
    final double after = moverShare(index, index + 1);
    final List<Move> legalMoves = legalMoves(this.position);
    if (this.evaluations[index].variation().length == 0 || legalMoves.size() < 2 ||
            before - after > MOST_GOOD_LOSS || after < LEAST_GOOD_SHARE ||
            Math.abs(this.evaluations[index + 1].whiteScore()) == AlphaBeta.MATE_VALUE) {
      return null;
    }
    final int code = MoveCode.of(this.moves.get(index).getMove());
    final boolean sacrifice = isSacrifice(code, legalMoves);
    final boolean notable = isFirstChoice(index) && !isRecapture(index) &&
            StaticExchangeEvaluator.get().evaluate(this.position, code) < PIECE_MATERIAL;
    engine.clearStopRequest();
    if (!sacrifice && !notable || this.cancelled) {
      return null;
    }
    final AlphaBeta.Iteration[] lines = search(engine, 2, millis);
    final int nextBest = lines[0].principalVariation()[0] == code ? 1 : 0;
    final double next = EnginePanel.whiteShare(lines[nextBest].score());
    if (sacrifice && next < EASY_WIN_SHARE) {
      return Judgement.BRILLIANT;
    }
    return notable && before - next >= LEAST_GREAT_GAIN ? Judgement.GREAT : null;
  }

  /**
   * Returns the legal moves of the side to move.
   *
   * @param board The position.
   * @return The moves.
   */
  private static List<Move> legalMoves(final Board board) {
    final List<Move> legal = new ArrayList<>();
    for (final Move move : board.currentPlayer().getPseudoLegalMoves()) {
      if (board.isLegal(move)) {
        legal.add(move);
      }
    }
    return legal;
  }

  /**
   * Returns whether a move gives up a piece, or a rook for a lesser piece, when another move would
   * not have.
   *
   * @param code The packed move, a legal move of the position to look at.
   * @param legalMoves The legal moves of that position.
   * @return {@code true} if it does.
   */
  private boolean isSacrifice(final int code, final List<Move> legalMoves) {
    boolean givesUp = false;
    boolean avoidable = false;
    for (final Move move : legalMoves) {
      final boolean losesPiece = materialOffered(move) >= PIECE_MATERIAL;
      if (MoveCode.of(move) == code) {
        givesUp = losesPiece;
      } else {
        avoidable |= !losesPiece;
      }
    }
    return givesUp && avoidable;
  }

  /**
   * Returns the most material the opponent can win by capturing a piece other than a pawn after a
   * move, less the material the move captures.
   *
   * @param move A legal move of the position to look at.
   * @return The material, as {@link StaticExchangeEvaluator} counts it.
   */
  private int materialOffered(final Move move) {
    final StaticExchangeEvaluator exchanges = StaticExchangeEvaluator.get();
    final int captured = move.isAttack() ?
            exchanges.getPieceValue(move.getAttackedPiece().getPieceType()) : 0;
    int most = 0;
    this.position.makeMove(move);
    for (final Move reply : legalMoves(this.position)) {
      if (reply.isAttack() &&
              reply.getAttackedPiece().getPieceType() != Piece.PieceType.PAWN) {
        most = Math.max(most, exchanges.evaluate(this.position, reply));
      }
    }
    this.position.unmakeMove();
    return most - captured;
  }

  /**
   * Returns whether a move of the main line captures on the square the move before it captured on.
   *
   * @param index The move's place in the main line, from zero.
   * @return {@code true} if it does.
   */
  private boolean isRecapture(final int index) {
    if (index == 0) {
      return false;
    }
    final Move move = this.moves.get(index).getMove();
    final Move previous = this.moves.get(index - 1).getMove();
    return move.isAttack() && previous.isAttack() &&
            move.getDestinationCoordinate() == previous.getDestinationCoordinate();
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
   * Returns the share of the evaluation bar the player who made a move of the main line has in
   * one of the positions scored.
   *
   * @param index The move's place in the main line, from zero.
   * @param scored The number of moves of the main line before the position.
   * @return The share, from zero to one.
   */
  private double moverShare(final int index, final int scored) {
    final double white = EnginePanel.whiteShare(this.evaluations[scored].whiteScore());
    return isWhiteMove(index) ? white : 1.0 - white;
  }

  /**
   * Returns the judgement of a move of the main line.
   *
   * @param index The move's place in the main line, from zero.
   * @return The judgement, or {@code null} if the move is neither good enough nor weak enough for
   *     one.
   */
  private Judgement judgement(final int index) {
    if (this.goodMoves[index] != null) {
      return this.goodMoves[index];
    }
    if (this.evaluations[index].variation().length == 0 || isFirstChoice(index)) {
      return null;
    }
    final double loss = moverShare(index, index) - moverShare(index, index + 1);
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
      if (judgement != this.goodMoves[index]) {
        this.tree.goTo(move.getParent(), board);
        remark.append(' ').append(addBetterLine(this.evaluations[index].variation(), board))
                .append(" was better.");
      }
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
          final String word = remark.group(1) == null ? remark.group(2) : remark.group(1);
          for (final Judgement judgement : Judgement.values()) {
            if (judgement.word.equals(word)) {
              move.removeGlyph(judgement.glyph);
            }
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

  /** The judgements of moves, best first. */
  private enum Judgement {

    /** A sound sacrifice of a piece. */
    BRILLIANT("Brilliant move", 3, Double.POSITIVE_INFINITY),

    /** The only good move. */
    GREAT("Great move", 1, Double.POSITIVE_INFINITY),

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

    /**
     * The least shift of the bar against its player a move is judged weak for, as a share of the
     * bar's length, or infinity for the judgement of a good move.
     */
    private final double leastLoss;

    /**
     * Creates a judgement.
     *
     * @param word The judgement as written in a comment.
     * @param glyph The code of the glyph that marks the move.
     * @param leastLoss The least shift of the bar a move is judged weak for, as a share of its
     *                  length, or infinity for the judgement of a good move.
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
   * @param brilliants The number judged brilliant.
   * @param greats The number judged great.
   * @param inaccuracies The number judged inaccuracies.
   * @param mistakes The number judged mistakes.
   * @param blunders The number judged blunders.
   */
  record Summary(int moves, int firstChoices, int brilliants, int greats, int inaccuracies,
                 int mistakes, int blunders) {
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
