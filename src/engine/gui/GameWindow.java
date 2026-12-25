package engine.gui;

import javax.swing.JFrame;
import java.awt.Dimension;

/**
 * The frame of the game window, which the user cannot make smaller than its minimum size at any
 * display scale. On Windows the system holds a window to a size counted in pixels of the screen,
 * while the sizes of a frame are counted in pixels of a screen shown at 100%, so there the minimum
 * size is given to the system multiplied by the display scale.
 * <p>
 * The scale is read when the frame is first shown and when the minimum size is set, so the minimum
 * size must be set again when the display scale changes or the frame moves to a screen of another
 * scale.
 *
 * @author Aaron Ho
 */
@SuppressWarnings("serial")
final class GameWindow extends JFrame {

  /** Whether the system counts the minimum size in pixels of the screen. */
  private static final boolean COUNTS_SCREEN_PIXELS =
          System.getProperty("os.name", "").startsWith("Windows");

  /** Whether the size or place of the frame is being set. */
  private boolean settingBounds;

  /**
   * Creates a frame that is not shown yet.
   *
   * @param title The title of the window.
   */
  GameWindow(final String title) {
    super(title);
  }

  @Override
  public void setBounds(final int x, final int y, final int width, final int height) {
    this.settingBounds = true;
    try {
      super.setBounds(x, y, width, height);
    } finally {
      this.settingBounds = false;
    }
  }

  /**
   * Returns the minimum size. Once one has been set it is, on Windows, in pixels of the screen,
   * except while {@link #setBounds} runs, which needs it in those of the frame.
   *
   * @return The minimum size.
   */
  @Override
  public Dimension getMinimumSize() {
    final Dimension size = super.getMinimumSize();
    if (!COUNTS_SCREEN_PIXELS || this.settingBounds || !isMinimumSizeSet()) {
      return size;
    }
    final double scale = getGraphicsConfiguration().getDefaultTransform().getScaleX();
    return new Dimension((int) Math.ceil(size.width * scale),
            (int) Math.ceil(size.height * scale));
  }
}
