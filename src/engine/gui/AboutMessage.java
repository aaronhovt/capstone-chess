package engine.gui;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ImageIcon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Font;
import java.awt.Image;
import java.awt.image.BaseMultiResolutionImage;
import java.io.IOException;
import java.net.URI;

/**
 * The message that says what the program is: its version, its copyright and licence, whose work it
 * uses and where its source code is, with a button that opens that page in the browser.
 *
 * @author Aaron Ho
 */
final class AboutMessage {

  /** The title of the message. */
  private static final String TITLE = "About Capstone Chess";

  /** The page of the source code, without its scheme. */
  private static final String PAGE = "github.com/aaronhovt/capstone-chess";

  /** The text of the button that opens the page. */
  private static final String OPEN_PAGE = "Open GitHub page";

  /** The text of the button that closes the message. */
  private static final String CLOSE = "Close";

  /** The width and height the program's icon is shown at, in pixels. */
  private static final int ICON_SIZE = 64;

  /** The space between two groups of lines, in pixels. */
  private static final int GAP = 12;

  /** Not instantiated. */
  private AboutMessage() {
  }

  /**
   * Shows the message and returns once it is closed.
   *
   * @param parent The component to show it over.
   */
  static void show(final Component parent) {
    final Object[] buttons = { CLOSE, OPEN_PAGE };
    final int pressed = JOptionPane.showOptionDialog(parent, contents(), TITLE,
            JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, buttons, CLOSE);
    if (pressed >= 0 && buttons[pressed].equals(OPEN_PAGE)) {
      openPage(parent);
    }
  }

  /**
   * Creates the contents of the message, each line centred.
   *
   * @return The contents.
   */
  static JComponent contents() {
    final JPanel pane = new JPanel();
    pane.setLayout(new BoxLayout(pane, BoxLayout.Y_AXIS));
    pane.add(centred(new JLabel(new ImageIcon(new BaseMultiResolutionImage(
            BoardView.icon().stream().filter(image -> image.getWidth(null) >= ICON_SIZE)
                    .toArray(Image[]::new))))));
    pane.add(Box.createVerticalStrut(GAP));
    final JLabel name = new JLabel("Capstone Chess");
    name.setFont(name.getFont().deriveFont(Font.BOLD, name.getFont().getSize2D() * 1.5f));
    pane.add(centred(name));
    final String version = AboutMessage.class.getPackage().getImplementationVersion();
    if (version != null) {
      pane.add(centred(new JLabel("Version " + version)));
    }
    addGroup(pane, "Copyright \u00a9 2023-2026 Aaron Ho", "Free software under the MIT License");
    addGroup(pane, "Based in part on BlackWidow Chess by Amir Afghani",
            "Chess pieces drawn by Cburnett, used under the 3-clause BSD License");
    addGroup(pane, PAGE);
    pane.add(Box.createVerticalStrut(GAP));
    return pane;
  }

  /**
   * Adds lines of text under the others, with a space above them.
   *
   * @param pane The contents to add them to.
   * @param lines The lines.
   */
  private static void addGroup(final JPanel pane, final String... lines) {
    pane.add(Box.createVerticalStrut(GAP));
    for (final String line : lines) {
      pane.add(centred(new JLabel(line)));
    }
  }

  /**
   * Centres a label in the contents.
   *
   * @param label The label.
   * @return The label.
   */
  private static JLabel centred(final JLabel label) {
    label.setAlignmentX(Component.CENTER_ALIGNMENT);
    return label;
  }

  /**
   * Opens the page of the source code in the browser. If it cannot be opened, that is reported with
   * its address.
   *
   * @param parent The component to show the report over.
   */
  private static void openPage(final Component parent) {
    try {
      Desktop.getDesktop().browse(URI.create("https://" + PAGE));
    } catch (final IOException | UnsupportedOperationException exception) {
      JOptionPane.showMessageDialog(parent, "The browser could not be opened. The address is\n" +
              PAGE, TITLE, JOptionPane.ERROR_MESSAGE);
    }
  }
}
