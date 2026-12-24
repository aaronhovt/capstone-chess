package engine.gui;

import engine.board.Board;
import engine.board.BoardUtils;
import engine.board.Move;
import engine.board.MoveCode;
import engine.board.MoveGenerator;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

/**
 * The moves the computer knows for the opening, from the lines of the opening book. They are kept by
 * position, so a position is known whichever order of moves led to it, with the number of lines that
 * play each move there.
 * <p>
 * Each line of the book starts from the standard position and gives its moves in long algebraic
 * notation, separated by spaces and ended by a tab. Blank lines and lines beginning with a hash are
 * ignored.
 *
 * @author Aaron Ho
 */
final class OpeningMoves {

  /** The path of the book, relative to the classpath root and to the working directory. */
  private static final String PATH = "book/openings.txt";

  /** The least percentage of a position's lines that must play a move for it to be chosen. */
  private static final int LEAST_PERCENT = 1;

  /**
   * The moves known in each position, by its Zobrist hash: each packed move followed by the number
   * of lines that play it.
   */
  private final Map<Long, int[]> movesByPosition = new HashMap<>();

  /**
   * Creates the moves of the given lines. A line is used up to its first move that is not legal.
   *
   * @param lines The moves of each line.
   */
  private OpeningMoves(final List<String> lines) {
    final Board board = Board.createStandardBoard();
    final List<Long> positions = new ArrayList<>();
    final List<Integer> played = new ArrayList<>();
    String[] previous = {};
    for (final String line : lines.stream().sorted().toList()) {
      final String[] names = line.split(" ");
      final int differs = Arrays.mismatch(names, previous);
      final int shared = Math.min(played.size(), differs < 0 ? names.length : differs);
      while (played.size() > shared) {
        board.unmakeMove(played.removeLast().intValue());
        positions.removeLast();
      }
      for (int index = shared; index < names.length; index++) {
        final int move = legalMove(board, names[index]);
        if (move == MoveCode.NONE) {
          break;
        }
        positions.add(board.getZobristHash());
        played.add(move);
        board.makeMove(move);
      }
      for (int index = 0; index < played.size(); index++) {
        count(positions.get(index), played.get(index));
      }
      previous = names;
    }
  }

  /**
   * Reads the book from the classpath, or from the working directory if the classpath does not hold
   * it. If it cannot be read, that is reported on {@link System#out} and no move is known.
   *
   * @return The moves of the book.
   */
  static OpeningMoves read() {
    final List<String> lines = new ArrayList<>();
    try (InputStream resource = OpeningMoves.class.getResourceAsStream("/" + PATH);
         InputStream book = resource == null ? Files.newInputStream(Path.of(PATH)) : resource;
         BufferedReader reader =
                 new BufferedReader(new InputStreamReader(book, StandardCharsets.UTF_8))) {
      for (String line = reader.readLine(); line != null; line = reader.readLine()) {
        if (!line.isBlank() && !line.startsWith("#")) {
          lines.add(line.split("\t", 2)[0]);
        }
      }
    } catch (final IOException exception) {
      System.out.println("Could not read the opening book: " + exception);
      lines.clear();
    }
    return new OpeningMoves(lines);
  }

  /**
   * Chooses a move at random from those known in a position, each as likely as the share of the
   * position's lines that play it. A move that fewer than {@value #LEAST_PERCENT} percent of them
   * play is not chosen.
   *
   * @param position The position, which is left as it is.
   * @param random The source of the random choice.
   * @return The move, legal in the position, or {@code null} if none is known there.
   */
  Move choose(final Board position, final RandomGenerator random) {
    final int[] known = this.movesByPosition.get(position.getZobristHash());
    if (known == null) {
      return null;
    }
    int lines = 0;
    for (int index = 1; index < known.length; index += 2) {
      lines += known[index];
    }
    final int least = Math.ceilDiv(lines * LEAST_PERCENT, 100);
    int common = 0;
    for (int index = 1; index < known.length; index += 2) {
      common += known[index] >= least ? known[index] : 0;
    }
    int remaining = random.nextInt(common);
    for (int index = 0; index < known.length; index += 2) {
      if (known[index + 1] < least) {
        continue;
      }
      remaining -= known[index + 1];
      if (remaining < 0) {
        return Table.legalMove(position, known[index]);
      }
    }
    throw new AssertionError("No move was chosen");
  }

  /**
   * Counts a line that plays the given move in the given position.
   *
   * @param position The position's Zobrist hash.
   * @param move The packed move.
   */
  private void count(final long position, final int move) {
    final int[] known = this.movesByPosition.getOrDefault(position, new int[0]);
    for (int index = 0; index < known.length; index += 2) {
      if (known[index] == move) {
        known[index + 1]++;
        return;
      }
    }
    final int[] extended = Arrays.copyOf(known, known.length + 2);
    extended[known.length] = move;
    extended[known.length + 1] = 1;
    this.movesByPosition.put(position, extended);
  }

  /**
   * Returns the legal move of the side to move that long algebraic notation names. A promotion is
   * not found.
   *
   * @param board The position.
   * @param name The move's notation, as "g1f3", or "e1g1" for castling.
   * @return The packed move, or {@link MoveCode#NONE} if it names no legal move.
   */
  private static int legalMove(final Board board, final String name) {
    if (name.length() != 4) {
      return MoveCode.NONE;
    }
    final int origin = BoardUtils.squareOf(name.substring(0, 2));
    final int destination = BoardUtils.squareOf(name.substring(2));
    if (origin < 0 || destination < 0) {
      return MoveCode.NONE;
    }
    final int[] moves = new int[MoveGenerator.MAX_MOVES];
    final int count = MoveGenerator.generateFrom(board, board.currentPlayer().getAlliance(),
            origin, moves);
    for (int index = 0; index < count; index++) {
      if (MoveCode.origin(moves[index]) == origin &&
              MoveCode.destination(moves[index]) == destination &&
              MoveCode.promotionType(moves[index]) == null && board.isLegal(moves[index])) {
        return moves[index];
      }
    }
    return MoveCode.NONE;
  }
}
