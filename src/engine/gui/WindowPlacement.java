package engine.gui;

import javax.swing.JFrame;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

/**
 * The size and place of the game window on the screen, kept in the settings when the window is
 * closed and given back to it in the next run. The window is maximized until it has been closed
 * otherwise. Its size and place while it is not maximized are kept as well, so it returns to them
 * when it is restored.
 *
 * @author Aaron Ho
 */
final class WindowPlacement {

  /** The settings key of the left edge of the window. */
  private static final String X_KEY = "window-x";

  /** The settings key of the top edge of the window. */
  private static final String Y_KEY = "window-y";

  /** The settings key of the width of the window. */
  private static final String WIDTH_KEY = "window-width";

  /** The settings key of the height of the window. */
  private static final String HEIGHT_KEY = "window-height";

  /** The settings key of whether the window is maximized. */
  private static final String MAXIMIZED_KEY = "window-maximized";

  /** The size of the window, while it is not maximized, until it is given another. */
  private static final Dimension DEFAULT_SIZE = new Dimension(1100, 820);

  /**
   * The smallest size the window can be given on a screen that has room for it, at which the
   * clocks, the graph and a few rows of the move list fit beside the board.
   */
  private static final Dimension MINIMUM_SIZE = new Dimension(700, 540);

  /** The height of the strip at the top of the window by which it can be moved. */
  private static final int TITLE_BAR_HEIGHT = 30;

  /** The least width of that strip that must be on a screen for a kept place to be used. */
  private static final int VISIBLE_WIDTH = 120;

  /** The window. */
  private final JFrame frame;

  /** The settings the size and place are kept in. */
  private final Settings settings;

  /** The size and place of the window while it is not maximized. */
  private Rectangle normalBounds;

  /**
   * Gives a window that has not been shown yet its smallest size and the size and place the
   * settings hold, and keeps them there when it is closed. The smallest size is set again when the
   * window moves to another screen or the display scale changes.
   *
   * @param frame The window.
   * @param settings The settings.
   */
  WindowPlacement(final JFrame frame, final Settings settings) {
    this.frame = frame;
    this.settings = settings;
    this.normalBounds = keptBounds();
    limitSize();
    frame.setBounds(this.normalBounds);
    if (settings.getBoolean(MAXIMIZED_KEY, true)) {
      frame.setExtendedState(JFrame.MAXIMIZED_BOTH);
    }
    frame.addPropertyChangeListener("graphicsConfiguration",
            event -> EventQueue.invokeLater(this::limitSize));
    frame.addComponentListener(new ComponentAdapter() {
      @Override
      public void componentMoved(final ComponentEvent event) {
        noteBounds();
      }

      @Override
      public void componentResized(final ComponentEvent event) {
        noteBounds();
      }
    });
    frame.addWindowListener(new WindowAdapter() {
      @Override
      public void windowClosing(final WindowEvent event) {
        keep();
      }
    });
  }

  /**
   * Gives the window {@link #MINIMUM_SIZE} as its smallest size, or the part of its screen it can
   * use where that is smaller.
   */
  private void limitSize() {
    final Rectangle screen = usableBounds(this.frame.getGraphicsConfiguration());
    this.frame.setMinimumSize(new Dimension(Math.min(MINIMUM_SIZE.width, screen.width),
            Math.min(MINIMUM_SIZE.height, screen.height)));
  }

  /** Notes the size and place of the window, unless it is maximized or minimized. */
  private void noteBounds() {
    if (this.frame.getExtendedState() == JFrame.NORMAL) {
      this.normalBounds = this.frame.getBounds();
    }
  }

  /** Keeps the size and place of the window in the settings. */
  private void keep() {
    this.settings.put(X_KEY, this.normalBounds.x);
    this.settings.put(Y_KEY, this.normalBounds.y);
    this.settings.put(WIDTH_KEY, this.normalBounds.width);
    this.settings.put(HEIGHT_KEY, this.normalBounds.height);
    this.settings.put(MAXIMIZED_KEY,
            (this.frame.getExtendedState() & JFrame.MAXIMIZED_BOTH) == JFrame.MAXIMIZED_BOTH);
  }

  /**
   * Returns the size and place the settings hold for the window while it is not maximized, or
   * {@link #defaultBounds} if they hold none or it could not be moved from there, as when the
   * screen it was on is gone.
   *
   * @return The size and place.
   */
  private Rectangle keptBounds() {
    final int width = this.settings.getInt(WIDTH_KEY, 0, MINIMUM_SIZE.width, Short.MAX_VALUE);
    final int height = this.settings.getInt(HEIGHT_KEY, 0, MINIMUM_SIZE.height, Short.MAX_VALUE);
    final Rectangle kept = new Rectangle(
            this.settings.getInt(X_KEY, 0, Short.MIN_VALUE, Short.MAX_VALUE),
            this.settings.getInt(Y_KEY, 0, Short.MIN_VALUE, Short.MAX_VALUE), width, height);
    if (width > 0 && height > 0) {
      final Rectangle titleBar = new Rectangle(kept.x, kept.y, kept.width, TITLE_BAR_HEIGHT);
      for (final GraphicsDevice screen :
              GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
        final Rectangle visible =
                usableBounds(screen.getDefaultConfiguration()).intersection(titleBar);
        if (visible.width >= VISIBLE_WIDTH && visible.height >= TITLE_BAR_HEIGHT / 2) {
          return kept;
        }
      }
    }
    return defaultBounds();
  }

  /**
   * Returns the size and place of the window until it is given others: {@link #DEFAULT_SIZE}, or
   * less where the main screen is smaller, in the middle of that screen.
   *
   * @return The size and place.
   */
  private static Rectangle defaultBounds() {
    final Rectangle screen = usableBounds(GraphicsEnvironment.getLocalGraphicsEnvironment()
            .getDefaultScreenDevice().getDefaultConfiguration());
    final int width = Math.min(DEFAULT_SIZE.width, screen.width);
    final int height = Math.min(DEFAULT_SIZE.height, screen.height);
    return new Rectangle(screen.x + (screen.width - width) / 2,
            screen.y + (screen.height - height) / 2, width, height);
  }

  /**
   * Returns the part of a screen that the taskbar and the like leave free.
   *
   * @param screen The screen.
   * @return The part, in the coordinates windows are placed in.
   */
  private static Rectangle usableBounds(final GraphicsConfiguration screen) {
    final Rectangle bounds = screen.getBounds();
    final Insets taken = Toolkit.getDefaultToolkit().getScreenInsets(screen);
    return new Rectangle(bounds.x + taken.left, bounds.y + taken.top,
            bounds.width - taken.left - taken.right, bounds.height - taken.top - taken.bottom);
  }
}
