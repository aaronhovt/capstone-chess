package engine.gui;

import engine.board.Board;
import engine.board.BoardUtils;
import engine.board.FenParser;
import engine.board.Move;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads games in Portable Game Notation in two steps: {@link #readAll} lists the games of a text by
 * their tag pairs and the moves of their main lines as written, and {@link #replay} finds the legal
 * move each move of one of those games names. Comments, side lines, numeric annotation glyphs, move
 * numbers, move marks such as "!" and "?", and check and mate signs are skipped. A game ends at its
 * result, at the tag pairs of the next game, or at the end of the text. A move is matched to a
 * legal move by its parts rather than its exact text, so "0-0" castles, a promotion may leave out
 * "=", an origin may be given that is not needed, and a move may be written from square to
 * square, as "e2e4" or "Ng1-f3".
 *
 * @author Aaron Ho
 */
final class PgnReader {

  /**
   * A move other than castling, by its parts: piece, origin file, origin rank, destination and
   * promotion piece.
   */
  private static final Pattern MOVE =
          Pattern.compile("([KQRBN])?([a-h])?([1-8])?[x:-]?([a-h][1-8])=?([QRBNqrbn])?");

  /** The tokens that end a game's move text. */
  private static final List<String> RESULTS = List.of("1-0", "0-1", "1/2-1/2", "*");

  /** The byte order mark, which some programs put at the start of a text. */
  private static final int BYTE_ORDER_MARK = 0xFEFF;

  /** The character {@link #peek()} returns at the end of the text. */
  private static final int END = -1;

  /**
   * A game as written: its tag pairs and the moves of its main line, which have not been checked.
   *
   * @param tags The tags, by name, in the order written. A game with no Result tag whose moves end
   *             with a result has that result as its Result tag.
   * @param moves The moves as written, in order, without move numbers.
   */
  record GameText(SequencedMap<String, String> tags, List<String> moves) {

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
   * @param start The position the game starts from, which no move has been made on.
   * @param moves The moves of the game's main line, in order, each a legal move of the position
   *              the moves before it reach from the start.
   * @param tags The game's tags, as {@link GameText} holds them.
   */
  record Game(Board start, List<Move> moves, SequencedMap<String, String> tags) {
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
    final List<String> sans = new ArrayList<>();
    String result = null;
    boolean inMoves = false;
    int depth = 0;
    while (true) {
      final int c = peek();
      if (c == END) {
        break;
      }
      if (Character.isWhitespace(c)) {
        take();
      } else if (c == '[') {
        if (inMoves) {
          break;
        }
        take();
        readTag(tags);
      } else if (c == '{') {
        skipPast('}');
      } else if (c == ';' || c == '%') {
        skipPast('\n');
      } else if (c == '(') {
        take();
        depth++;
        inMoves = true;
      } else if (c == ')') {
        take();
        depth = Math.max(0, depth - 1);
      } else if (c == '$') {
        take();
        while (Character.isDigit(peek())) {
          take();
        }
      } else {
        final String token = readToken();
        inMoves = true;
        if (depth > 0 || token.isEmpty()) {
          continue;
        }
        if (RESULTS.contains(token)) {
          result = token;
          break;
        }
        sans.add(token);
      }
    }
    if (tags.isEmpty() && sans.isEmpty()) {
      return null;
    }
    if (result != null) {
      tags.putIfAbsent("Result", result);
    }
    return new GameText(tags, sans);
  }

  /**
   * Finds the start of a game and the legal move each of its moves names. The game starts from
   * the position its FEN tag gives, or the standard position if it has none.
   *
   * @param text The game as written.
   * @return The game.
   * @throws IllegalArgumentException If the game's FEN tag is not valid, or one of its moves
   *     cannot be read, is not legal or could be more than one legal move. The message says which.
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
    final Board position = start.copy();
    final List<Move> moves = new ArrayList<>();
    for (final String san : text.moves()) {
      final Move move = resolve(position, san);
      position.makeMove(move);
      moves.add(move);
    }
    return new Game(start, moves, text.tags());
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
              !move.isCastlingMove() && hasParts(move, parts);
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
   * Returns whether a move has the parts a matched move pattern gives: the piece, pawn if none is
   * given, the origin file and rank where given, the destination, and the promotion piece, which
   * must be given for a promotion and only for one.
   *
   * @param move The move.
   * @param parts The pattern matched against the move as written.
   * @return {@code true} if the move has every part given.
   */
  private static boolean hasParts(final Move move, final Matcher parts) {
    final String piece = parts.group(1) == null ? "P" : parts.group(1);
    final String origin = BoardUtils.squareName(move.getCurrentCoordinate());
    final String promotion = parts.group(5);
    return move.getMovedPiece().getPieceType().toString().equals(piece) &&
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
   * Reads a move, move number or result: the characters up to the next white space or the next
   * character that starts a comment, a side line, an annotation glyph or a tag. A leading move
   * number, with its periods, or a lone run of periods, is dropped.
   *
   * @return The token without its move number, empty if it was only a move number.
   * @throws IOException If the text cannot be read.
   */
  private String readToken() throws IOException {
    final StringBuilder token = new StringBuilder();
    while (peek() != END && !Character.isWhitespace(peek()) && "{}();[]$%".indexOf(peek()) < 0) {
      token.append((char) take());
    }
    final String text = token.toString();
    return RESULTS.contains(text) ? text : text.replaceFirst("^\\d*\\.+", "");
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
