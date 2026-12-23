package engine.gui;

import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;

/**
 * The look of the panels around the board: light cards with rounded corners and a thin border, on
 * the background of the window.
 *
 * @author Aaron Ho
 */
final class Card {

  /** The colour of the window behind the board and the cards. */
  static final Color BACKGROUND = new Color(0xF5F0E8);

  /** The colour of a card. */
  static final Color FACE = new Color(0xFFFDF9);

  /** The colour of the border of a card. */
  static final Color BORDER = new Color(0xDDD2C2);

  /** The colour of the less important text on a card. */
  static final Color FAINT_TEXT = new Color(0x7A6A5C);

  /** The width and height of the arc of a rounded corner, in pixels. */
  static final int ARC = 16;

  /** Not instantiated. */
  private Card() {
  }

  /**
   * Paints an empty card.
   *
   * @param graphics The graphics context to draw on, which is left as it was.
   * @param width The width of the card, which begins at the left edge of the context.
   * @param height The height of the card, which begins at the top edge of the context.
   */
  static void paint(final Graphics graphics, final int width, final int height) {
    final Graphics2D canvas = smooth(graphics);
    try {
      canvas.setColor(FACE);
      canvas.fill(outline(width, height));
      canvas.setColor(BORDER);
      canvas.draw(outline(width, height));
    } finally {
      canvas.dispose();
    }
  }

  /**
   * Gives a picture that has been painted the corners and the border of a card.
   *
   * @param graphics The graphics context it was painted on, which is left as it was.
   * @param width The width of the picture, which begins at the left edge of the context.
   * @param height The height of the picture, which begins at the top edge of the context.
   */
  static void paintEdge(final Graphics graphics, final int width, final int height) {
    final Graphics2D canvas = smooth(graphics);
    try {
      final Area corners = new Area(
              new Rectangle2D.Double(-1, -1, width + 2.0, height + 2.0));
      corners.subtract(new Area(outline(width, height)));
      canvas.setColor(BACKGROUND);
      canvas.fill(corners);
      canvas.setColor(BORDER);
      canvas.draw(outline(width, height));
    } finally {
      canvas.dispose();
    }
  }

  /**
   * Returns a copy of a graphics context that draws smooth edges.
   *
   * @param graphics The graphics context.
   * @return The copy, for the caller to dispose of.
   */
  private static Graphics2D smooth(final Graphics graphics) {
    final Graphics2D canvas = (Graphics2D) graphics.create();
    canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    canvas.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    return canvas;
  }

  /**
   * Returns the line along the middle of a card's border.
   *
   * @param width The width of the card.
   * @param height The height of the card.
   * @return The outline.
   */
  private static Shape outline(final int width, final int height) {
    return new RoundRectangle2D.Double(0.5, 0.5, width - 1.0, height - 1.0, ARC, ARC);
  }
}
