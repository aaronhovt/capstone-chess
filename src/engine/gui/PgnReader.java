package engine.gui;

import engine.board.Board;
import engine.board.BoardUtils;
import engine.board.FenParser;
import engine.board.Move;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads games in Portable Game Notation in two steps: {@link #readAll} lists the games of a text by
 * their tag pairs and their moves, side lines, comments and glyphs as written, and {@link #replay}
 * finds the legal move each move of one of those games names. A comment is on the move before it,
 * or on the game if it comes before the first move, except that a comment that begins a side line
 * comes before that line's first move. White space in a comment is reduced to single spaces. The
 * marks "!", "?", "!!", "??", "!?" and "?!" are read as the glyphs they stand for. Move numbers,
 * other marks, check and mate signs, comments before a tag pair, closing brackets and braces that
 * close nothing, and results with no tag pair or move of their game before them are skipped. A game
 * ends at its result, at the tag pairs of the next game, or at the end of the text. A move is
 * matched to a legal move by its parts rather than its exact text, so "0-0" castles, a promotion
 * may leave out "=", an origin may be given that is not needed, "e.p." may follow a move, joined to
 * it or not, and a move may be written from square to square, with or without its piece, as "e2e4",
 * "g1f3" or "Ng1-f3". So may castling, by the squares the king moves between, if they are at least
 * two files apart.
 *
 * @author Aaron Ho
 */
final class PgnReader {

  /**
   * A move other than "O-O" and "O-O-O", by its parts: piece, origin file, origin rank, destination
   * and promotion piece.
   */
  private static final Pattern MOVE =
          Pattern.compile("([KQRBN])?([a-h])?([1-8])?[x:-]?([a-h][1-8])=?([QRBNqrbn])?");

  /**
   * What is dropped from the start of a token: a move number with its periods, a move number that
   * is the whole token, a run of periods, or "e.p." with any check or mate sign after it.
   */
  private static final Pattern DROPPED = Pattern.compile("^(\\d*\\.+|\\d+$|e\\.p\\.[+#]*)");

  /** The tokens that end a game's move text. */
  private static final List<String> RESULTS = List.of("1-0", "0-1", "1/2-1/2", "*");

  /** The token that begins a side line. */
  private static final String OPENING_BRACKET = "(";

  /** The token that ends a side line. */
  private static final String CLOSING_BRACKET = ")";

  /** The character that begins the token of a comment, before the comment's text. */
  private static final String COMMENT = "{";

  /** The character that begins the token of a glyph, before the glyph's code. */
  private static final String GLYPH = "$";

  /** The highest code of a glyph. */
  private static final int HIGHEST_GLYPH = 255;

  /** The byte order mark, which some programs put at the start of a text. */
  private static final int BYTE_ORDER_MARK = 0xFEFF;

  /** The character {@link #peek()} returns at the end of the text. */
  private static final int END = -1;

  /**
   * A game as written: its tag pairs and its moves, which have not been checked.
   *
   * @param tags The tags, by name, in the order written. A game with no Result tag whose moves end
   *             with a result has that result as its Result tag.
   * @param moves The moves as written, in order, without move numbers, with "(" before the first
   *              move of each side line and ")" after its last, and with each comment after "{" and
   *              each glyph's code after "$" where they stand among the moves.
   * @param mainLineLength The number of moves in the main line.
   */
  record GameText(SequencedMap<String, String> tags, List<String> moves, int mainLineLength) {

    /**
     * Returns the value of a tag.
     *
     * @param name The tag's name.
     * @return The value, or the empty string if the game has no such tag.
     */
    String tag(final String name) {
      return this.tags.getOrDefault(name, "");
    }
  }

  /**
   * The games of a text, from its first.
   *
   * @param games The games, in the order of the text, at least one.
   * @param more Whether the text holds more games than those listed.
   */
  record Listing(List<GameText> games, boolean more) {
  }

  /**
   * A game whose moves have been found legal.
   *
   * @param tree The moves of the game and its side lines, with the position at the end of the main
   *             line as the one being played.
   * @param tags The game's tags, as {@link GameText} holds them.
   * @param problems Why each side line that is not in the tree in full was cut short, in the
   *                 order of the text.
   */
  record Game(MoveTree tree, SequencedMap<String, String> tags, List<String> problems) {
  }

  /**
   * How far a line of a game has been replayed.
   *
   * @param last The last move played in the line, or the move or start it goes on from if none
   *             has been.
   * @param begun Whether a move has been played in the line.
   * @param cut Whether the rest of the line is left out.
   * @param commentsBefore The comments read before the first move of a side line, until that move
   *                       is played.
   */
  private record Line(MoveTree.Node last, boolean begun, boolean cut,
          List<String> commentsBefore) {

    /**
     * Returns a side line, with no moves played, that replaces the last move played in this one.
     *
     * @return The side line, which is left out if the rest of this line is.
     */
    Line sideLine() {
      return new Line(this.begun ? this.last.getParent() : this.last, false, this.cut,
              new ArrayList<>());
    }
  }

  /** The text. */
  private final Reader in;

  /** The next character of the text, {@link #END} at its end, or -2 if not yet read. */
  private int next = -2;

  /**
   * Creates a reader of the given text.
   *
   * @param in The text.
   */
  private PgnReader(final Reader in) {
    this.in = in;
  }

  /**
   * Lists the games of the given text, up to the given number. The text is read to its end, or
   * until a game past that number is found. A byte order mark at its start is skipped.
   *
   * @param in The text.
   * @param limit The most games to list, at least one.
   * @return The games.
   * @throws IOException If the text cannot be read.
   * @throws IllegalArgumentException If the text holds no game, with the message "No game was
   *     found."
   */
  static Listing readAll(final Reader in, final int limit) throws IOException {
    final PgnReader reader = new PgnReader(in);
    if (reader.peek() == BYTE_ORDER_MARK) {
      reader.take();
    }
    final List<GameText> games = new ArrayList<>();
    GameText game = reader.readGame();
    while (game != null) {
      if (games.size() == limit) {
        return new Listing(games, true);
      }
      games.add(game);
      game = reader.readGame();
    }
    if (games.isEmpty()) {
      throw new IllegalArgumentException("No game was found.");
    }
    return new Listing(games, false);
  }

  /**
   * Reads the next game of the text.
   *
   * @return The game, or {@code null} if the rest of the text holds no tag or move.
   * @throws IOException If the text cannot be read.
   */
  private GameText readGame() throws IOException {
    final SequencedMap<String, String> tags = new LinkedHashMap<>();
    final List<String> moves = new ArrayList<>();
    int mainLineLength = 0;
    String result = null;
    boolean inMoves = false;
    int depth = 0;
    while (true) {
      final boolean empty = tags.isEmpty() && mainLineLength == 0;
      final int c = peek();
      if (c == END) {
        break;
      }
      if (Character.isWhitespace(c) || c == '}' || c == ']') {
        take();
      } else if (c == '[') {
        if (inMoves && !empty) {
          break;
        }
        take();
        readTag(tags);
        moves.clear();
        inMoves = false;
        depth = 0;
      } else if (c == '{' || c == ';') {
        readComment(moves);
      } else if (c == '%') {
        skipPast('\n');
      } else if (c == '(') {
        take();
        moves.add(OPENING_BRACKET);
        depth++;
        inMoves = true;
      } else if (c == ')') {
        take();
        if (depth > 0) {
          moves.add(CLOSING_BRACKET);
          depth--;
        }
      } else if (c == '$') {
        readGlyph(moves);
      } else {
        final String token = readToken();
        inMoves = true;
        if (token.isEmpty() || depth > 0 && RESULTS.contains(token)) {
          continue;
        }
        if (RESULTS.contains(token)) {
          if (empty) {
            moves.clear();
            continue;
          }
          result = token;
          break;
        }
        moves.add(token);
        mainLineLength += depth == 0 && !MoveTree.GLYPH_SYMBOLS.contains(token) ? 1 : 0;
      }
    }
    if (tags.isEmpty() && mainLineLength == 0) {
      return null;
    }
    if (result != null) {
      tags.putIfAbsent("Result", result);
    }
    return new GameText(tags, moves, mainLineLength);
  }

  /**
   * Finds the start of a game and the legal move each of its moves names. The game starts from
   * the position its FEN tag gives, or the standard position if it has none. A side line is cut
   * short before a move that cannot be read, is not legal or could be more than one legal move,
   * and before a move that would follow the last move of the main line. The comments of a side line
   * with no moves are put on the move it would replace.
   *
   * @param text The game as written.
   * @return The game.
   * @throws IllegalArgumentException If the game's FEN tag is not valid, or a move of its main
   *     line cannot be read, is not legal or could be more than one legal move. The message says
   *     which.
   */
  static Game replay(final GameText text) {
    final Board start;
    final String fen = text.tags().get("FEN");
    if (fen == null) {
      start = Board.createStandardBoard();
    } else {
      try {
        start = FenParser.parse(fen);
      } catch (final IllegalArgumentException exception) {
        throw new IllegalArgumentException("The FEN tag is not valid: " + exception.getMessage());
      }
    }
    final MoveTree tree = new MoveTree(start);
    final Board position = start.copy();
    final List<String> problems = new ArrayList<>();
    final Deque<Line> outerLines = new ArrayDeque<>();
    Line line = new Line(tree.getStart(), false, false, List.of());
    for (final String token : text.moves()) {
      if (token.equals(OPENING_BRACKET)) {
        outerLines.push(line);
        line = line.sideLine();
      } else if (token.equals(CLOSING_BRACKET)) {
        final Line ended = line;
        line = outerLines.pop();
        ended.commentsBefore().forEach(line.last()::addComment);
      } else if (line.cut()) {
        continue;
      } else if (token.startsWith(COMMENT)) {
        final String comment = token.substring(COMMENT.length());
        if (line.begun() || outerLines.isEmpty()) {
          line.last().addComment(comment);
        } else {
          line.commentsBefore().add(comment);
        }
      } else if (token.startsWith(GLYPH) || MoveTree.GLYPH_SYMBOLS.contains(token)) {
        if (line.begun()) {
          addGlyph(line.last(), token);
        }
      } else {
        tree.goTo(line.last(), position);
        try {
          tree.play(resolve(position, token), position, outerLines.isEmpty());
          final MoveTree.Node played = tree.getPlayed();
          line.commentsBefore().forEach(played::addCommentBefore);
          addGlyph(played, token);
          line = new Line(played, true, false, List.of());
        } catch (final IllegalArgumentException exception) {
          if (outerLines.isEmpty()) {
            throw exception;
          }
          problems.add(exception.getMessage());
          line = new Line(line.last(), line.begun(), true, line.commentsBefore());
        }
      }
    }
    final MoveTree.Node end = outerLines.isEmpty() ? line.last() : outerLines.getLast().last();
    tree.goTo(end, position);
    while (end.getFirstReply() != null) {
      problems.add(describe(position, end.getFirstReply().getNotation()) +
              " comes after the end of the game.");
      tree.remove(end.getFirstReply());
    }
    return new Game(tree, text.tags(), problems);
  }

  /**
   * Adds the glyph a token gives to a move: the one whose code follows "$", or the one whose
   * symbol is at the end of a move as written, before or after any check or mate sign, or is the
   * whole token. Does nothing if there is none.
   *
   * @param node The move.
   * @param token The token.
   */
  private static void addGlyph(final MoveTree.Node node, final String token) {
    if (token.startsWith(GLYPH)) {
      node.addGlyph(Integer.parseInt(token.substring(GLYPH.length())));
      return;
    }
    final StringBuilder symbol = new StringBuilder();
    for (int index = token.length() - 1; index >= 0 && "+#!?".indexOf(token.charAt(index)) >= 0;
            index--) {
      if ("!?".indexOf(token.charAt(index)) >= 0) {
        symbol.insert(0, token.charAt(index));
      }
    }
    final int index = MoveTree.GLYPH_SYMBOLS.indexOf(symbol.toString());
    if (index >= 0) {
      node.addGlyph(index + 1);
    }
  }

  /**
   * Returns the legal move of the side to move that a move as written names.
   *
   * @param position The position the move is played from, which is left as it is.
   * @param written The move as written, with any check or mate sign and move marks.
   * @return The move.
   * @throws IllegalArgumentException If the move cannot be read, names no legal move, or names
   *     more than one.
   */
  static Move resolve(final Board position, final String written) {
    String san = written.replaceAll("[+#!?]+$", "");
    if (san.endsWith("e.p.")) {
      san = san.substring(0, san.length() - 4);
    }
    final String castling = san.replace('0', 'O');
    final Matcher parts = MOVE.matcher(san);
    final boolean castles = castling.equals("O-O") || castling.equals("O-O-O");
    if (!castles && !parts.matches()) {
      throw new IllegalArgumentException(describe(position, written) + " cannot be read.");
    }
    Move found = null;
    int matches = 0;
    for (final Move move : position.currentPlayer().getPseudoLegalMoves()) {
      if (!position.isLegal(move)) {
        continue;
      }
      final boolean named = castles ?
              move.isCastlingMove() && move.toNotation(position).equals(castling) :
              hasParts(move, parts);
      if (named) {
        found = move;
        matches++;
      }
    }
    if (matches == 0) {
      throw new IllegalArgumentException(describe(position, written) + " is not legal.");
    }
    if (matches > 1) {
      throw new IllegalArgumentException(describe(position, written) + " is ambiguous.");
    }
    return found;
  }

  /**
   * Returns whether a move has the parts a matched move pattern gives: the piece, which is a pawn
   * if neither a piece nor a whole origin square is given, the origin file and rank where given,
   * the destination, and the promotion piece, which must be given for a promotion and only for one.
   * A castling move has them only if the whole origin square is given and the king moves at least
   * two files.
   *
   * @param move The move.
   * @param parts The pattern matched against the move as written.
   * @return {@code true} if the move has every part given.
   */
  private static boolean hasParts(final Move move, final Matcher parts) {
    final boolean wholeOrigin = parts.group(2) != null && parts.group(3) != null;
    if (move.isCastlingMove() && (!wholeOrigin ||
            Math.abs(move.getDestinationCoordinate() - move.getCurrentCoordinate()) < 2)) {
      return false;
    }
    final String piece = parts.group(1) == null ? "P" : parts.group(1);
    final String origin = BoardUtils.squareName(move.getCurrentCoordinate());
    final String promotion = parts.group(5);
    return (parts.group(1) == null && wholeOrigin ||
                    move.getMovedPiece().getPieceType().toString().equals(piece)) &&
            (parts.group(2) == null || parts.group(2).charAt(0) == origin.charAt(0)) &&
            (parts.group(3) == null || parts.group(3).charAt(0) == origin.charAt(1)) &&
            BoardUtils.squareName(move.getDestinationCoordinate()).equals(parts.group(4)) &&
            (move.getPromotionPiece() == null ? promotion == null : promotion != null &&
                    move.getPromotionPiece().getPieceType().toString()
                            .equalsIgnoreCase(promotion));
  }

  /**
   * Returns a move as written, led by its move number, as "Move 23... Nxe5".
   *
   * @param position The position the move is played from.
   * @param written The move as written.
   * @return The description.
   */
  private static String describe(final Board position, final String written) {
    final int ply = position.getPlyCount();
    return "Move " + (ply / 2 + 1) + (ply % 2 == 0 ? ". " : "... ") + written;
  }

  /**
   * Reads a tag pair, after its opening bracket, to its closing bracket, and records it. A tag
   * with no name or no quoted value is ignored.
   *
   * @param tags The tags read so far, by name.
   * @throws IOException If the text cannot be read.
   */
  private void readTag(final SequencedMap<String, String> tags) throws IOException {
    final StringBuilder name = new StringBuilder();
    while (peek() != END && peek() != '"' && peek() != ']' && !Character.isWhitespace(peek())) {
      name.append((char) take());
    }
    while (peek() != END && peek() != '"' && peek() != ']') {
      take();
    }
    if (peek() != '"') {
      skipPast(']');
      return;
    }
    take();
    final StringBuilder value = new StringBuilder();
    while (peek() != END && peek() != '"') {
      int c = take();
      if (c == '\\' && peek() != END) {
        c = take();
      }
      value.append((char) c);
    }
    skipPast(']');
    if (!name.isEmpty()) {
      tags.put(name.toString(), value.toString());
    }
  }

  /**
   * Reads a comment, from an opening brace to the closing one or from a semicolon to the end of
   * the line, and records its text. Braces in a comment that ends with its line are recorded as
   * brackets. A comment with no text, or with no closing brace before the end of the text, is not
   * recorded.
   *
   * @param moves The tokens of the game read so far, which the comment is added to.
   * @throws IOException If the text cannot be read.
   */
  private void readComment(final List<String> moves) throws IOException {
    final boolean braced = take() == '{';
    final int last = braced ? '}' : '\n';
    final StringBuilder text = new StringBuilder();
    while (peek() != END && peek() != last) {
      text.append((char) take());
    }
    final boolean ended = take() == last || !braced;
    String comment = text.toString().strip().replaceAll("\\s+", " ");
    if (!braced) {
      comment = comment.replace('{', '(').replace('}', ')');
    }
    if (ended && !comment.isEmpty()) {
      moves.add(COMMENT + comment);
    }
  }

  /**
   * Reads a glyph, a dollar sign and its code, and records its code. A glyph with no code or one
   * above {@value #HIGHEST_GLYPH} is not recorded.
   *
   * @param moves The tokens of the game read so far, which the glyph is added to.
   * @throws IOException If the text cannot be read.
   */
  private void readGlyph(final List<String> moves) throws IOException {
    take();
    int code = -1;
    while (peek() >= '0' && peek() <= '9') {
      code = Math.min(HIGHEST_GLYPH + 1, Math.max(code, 0) * 10 + take() - '0');
    }
    if (code >= 0 && code <= HIGHEST_GLYPH) {
      moves.add(GLYPH + code);
    }
  }

  /**
   * Reads a move, move number or result: the characters up to the next white space or the next
   * character that starts a comment, a side line, an annotation glyph or a tag. What
   * {@link #DROPPED} describes is dropped from its start.
   *
   * @return The rest of the token, empty if all of it was dropped.
   * @throws IOException If the text cannot be read.
   */
  private String readToken() throws IOException {
    final StringBuilder token = new StringBuilder();
    while (peek() != END && !Character.isWhitespace(peek()) && "{}();[]$%".indexOf(peek()) < 0) {
      token.append((char) take());
    }
    final String text = token.toString();
    return RESULTS.contains(text) ? text : DROPPED.matcher(text).replaceFirst("");
  }

  /**
   * Skips characters up to and including the given one, or to the end of the text.
   *
   * @param last The character.
   * @throws IOException If the text cannot be read.
   */
  private void skipPast(final char last) throws IOException {
    int c;
    do {
      c = take();
    } while (c != END && c != last);
  }

  /**
   * Returns the next character of the text without consuming it.
   *
   * @return The character, or {@link #END} at the end of the text.
   * @throws IOException If the text cannot be read.
   */
  private int peek() throws IOException {
    if (this.next == -2) {
      this.next = this.in.read();
    }
    return this.next;
  }

  /**
   * Consumes and returns the next character of the text.
   *
   * @return The character, or {@link #END} at the end of the text.
   * @throws IOException If the text cannot be read.
   */
  private int take() throws IOException {
    final int c = peek();
    this.next = -2;
    return c;
  }
}
