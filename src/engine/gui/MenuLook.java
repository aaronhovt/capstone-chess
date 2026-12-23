package engine.gui;

import javax.swing.Icon;
import javax.swing.JPopupMenu;
import javax.swing.JSeparator;
import javax.swing.UIManager;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;

/**
 * The spacing of the menus under the look of Windows: a menu whose items cannot be checked has no
 * room for check marks at its left, and the groups of a menu are divided by a thin line. Under
 * another look the menus keep the spacing and the lines of that look.
 *
 * @author Aaron Ho
 */
final class MenuLook {

  /** The identifier of the look of Windows. */
  private static final String WINDOWS_ID = "Windows";

  /** The kinds of menu items, as their settings are named. */
  private static final String[] ITEM_KINDS =
      { "MenuItem", "Menu", "CheckBoxMenuItem", "RadioButtonMenuItem" };

  /** The kinds of menu items that cannot be checked. */
  private static final String[] PLAIN_ITEM_KINDS = { "MenuItem", "Menu" };

  /** The space between a check mark and the text, in pixels. */
  private static final int CHECK_GAP = 2;

  /** The colour of the line between two groups. */
  private static final Color DIVIDER_COLOR = new Color(0xD7D7D7);

  /** The height of the space that holds the line between two groups, in pixels. */
  private static final int DIVIDER_HEIGHT = 9;

  /** The space between the line and the sides of the menu, in pixels. */
  private static final int DIVIDER_INSET = 10;

  /** Not instantiated. */
  private MenuLook() {
  }

  /**
   * Closes up the space at the left of the menus created from now on. The look of Windows must be
   * in use.
   */
  static void closeUp() {
    for (final String kind : ITEM_KINDS) {
      UIManager.put(kind + ".minimumTextOffset", 0);
      UIManager.put(kind + ".checkIconOffset", 0);
      UIManager.put(kind + ".afterCheckIconGap", CHECK_GAP);
    }
    final Icon check = UIManager.getIcon("CheckBoxMenuItem.checkIcon");
    final Icon none = new NoIcon(check == null ? 0 : check.getIconHeight());
    for (final String kind : PLAIN_ITEM_KINDS) {
      UIManager.getLookAndFeelDefaults().remove(kind + ".checkIconFactory");
      UIManager.put(kind + ".checkIcon", none);
    }
  }

  /**
   * Creates a line to put between two groups of a menu.
   *
   * @return The line.
   */
  static JSeparator divider() {
    return WINDOWS_ID.equals(UIManager.getLookAndFeel().getID()) ? new Divider() :
            new JPopupMenu.Separator();
  }

  /**
   * An icon that shows nothing and has no width, which keeps an item as high as one that can be
   * checked.
   *
   * @param height The height, in pixels.
   */
  private record NoIcon(int height) implements Icon {

    @Override
    public void paintIcon(final Component component, final Graphics graphics, final int x,
                          final int y) {
    }

    @Override
    public int getIconWidth() {
      return 0;
    }

    @Override
    public int getIconHeight() {
      return this.height;
    }
  }

  /** A thin line with the same space above and below it. */
  @SuppressWarnings("serial")
  private static final class Divider extends JPopupMenu.Separator {

    /** Creates the line. */
    private Divider() {
    }

    @Override
    public Dimension getPreferredSize() {
      return new Dimension(2 * DIVIDER_INSET, DIVIDER_HEIGHT);
    }

    @Override
    protected void paintComponent(final Graphics graphics) {
      graphics.setColor(DIVIDER_COLOR);
      graphics.fillRect(DIVIDER_INSET, DIVIDER_HEIGHT / 2, getWidth() - 2 * DIVIDER_INSET, 1);
    }
  }
}
