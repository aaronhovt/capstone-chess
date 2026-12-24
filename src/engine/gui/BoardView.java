package engine.gui;

import engine.Alliance;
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
import java.awt.Image;
import java.awt.Point;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The chess board as one component. It draws the board as large as the component allows, centred,
 * in a frame with rounded corners, with the files and ranks named in the frame, the two squares of
 * the last move tinted, the square of the selected piece tinted more strongly, and a red glow under
 * the king of the side to move when it is in check. It reports clicks on the squares, lets the
 * player drag a piece the listener allows to be picked up and reports where it is dropped, and
 * shows the choice of piece for a promoting pawn over the board. The board can be shown from either
 * side. An evaluation bar beside the board, as tall as the board and as wide as its frame, shows
 * White's share of a score, White's part lying toward White's side of the board; it can be hidden.
 * A best move can be shown as an arrow over the board, hidden along with the evaluation bar or on
 * its own.
 *
 * @author Aaron Ho
 */
@SuppressWarnings("serial")
final class BoardView extends JComponent {

  /**
   * Receives what the player does on the board. Every method is called on the event dispatch
   * thread.
   */
  interface BoardListener {

    /**
     * Returns whether the piece on the given square may be picked up and dragged now.
     *
     * @param square The square pressed, 0 for a8 through 63 for h1.
     * @return {@code true} if the piece there may be dragged.
     */
    boolean canPickUp(int square);

    /**
     * Called when a square is clicked: a mouse button pressed and released on it, with no piece
     * dragged off it in between. A piece picked up and dropped back on its own square counts as a
     * click on that square.
     *
     * @param square The square clicked, 0 for a8 through 63 for h1.
     * @param event The release of the button.
     */
    void squareClicked(int square, MouseEvent event);

    /**
     * Called when a piece picked up from one square is dropped on another square of the board. A
     * piece dropped off the board is put back and reported to no method.
     *
     * @param origin The square the piece was picked up from.
     * @param destination The square it was dropped on.
     */
    void pieceDropped(int origin, int destination);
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

  /** The width of the frame as a fraction of the width of the eight squares of a row. */
  private static final double FRAME_SHARE = 0.034;

  /** The height of the coordinate letters as a fraction of the frame width. */
  private static final double COORDINATE_FONT_SHARE = 0.62;

  /** The widths and heights the program's icon is drawn at, in pixels. */
  private static final int[] ICON_SIZES = { 16, 20, 24, 32, 40, 48, 64, 128, 256 };

  /** The width of the arc of the icon's corners as a fraction of its width. */
  private static final double ICON_CORNER_SHARE = 0.3;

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
   * The pieces a pawn may promote to, in the order the promotion choice shows them, from the
   * promotion square towards the middle of the board.
   */
  private static final Piece.PieceType[] PROMOTION_CHOICES = { Piece.PieceType.QUEEN,
      Piece.PieceType.KNIGHT, Piece.PieceType.ROOK, Piece.PieceType.BISHOP };

  /** The translucent shade laid over the board while the promotion choice is shown. */
  private static final Color PROMOTION_SHADE = new Color(0, 0, 0, 130);

  /** The disc behind each piece of the promotion choice. */
  private static final Color PROMOTION_DISC_COLOR = new Color(0xF4EEE2);

  /** The disc behind the piece of the promotion choice under the mouse. */
  private static final Color PROMOTION_HOVER_DISC_COLOR = new Color(0xEBC75A);

  /** The width of a piece of the promotion choice, as a fraction of the square's width. */
  private static final double PROMOTION_PIECE_SHARE = 0.86;

  /** The colour of White's part of the evaluation bar. */
  private static final Color BAR_WHITE_COLOR = new Color(0xF4EEE2);

  /** The colour of Black's part of the evaluation bar. */
  private static final Color BAR_BLACK_COLOR = new Color(0x2B211B);

  /** The colour of the mark at the middle of the evaluation bar. */
  private static final Color BAR_MIDDLE_COLOR = new Color(0xA67D5D);

  /** The width of the border around the evaluation bar, in pixels. */
  private static final int BAR_BORDER = 2;

  /** The width and height of the arc of the evaluation bar's corners, in pixels. */
  private static final int BAR_ARC = 10;

  /** The colour of the best move arrow. */
  private static final Color ARROW_COLOR = new Color(30, 130, 80, 170);

  /** The width of the best move arrow's shaft, as a fraction of the square's width. */
  private static final double ARROW_SHAFT_SHARE = 0.2;

  /** The width of the best move arrow's head, as a fraction of the square's width. */
  private static final double ARROW_HEAD_WIDTH_SHARE = 0.55;

  /** The length of the best move arrow's head, as a fraction of the square's width. */
  private static final double ARROW_HEAD_LENGTH_SHARE = 0.45;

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

  /** The receiver of what the player does on the board. */
  private final BoardListener listener;

  /**
   * The mouse button held down since it was pressed on the board, or
   * {@link MouseEvent#NOBUTTON} when none is.
   */
  private int heldButton = MouseEvent.NOBUTTON;

  /**
   * The square the held button was pressed on, or -1 if it was pressed off the squares or its
   * release is to be ignored.
   */
  private int pressedSquare = -1;

  /** The square of the piece picked up with the held button, or -1 if none was. */
  private int dragOrigin = -1;

  /**
   * Where the mouse is while a picked-up piece is being dragged, or {@code null} if the mouse has
   * not moved since the piece was picked up.
   */
  private Point dragPoint;

  /** The square of the pawn's promotion while the promotion choice is shown, or -1. */
  private int promotionSquare = -1;

  /** The side whose pawn is promoting while the promotion choice is shown. */
  private Alliance promotionSide;

  /** The receiver of the piece chosen while the promotion choice is shown, or {@code null}. */
  private Consumer<Piece.PieceType> promotionReceiver;

  /** The square of the promotion choice under the mouse, or -1. */
  private int promotionHover = -1;

  /** Whether the evaluation bar is shown. */
  private boolean evaluationShown = true;

  /** White's share of the evaluation bar, from zero to one. */
  private double whiteShare = 0.5;

  /** Whether the best move arrow is shown while the evaluation is shown. */
  private boolean bestMoveShown = true;

  /** The square the best move leaves, or -1 when there is no best move to show. */
  private int bestMoveOrigin = -1;

  /** The square the best move arrives on, or -1 when there is no best move to show. */
  private int bestMoveDestination = -1;

  /**
   * Creates the board view, showing no position until {@link #drawBoard} is called.
   *
   * @param listener The receiver of what the player does on the board.
   */
  BoardView(final BoardListener listener) {
    this.listener = listener;
    setPreferredSize(PREFERRED_SIZE);
    setFocusable(false);
    final MouseAdapter mouse = new MouseAdapter() {
      @Override
      public void mousePressed(final MouseEvent event) {
        buttonPressed(event);
      }

      @Override
      public void mouseDragged(final MouseEvent event) {
        mouseDraggedTo(event.getPoint());
      }

      @Override
      public void mouseReleased(final MouseEvent event) {
        buttonReleased(event);
      }

      @Override
      public void mouseMoved(final MouseEvent event) {
        hoverPromotionChoice(squareAt(event.getPoint()));
      }

      @Override
      public void mouseExited(final MouseEvent event) {
        hoverPromotionChoice(-1);
      }
    };
    addMouseListener(mouse);
    addMouseMotionListener(mouse);
  }

  /**
   * Shows the choice of piece for a promoting pawn over the board, as a column of four pieces
   * running from the promotion square towards the middle of the board. A click on one of them
   * hides the choice and passes its piece type to the receiver; a click anywhere else hides it and
   * passes {@code null}. Until then the board takes no other clicks or drags. Must be called on
   * the event dispatch thread.
   *
   * @param square The square the pawn promotes on, on the first or last rank.
   * @param side The side of the promoting pawn.
   * @param receiver The receiver of the chosen piece type, or of {@code null} if the choice was
   *     dismissed.
   */
  void choosePromotion(final int square, final Alliance side,
                       final Consumer<Piece.PieceType> receiver) {
    this.promotionSquare = square;
    this.promotionSide = side;
    this.promotionReceiver = receiver;
    this.promotionHover = -1;
    repaint();
  }

  /**
   * Hides the promotion choice, if it is shown, without passing anything to its receiver. Must be
   * called on the event dispatch thread.
   */
  void cancelPromotionChoice() {
    if (this.promotionReceiver != null) {
      this.promotionSquare = -1;
      this.promotionSide = null;
      this.promotionReceiver = null;
      this.promotionHover = -1;
      repaint();
    }
  }

  /**
   * Handles a mouse button pressed on the component: with the promotion choice shown, a left
   * press makes or dismisses the choice; otherwise the button is held, and a left press on a piece
   * the listener allows picks it up. A press while another button is held is ignored.
   *
   * @param event The press.
   */
  private void buttonPressed(final MouseEvent event) {
    if (this.heldButton != MouseEvent.NOBUTTON) {
      return;
    }
    final int square = squareAt(event.getPoint());
    if (this.promotionReceiver != null) {
      if (SwingUtilities.isLeftMouseButton(event)) {
        final Consumer<Piece.PieceType> receiver = this.promotionReceiver;
        final Piece.PieceType chosen = promotionChoiceAt(square);
        cancelPromotionChoice();
        receiver.accept(chosen);
      }
      return;
    }
    this.heldButton = event.getButton();
    this.pressedSquare = square;
    if (square >= 0 && SwingUtilities.isLeftMouseButton(event) &&
            this.listener.canPickUp(square)) {
      this.dragOrigin = square;
    }
  }

  /**
   * Moves the picked-up piece, if there is one, to follow the mouse.
   *
   * @param point Where the mouse is.
   */
  private void mouseDraggedTo(final Point point) {
    if (this.dragOrigin >= 0) {
      this.dragPoint = point;
      repaint();
    }
  }

  /**
   * Handles the release of the held mouse button: drops the picked-up piece, if one was dragged
   * off its square, or reports a click if the button is released on the square it was pressed on.
   *
   * @param event The release.
   */
  private void buttonReleased(final MouseEvent event) {
    if (event.getButton() != this.heldButton) {
      return;
    }
    final int square = squareAt(event.getPoint());
    final int origin = this.dragOrigin;
    final int pressed = this.pressedSquare;
    this.heldButton = MouseEvent.NOBUTTON;
    this.pressedSquare = -1;
    this.dragOrigin = -1;
    this.dragPoint = null;
    if (origin >= 0 && square >= 0 && square != origin) {
      this.listener.pieceDropped(origin, square);
    } else if (square >= 0 && square == pressed) {
      this.listener.squareClicked(square, event);
    }
    repaint();
  }

  /**
   * Puts the picked-up piece back on its square, if there is one, and ignores the release of the
   * held mouse button. Must be called on the event dispatch thread.
   */
  void cancelDrag() {
    this.pressedSquare = -1;
    this.dragOrigin = -1;
    this.dragPoint = null;
    repaint();
  }

  /**
   * Marks the piece of the promotion choice on the given square, if there is one, as under the
   * mouse.
   *
   * @param square The square under the mouse, or -1.
   */
  private void hoverPromotionChoice(final int square) {
    final int hover = promotionChoiceAt(square) == null ? -1 : square;
    if (hover != this.promotionHover) {
      this.promotionHover = hover;
      repaint();
    }
  }

  /**
   * Returns the piece type the promotion choice shows on the given square.
   *
   * @param square The square.
   * @return The piece type, or {@code null} if the choice is not shown or does not cover the
   *     square.
   */
  private Piece.PieceType promotionChoiceAt(final int square) {
    if (this.promotionReceiver == null || square < 0) {
      return null;
    }
    for (int index = 0; index < PROMOTION_CHOICES.length; index++) {
      if (promotionChoiceSquare(index) == square) {
        return PROMOTION_CHOICES[index];
      }
    }
    return null;
  }

  /**
   * Returns the square the promotion choice shows the piece at the given index of
   * {@link #PROMOTION_CHOICES} on: the promotion square for the first, then the squares of the
   * same file running towards the middle of the board as it is shown.
   *
   * @param index The index of the piece.
   * @return The square.
   */
  private int promotionChoiceSquare(final int index) {
    final int shown = this.flipped ? BoardUtils.NUM_TILES - 1 - this.promotionSquare :
            this.promotionSquare;
    final int row = shown / BoardUtils.NUM_TILES_PER_ROW;
    final int column = shown % BoardUtils.NUM_TILES_PER_ROW;
    final int choiceRow = row == 0 ? index : row - index;
    return squareShownAt(choiceRow, column);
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

  /**
   * Shows or hides the evaluation bar. The board moves over to make room for it. Must be called on
   * the event dispatch thread.
   *
   * @param shown Whether the bar is shown.
   */
  void setEvaluationShown(final boolean shown) {
    this.evaluationShown = shown;
    revalidate();
    repaint();
  }

  /**
   * Sets White's share of the evaluation bar. Must be called on the event dispatch thread.
   *
   * @param share White's share, from zero to one; values outside that range are clamped to it.
   */
  void showEvaluation(final double share) {
    this.whiteShare = Math.clamp(share, 0.0, 1.0);
    repaint();
  }

  /**
   * Sets the best move shown as an arrow, or removes it. Must be called on the event dispatch
   * thread.
   *
   * @param origin The square the move leaves, or -1 to show no arrow.
   * @param destination The square the move arrives on, or -1 to show no arrow.
   */
  void showBestMove(final int origin, final int destination) {
    this.bestMoveOrigin = origin;
    this.bestMoveDestination = destination;
    repaint();
  }

  /**
   * Shows or hides the best move arrow. It is drawn only while the evaluation bar is shown as
   * well. Must be called on the event dispatch thread.
   *
   * @param shown Whether the arrow is shown.
   */
  void setBestMoveShown(final boolean shown) {
    this.bestMoveShown = shown;
    repaint();
  }

  /**
   * Returns whether the board is shown from Black's side.
   *
   * @return {@code true} if Black's pieces are at the bottom.
   */
  boolean isFlipped() {
    return this.flipped;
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
      canvas.fillRoundRect(layout.left(), layout.top(), outer, outer, Card.ARC, Card.ARC);
      if (this.evaluationShown) {
        paintEvaluationBar(canvas, layout);
      }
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
          final boolean lifted = this.dragPoint != null && square == this.dragOrigin;
          if (square == this.selectedSquare || lifted) {
            canvas.setColor(SELECTED_TINT);
            canvas.fillRect(x, y, size, size);
          }
          if (square == checkedKingSquare) {
            paintCheckGlow(canvas, x, y, size);
          }
          final VectorImage image = lifted ? null : pieceImageOn(square);
          if (image != null) {
            image.draw(canvas, x, y, size, size);
          }
        }
      }
      if (this.evaluationShown && this.bestMoveShown && this.bestMoveOrigin >= 0 &&
              this.bestMoveDestination >= 0) {
        paintBestMoveArrow(canvas, layout);
      }
      if (this.dragPoint != null) {
        final VectorImage dragged = pieceImageOn(this.dragOrigin);
        if (dragged != null) {
          dragged.draw(canvas, this.dragPoint.x - size / 2.0, this.dragPoint.y - size / 2.0,
                  size, size);
        }
      }
      if (this.promotionReceiver != null) {
        paintPromotionChoice(canvas, layout);
      }
    } finally {
      canvas.dispose();
    }
  }

  /**
   * Paints the evaluation bar to the left of the board: a bordered bar as tall as the board, split
   * at White's share, White's part at the bottom unless the board is flipped, with a mark at the
   * middle.
   *
   * @param canvas The graphics context to draw on.
   * @param layout Where the board lies.
   */
  private void paintEvaluationBar(final Graphics2D canvas, final Layout layout) {
    final int outer = layout.span() + 2 * layout.frame();
    final int x = layout.left() - evaluationBarSpace(layout.frame());
    final int width = layout.frame();
    canvas.setColor(FRAME_COLOR);
    canvas.fillRoundRect(x, layout.top(), width, outer, BAR_ARC, BAR_ARC);
    final int innerX = x + BAR_BORDER;
    final int innerTop = layout.top() + BAR_BORDER;
    final int innerWidth = width - 2 * BAR_BORDER;
    final int innerHeight = outer - 2 * BAR_BORDER;
    final int whiteHeight = (int) Math.round(innerHeight * this.whiteShare);
    final int innerArc = BAR_ARC - 2 * BAR_BORDER;
    canvas.setColor(BAR_BLACK_COLOR);
    canvas.fillRoundRect(innerX, innerTop, innerWidth, innerHeight, innerArc, innerArc);
    final Shape clip = canvas.getClip();
    canvas.clipRect(innerX, this.flipped ? innerTop : innerTop + innerHeight - whiteHeight,
            innerWidth, whiteHeight);
    canvas.setColor(BAR_WHITE_COLOR);
    canvas.fillRoundRect(innerX, innerTop, innerWidth, innerHeight, innerArc, innerArc);
    canvas.setClip(clip);
    canvas.setColor(BAR_MIDDLE_COLOR);
    canvas.fillRect(innerX, innerTop + innerHeight / 2 - 1, innerWidth, 2);
  }

  /**
   * Paints the best move arrow: a translucent shaft from the centre of the square the move leaves
   * to a head whose point lies on the centre of the square it arrives on.
   *
   * @param canvas The graphics context to draw on.
   * @param layout Where the board lies.
   */
  private void paintBestMoveArrow(final Graphics2D canvas, final Layout layout) {
    final int size = layout.square();
    final double startX = squareCentreX(layout, this.bestMoveOrigin);
    final double startY = squareCentreY(layout, this.bestMoveOrigin);
    final double endX = squareCentreX(layout, this.bestMoveDestination);
    final double endY = squareCentreY(layout, this.bestMoveDestination);
    final double length = Math.hypot(endX - startX, endY - startY);
    if (length == 0) {
      return;
    }
    final double alongX = (endX - startX) / length;
    final double alongY = (endY - startY) / length;
    final double acrossX = -alongY;
    final double acrossY = alongX;
    final double shaft = size * ARROW_SHAFT_SHARE / 2;
    final double head = size * ARROW_HEAD_WIDTH_SHARE / 2;
    final double headLength = Math.min(size * ARROW_HEAD_LENGTH_SHARE, length);
    final double neckX = endX - alongX * headLength;
    final double neckY = endY - alongY * headLength;
    final Path2D.Double arrow = new Path2D.Double();
    arrow.moveTo(startX + acrossX * shaft, startY + acrossY * shaft);
    arrow.lineTo(neckX + acrossX * shaft, neckY + acrossY * shaft);
    arrow.lineTo(neckX + acrossX * head, neckY + acrossY * head);
    arrow.lineTo(endX, endY);
    arrow.lineTo(neckX - acrossX * head, neckY - acrossY * head);
    arrow.lineTo(neckX - acrossX * shaft, neckY - acrossY * shaft);
    arrow.lineTo(startX - acrossX * shaft, startY - acrossY * shaft);
    arrow.closePath();
    canvas.setColor(ARROW_COLOR);
    canvas.fill(arrow);
  }

  /**
   * Returns the horizontal position of the centre of a square as the board is shown.
   *
   * @param layout Where the board lies.
   * @param square The square.
   * @return The position in pixels.
   */
  private double squareCentreX(final Layout layout, final int square) {
    final int shown = this.flipped ? BoardUtils.NUM_TILES - 1 - square : square;
    return layout.squaresLeft() + (shown % BoardUtils.NUM_TILES_PER_ROW + 0.5) * layout.square();
  }

  /**
   * Returns the vertical position of the centre of a square as the board is shown.
   *
   * @param layout Where the board lies.
   * @param square The square.
   * @return The position in pixels.
   */
  private double squareCentreY(final Layout layout, final int square) {
    final int shown = this.flipped ? BoardUtils.NUM_TILES - 1 - square : square;
    return layout.squaresTop() + (shown / BoardUtils.NUM_TILES_PER_ROW + 0.5) * layout.square();
  }

  /**
   * Returns the room the evaluation bar takes to the left of the board, the bar and the gap
   * between it and the board together, for a board with the given frame width.
   *
   * @param frame The width of the board's frame, in pixels.
   * @return The room in pixels.
   */
  private static int evaluationBarSpace(final int frame) {
    return frame + frame / 2;
  }

  /**
   * Shades the squares and draws the promotion choice over them, each piece on a disc, the one
   * under the mouse on a disc of another colour.
   *
   * @param canvas The graphics context to draw on.
   * @param layout Where the board lies.
   */
  private void paintPromotionChoice(final Graphics2D canvas, final Layout layout) {
    final int size = layout.square();
    canvas.setColor(PROMOTION_SHADE);
    canvas.fillRect(layout.squaresLeft(), layout.squaresTop(), layout.span(), layout.span());
    final double pieceSize = size * PROMOTION_PIECE_SHARE;
    final double inset = (size - pieceSize) / 2.0;
    for (int index = 0; index < PROMOTION_CHOICES.length; index++) {
      final int square = promotionChoiceSquare(index);
      final int shown = this.flipped ? BoardUtils.NUM_TILES - 1 - square : square;
      final int x = layout.squaresLeft() + (shown % BoardUtils.NUM_TILES_PER_ROW) * size;
      final int y = layout.squaresTop() + (shown / BoardUtils.NUM_TILES_PER_ROW) * size;
      canvas.setColor(square == this.promotionHover ? PROMOTION_HOVER_DISC_COLOR :
              PROMOTION_DISC_COLOR);
      canvas.fillOval(x + 1, y + 1, size - 2, size - 2);
      final VectorImage image = pieceImage(this.promotionSide, PROMOTION_CHOICES[index]);
      if (image != null) {
        image.draw(canvas, x + inset, y + inset, pieceSize, pieceSize);
      }
    }
  }

  /**
   * Returns the image of the piece on the given square of the position shown.
   *
   * @param square The square.
   * @return The image, or {@code null} if there is no position, the square is empty or the
   *     piece's image could not be read.
   */
  private VectorImage pieceImageOn(final int square) {
    final Piece piece = this.board == null ? null : this.board.getPiece(square);
    return piece == null ? null : pieceImage(piece.getPieceAllegiance(), piece.getPieceType());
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
   * Returns where the board lies in the component at its current size: as large as fits beside
   * the evaluation bar when the bar is shown, the board and the bar together centred.
   *
   * @return The layout, or {@code null} if the component is too small to hold a square.
   */
  private Layout boardLayout() {
    final int square = squareWithin(getWidth(), getHeight());
    if (square == 0) {
      return null;
    }
    final Dimension size = sizeWith(square);
    return new Layout((getWidth() - size.width) / 2 + size.width - size.height,
            (getHeight() - size.height) / 2, frameWidth(square), square);
  }

  /**
   * Returns the size of the largest board that fits in the given space, together with the
   * evaluation bar when the bar is shown. A component of that size is filled by them.
   *
   * @param width The width of the space.
   * @param height The height of the space.
   * @return The size, empty if the space is too small to hold a square.
   */
  Dimension sizeWithin(final int width, final int height) {
    final int square = squareWithin(width, height);
    return square == 0 ? new Dimension() : sizeWith(square);
  }

  /**
   * Returns the width of a square of the largest board that fits in the given space, together with
   * the evaluation bar when the bar is shown.
   *
   * @param width The width of the space.
   * @param height The height of the space.
   * @return The width of a square, or 0 if the space is too small to hold one.
   */
  private int squareWithin(final int width, final int height) {
    int square = Math.max(0, Math.min(width, height) / BoardUtils.NUM_TILES_PER_ROW);
    while (square > 0 && (sizeWith(square).width > width || sizeWith(square).height > height)) {
      square--;
    }
    return square;
  }

  /**
   * Returns the size of the board, together with the evaluation bar when the bar is shown, for
   * squares of the given width. Its height is the width and the height of the board alone.
   *
   * @param square The width of a square.
   * @return The size.
   */
  private Dimension sizeWith(final int square) {
    final int frame = frameWidth(square);
    final int outer = square * BoardUtils.NUM_TILES_PER_ROW + 2 * frame;
    return new Dimension(outer + (this.evaluationShown ? evaluationBarSpace(frame) : 0), outer);
  }

  /**
   * Returns the width of the frame around squares of the given width.
   *
   * @param square The width of a square.
   * @return The width of the frame.
   */
  private static int frameWidth(final int square) {
    return Math.max(MINIMUM_FRAME_WIDTH,
            (int) (square * BoardUtils.NUM_TILES_PER_ROW * FRAME_SHARE));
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
   * Returns the program's icon, a white knight on a dark square of the board with rounded corners,
   * drawn at each of the sizes Windows shows it in.
   *
   * @return The icon's images, smallest first.
   */
  static List<Image> icon() {
    final VectorImage knight = pieceImage(Alliance.WHITE, Piece.PieceType.KNIGHT);
    final List<Image> images = new ArrayList<>();
    for (final int size : ICON_SIZES) {
      final BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
      final Graphics2D canvas = image.createGraphics();
      canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      canvas.setColor(DARK_SQUARE_COLOR);
      canvas.fill(new RoundRectangle2D.Double(0, 0, size, size, size * ICON_CORNER_SHARE,
              size * ICON_CORNER_SHARE));
      if (knight != null) {
        knight.draw(canvas, 0, 0, size, size);
      }
      canvas.dispose();
      images.add(image);
    }
    return images;
  }

  /**
   * Returns the image of a piece of the given side and type, reading it from its SVG file the
   * first time it is needed. A file that cannot be read is reported on {@link System#out} once and
   * its piece is not drawn.
   *
   * @param side The piece's side.
   * @param type The piece's type.
   * @return The image, or {@code null} if the file could not be read.
   */
  private static VectorImage pieceImage(final Alliance side, final Piece.PieceType type) {
    final String path = PIECE_IMAGE_DIRECTORY + side.toString().charAt(0) + type + ".svg";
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
