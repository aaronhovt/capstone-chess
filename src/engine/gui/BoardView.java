package engine.gui;

import engine.board.Board;
import engine.board.BoardUtils;
import engine.board.Move;
import engine.piece.King;
import engine.piece.Piece;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * The chess board as one component. It draws the board as large as the component allows,
 * centred, with the files and ranks named in the frame, the two squares of the last move tinted,
 * the square of the selected piece tinted more strongly, and a red glow under the king of the side
 * to move when it is in check, and reports which square a click lands on. The board can be shown
 * from either side.
 *
 * @author Aaron Ho
 */
@SuppressWarnings("serial")
final class BoardView extends JComponent {

  /** Receives the clicks on the board's squares. */
  @FunctionalInterface
  interface SquareClickListener {

    /**
     * Called on the event dispatch thread when a square is clicked.
     *
     * @param square The square clicked, 0 for a8 through 63 for h1.
     * @param event The click.
     */
    void squareClicked(int square, MouseEvent event);
  }

  /**
   * Where the board lies in the component at its current size.
   *
   * @param left The left edge of the frame.
   * @param top The top edge of the frame.
   * @param frame The width of the frame around the squares.
   * @param square The width and height of a square.
   */
  private record Layout(int left, int top, int frame, int square) {

    /**
     * Returns the left edge of the squares.
     *
     * @return The left edge of the first column.
     */
    int squaresLeft() {
      return this.left + this.frame;
    }

    /**
     * Returns the top edge of the squares.
     *
     * @return The top edge of the first row.
     */
    int squaresTop() {
      return this.top + this.frame;
    }

    /**
     * Returns the width and height of the eight squares of a row or a column together.
     *
     * @return The span of the squares.
     */
    int span() {
      return this.square * BoardUtils.NUM_TILES_PER_ROW;
    }
  }

  /** The size the board asks the window for. */
  private static final Dimension PREFERRED_SIZE = new Dimension(640, 640);

  /** The narrowest the frame around the squares is drawn, in pixels. */
  private static final int MINIMUM_FRAME_WIDTH = 16;

  /** The frame is drawn at least this fraction of the board's width wide. */
  private static final double FRAME_SHARE = 0.032;

  /** The height of the coordinate letters as a fraction of the frame width. */
  private static final double COORDINATE_FONT_SHARE = 0.62;

  /**
   * The directory holding the piece images, on the classpath or else relative to the working
   * directory, one SVG file per side and piece type such as "WN.svg".
   */
  private static final String PIECE_IMAGE_DIRECTORY = "art/simple/";

  /** The colour of the frame around the squares. */
  private static final Color FRAME_COLOR = new Color(0x3A2B22);

  /** The colour of the file letters and rank numbers in the frame. */
  private static final Color COORDINATE_COLOR = new Color(0xD8C6A6);

  /** The colour of the light squares. */
  private static final Color LIGHT_SQUARE_COLOR = new Color(0xEDE0C8);

  /** The colour of the dark squares. */
  private static final Color DARK_SQUARE_COLOR = new Color(0xA67D5D);

  /** The translucent tint laid over the two squares of the last move. */
  private static final Color LAST_MOVE_TINT = new Color(232, 196, 70, 120);

  /** The translucent tint laid over the square of the selected piece. */
  private static final Color SELECTED_TINT = new Color(232, 196, 70, 200);

  /**
   * The colours of the glow under a king in check, from its centre outwards, at the distances
   * {@link #CHECK_GLOW_STOPS} gives.
   */
  private static final Color[] CHECK_GLOW_COLORS = {
      new Color(255, 40, 30, 235), new Color(225, 20, 20, 170), new Color(160, 0, 0, 0) };

  /**
   * The distances from the centre of the glow under a king in check at which its colours
   * {@link #CHECK_GLOW_COLORS} are reached, as fractions of the glow's radius.
   */
  private static final float[] CHECK_GLOW_STOPS = { 0.0f, 0.45f, 1.0f };

  /** The radius of the glow under a king in check, as a fraction of the square's width. */
  private static final float CHECK_GLOW_RADIUS = 0.7f;

  /**
   * The piece images read so far, keyed by SVG file path, with {@code null} for a file that could
   * not be read. Only ever touched on the event dispatch thread.
   */
  private static final Map<String, VectorImage> PIECE_IMAGES = new HashMap<>();

  /** The position shown, or {@code null} before the first one is given. */
  private Board board;

  /** The square tinted as selected, or -1. */
  private int selectedSquare = -1;

  /** The square the last move left, or -1. */
  private int lastMoveOrigin = -1;

  /** The square the last move arrived on, or -1. */
  private int lastMoveDestination = -1;

  /** Whether the board is shown from Black's side. */
  private boolean flipped;

  /**
   * Creates the board view, showing no position until {@link #drawBoard} is called.
   *
   * @param listener The receiver of clicks on the squares.
   */
  BoardView(final SquareClickListener listener) {
    setPreferredSize(PREFERRED_SIZE);
    setFocusable(false);
    addMouseListener(new MouseAdapter() {
      @Override
      public void mouseClicked(final MouseEvent event) {
        final int square = squareAt(event.getPoint());
        if (square >= 0) {
          listener.squareClicked(square, event);
        }
      }
    });
  }

  /**
   * Shows the given position, on the event dispatch thread. May be called from any thread. The
   * view keeps the board and reads it whenever it repaints.
   *
   * @param position The position to show.
   * @param selected The square to tint as selected, or -1 for none.
   * @param lastMove The move that led to the position, whose squares are tinted, or {@code null}
   *     for none.
   */
  void drawBoard(final Board position, final int selected, final Move lastMove) {
    SwingUtilities.invokeLater(() -> {
      this.board = position;
      this.selectedSquare = selected;
      this.lastMoveOrigin = lastMove == null ? -1 : lastMove.getCurrentCoordinate();
      this.lastMoveDestination = lastMove == null ? -1 : lastMove.getDestinationCoordinate();
      repaint();
    });
  }

  /** Turns the board round, to be shown from the other side on the next {@link #drawBoard}. */
  void flip() {
    this.flipped = !this.flipped;
  }

  @Override
  protected void paintComponent(final Graphics graphics) {
    final Layout layout = boardLayout();
    if (layout == null) {
      return;
    }
    final Graphics2D canvas = (Graphics2D) graphics.create();
    try {
      canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
              RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      final int outer = layout.span() + 2 * layout.frame();
      canvas.setColor(FRAME_COLOR);
      canvas.fillRect(layout.left(), layout.top(), outer, outer);
      paintCoordinates(canvas, layout);
      final int checkedKingSquare = checkedKingSquare();
      final int size = layout.square();
      for (int row = 0; row < BoardUtils.NUM_TILES_PER_ROW; row++) {
        for (int column = 0; column < BoardUtils.NUM_TILES_PER_ROW; column++) {
          final int square = squareShownAt(row, column);
          final int x = layout.squaresLeft() + column * size;
          final int y = layout.squaresTop() + row * size;
          canvas.setColor(isLightSquare(square) ? LIGHT_SQUARE_COLOR : DARK_SQUARE_COLOR);
          canvas.fillRect(x, y, size, size);
          if (square == this.lastMoveOrigin || square == this.lastMoveDestination) {
            canvas.setColor(LAST_MOVE_TINT);
            canvas.fillRect(x, y, size, size);
          }
          if (square == this.selectedSquare) {
            canvas.setColor(SELECTED_TINT);
            canvas.fillRect(x, y, size, size);
          }
          if (square == checkedKingSquare) {
            paintCheckGlow(canvas, x, y, size);
          }
          final Piece piece = this.board == null ? null : this.board.getPiece(square);
          final VectorImage image = piece == null ? null : pieceImage(piece);
          if (image != null) {
            image.draw(canvas, x, y, size, size);
          }
        }
      }
    } finally {
      canvas.dispose();
    }
  }

  /**
   * Writes the file letters in the frame below the squares and the rank numbers in the frame to
   * their left, in the order the board is shown from.
   *
   * @param canvas The graphics context to draw on.
   * @param layout Where the board lies.
   */
  private void paintCoordinates(final Graphics2D canvas, final Layout layout) {
    final int fontSize = Math.max(1, (int) Math.round(layout.frame() * COORDINATE_FONT_SHARE));
    canvas.setFont(new Font(Font.SANS_SERIF, Font.BOLD, fontSize));
    canvas.setColor(COORDINATE_COLOR);
    final FontMetrics metrics = canvas.getFontMetrics();
    final int size = layout.square();
    final int lastRow = BoardUtils.NUM_TILES_PER_ROW - 1;
    final int belowSquares = layout.squaresTop() + layout.span();
    for (int index = 0; index < BoardUtils.NUM_TILES_PER_ROW; index++) {
      final String file = fileName(squareShownAt(lastRow, index));
      drawCentred(canvas, metrics, file, layout.squaresLeft() + index * size, belowSquares,
              size, layout.frame());
      final String rank = rankName(squareShownAt(index, 0));
      drawCentred(canvas, metrics, rank, layout.left(), layout.squaresTop() + index * size,
              layout.frame(), size);
    }
  }

  /**
   * Draws text centred in the given rectangle.
   *
   * @param canvas The graphics context to draw on.
   * @param metrics The metrics of the context's font.
   * @param text The text.
   * @param x The left edge of the rectangle.
   * @param y The top edge of the rectangle.
   * @param width The width of the rectangle.
   * @param height The height of the rectangle.
   */
  private static void drawCentred(final Graphics2D canvas, final FontMetrics metrics,
                                  final String text, final int x, final int y, final int width,
                                  final int height) {
    final int textX = x + (width - metrics.stringWidth(text)) / 2;
    final int textY = y + (height - metrics.getHeight()) / 2 + metrics.getAscent();
    canvas.drawString(text, textX, textY);
  }

  /**
   * Paints the glow under a king in check on its square.
   *
   * @param canvas The graphics context to draw on.
   * @param x The left edge of the square.
   * @param y The top edge of the square.
   * @param size The width and height of the square.
   */
  private static void paintCheckGlow(final Graphics2D canvas, final int x, final int y,
                                     final int size) {
    final float centreX = x + size / 2.0f;
    final float centreY = y + size / 2.0f;
    canvas.setPaint(new RadialGradientPaint(centreX, centreY, size * CHECK_GLOW_RADIUS,
            CHECK_GLOW_STOPS, CHECK_GLOW_COLORS));
    canvas.fillRect(x, y, size, size);
  }

  /**
   * Returns the square of the king of the side to move if that side is in check.
   *
   * @return The king's square, or -1 if the side to move is not in check or there is no position.
   */
  private int checkedKingSquare() {
    if (this.board == null || !this.board.currentPlayer().isInCheck()) {
      return -1;
    }
    final King king = this.board.getKing(this.board.currentPlayer().getAlliance());
    return king == null ? -1 : king.getPiecePosition();
  }

  /**
   * Returns where the board lies in the component at its current size: as large as fits, centred.
   *
   * @return The layout, or {@code null} if the component is too small to hold a square.
   */
  private Layout boardLayout() {
    final int side = Math.min(getWidth(), getHeight());
    final int frame = Math.max(MINIMUM_FRAME_WIDTH, (int) (side * FRAME_SHARE));
    final int square = (side - 2 * frame) / BoardUtils.NUM_TILES_PER_ROW;
    if (square <= 0) {
      return null;
    }
    final int outer = square * BoardUtils.NUM_TILES_PER_ROW + 2 * frame;
    return new Layout((getWidth() - outer) / 2, (getHeight() - outer) / 2, frame, square);
  }

  /**
   * Returns the square shown in the given row and column of the view, counted from the top left.
   *
   * @param row The row of the view.
   * @param column The column of the view.
   * @return The square shown there.
   */
  private int squareShownAt(final int row, final int column) {
    final int square = row * BoardUtils.NUM_TILES_PER_ROW + column;
    return this.flipped ? BoardUtils.NUM_TILES - 1 - square : square;
  }

  /**
   * Returns the square under the given point of the component.
   *
   * @param point The point.
   * @return The square, or -1 if the point is on the frame or outside the board.
   */
  private int squareAt(final Point point) {
    final Layout layout = boardLayout();
    if (layout == null) {
      return -1;
    }
    final int x = point.x - layout.squaresLeft();
    final int y = point.y - layout.squaresTop();
    if (x < 0 || y < 0 || x >= layout.span() || y >= layout.span()) {
      return -1;
    }
    return squareShownAt(y / layout.square(), x / layout.square());
  }

  /**
   * Returns whether the given square is a light square.
   *
   * @param square The square.
   * @return {@code true} for a light square, {@code false} for a dark one.
   */
  private static boolean isLightSquare(final int square) {
    return (BoardUtils.rowOf(square) + square) % 2 == 0;
  }

  /**
   * Returns the letter of the given square's file.
   *
   * @param square The square.
   * @return The file letter, "a" through "h".
   */
  private static String fileName(final int square) {
    return String.valueOf((char) ('a' + square % BoardUtils.NUM_TILES_PER_ROW));
  }

  /**
   * Returns the number of the given square's rank.
   *
   * @param square The square.
   * @return The rank number, "1" through "8".
   */
  private static String rankName(final int square) {
    return String.valueOf(BoardUtils.NUM_TILES_PER_ROW - BoardUtils.rowOf(square));
  }

  /**
   * Returns the image of the given piece, reading it from its SVG file the first time it is
   * needed. A file that cannot be read is reported on {@link System#out} once and its piece is not
   * drawn.
   *
   * @param piece The piece.
   * @return The image, or {@code null} if the file could not be read.
   */
  private static VectorImage pieceImage(final Piece piece) {
    final String path = PIECE_IMAGE_DIRECTORY + piece.getPieceAllegiance().toString().charAt(0) +
            piece + ".svg";
    VectorImage image = PIECE_IMAGES.get(path);
    if (image == null && !PIECE_IMAGES.containsKey(path)) {
      try {
        image = readImage(path);
      } catch (final Exception failure) {
        System.out.println("Could not read the piece image " + path + ": " +
                failure.getMessage());
        failure.printStackTrace();
      }
      PIECE_IMAGES.put(path, image);
    }
    return image;
  }

  /**
   * Reads an SVG file from the classpath, or from the working directory if the classpath does not
   * hold it.
   *
   * @param path The file's path, relative to the classpath root and to the working directory.
   * @return The image.
   * @throws Exception If neither place holds a readable SVG file of the supported kind.
   */
  private static VectorImage readImage(final String path) throws Exception {
    try (InputStream resource = BoardView.class.getResourceAsStream("/" + path)) {
      if (resource != null) {
        return VectorImage.read(resource);
      }
    }
    try (InputStream file = Files.newInputStream(Path.of(path))) {
      return VectorImage.read(file);
    }
  }
}
