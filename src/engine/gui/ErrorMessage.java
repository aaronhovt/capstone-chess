package engine.gui;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutionException;

/**
 * The message shown when something in the program fails: what could not be done and why, with a
 * button that copies the whole error to the clipboard. One message is shown at a time; an error
 * reported while one is open is not shown. Every error is also printed to {@link System#err}. The
 * messages are shown on the event dispatch thread, and return once they are closed.
 *
 * @author Aaron Ho
 */
final class ErrorMessage {

  /** The title of the messages. */
  private static final String TITLE = "Capstone Chess";

  /** The text of the button that asks for another try. */
  private static final String TRY_AGAIN = "Try again";

  /** The text of the button that closes the message. */
  private static final String CLOSE = "Close";

  /** The most characters on a line of a message. */
  private static final int LINE_LENGTH = 70;

  /** The kinds and places of the unexpected errors shown so far. */
  private static final Set<String> SHOWN_ERRORS = new HashSet<>();

  /** Whether a message is open. */
  private static boolean open;

  /** Not instantiated. */
  private ErrorMessage() {
  }

  /**
   * Shows a message for every error from now on that nothing in the program handles, on any thread,
   * except that an error of the same kind from the same place is shown only once. May be called
   * from any thread.
   */
  static void showUnhandledErrors() {
    Thread.setDefaultUncaughtExceptionHandler((thread, failure) -> {
      if (SwingUtilities.isEventDispatchThread()) {
        showUnhandled(failure);
      } else {
        SwingUtilities.invokeLater(() -> showUnhandled(failure));
      }
    });
  }

  /**
   * Shows a message for an error nothing in the program handled, over the window in use, unless
   * one of the same kind from the same place has been shown.
   *
   * @param failure The error.
   */
  private static void showUnhandled(final Throwable failure) {
    final StackTraceElement[] calls = failure.getStackTrace();
    if (open || !SHOWN_ERRORS.add(failure.getClass().getName() +
            (calls.length == 0 ? "" : calls[0]))) {
      failure.printStackTrace();
      return;
    }
    show(KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow(),
            "Something went wrong.", failure);
  }

  /**
   * Shows a message.
   *
   * @param parent The component to show it over, or {@code null} for the middle of the screen.
   * @param what What could not be done, as a sentence.
   * @param failure The error.
   */
  static void show(final Component parent, final String what, final Throwable failure) {
    ask(parent, what, failure, CLOSE);
  }

  /**
   * Shows a message that offers to try again.
   *
   * @param parent The component to show it over, or {@code null} for the middle of the screen.
   * @param what What could not be done, as a sentence.
   * @param failure The error.
   * @return {@code true} if another try was asked for, {@code false} if the message was closed or
   *     could not be shown because another was open.
   */
  static boolean offerRetry(final Component parent, final String what, final Throwable failure) {
    return TRY_AGAIN.equals(ask(parent, what, failure, TRY_AGAIN, CLOSE));
  }

  /**
   * Prints an error and, unless a message is open, shows one with the given buttons, followed by
   * one that copies the error.
   *
   * @param parent The component to show it over, or {@code null} for the middle of the screen.
   * @param what What could not be done, as a sentence.
   * @param failure The error.
   * @param answers The texts of the buttons that close the message, the default one first.
   * @return The text of the button pressed, or something else if there was none.
   */
  private static Object ask(final Component parent, final String what, final Throwable failure,
                            final String... answers) {
    failure.printStackTrace();
    if (open) {
      return null;
    }
    open = true;
    try {
      final Object[] buttons = new Object[answers.length + 1];
      System.arraycopy(answers, 0, buttons, 0, answers.length);
      buttons[answers.length] = copyButton(what, failure);
      final JOptionPane pane = new JOptionPane(what + "\n" + reason(failure),
              JOptionPane.ERROR_MESSAGE, JOptionPane.DEFAULT_OPTION, null, buttons, answers[0]) {
        @Override
        public int getMaxCharactersPerLineCount() {
          return LINE_LENGTH;
        }
      };
      final JDialog dialog = pane.createDialog(parent, TITLE);
      dialog.setVisible(true);
      dialog.dispose();
      return pane.getValue();
    } finally {
      open = false;
    }
  }

  /**
   * Creates the button that copies an error to the clipboard, and says whether it could.
   *
   * @param what What could not be done.
   * @param failure The error.
   * @return The button.
   */
  private static JButton copyButton(final String what, final Throwable failure) {
    final JButton copy = new JButton("Copy details");
    copy.addActionListener(event -> {
      try {
        Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(details(what, failure)), null);
        copy.setText("Copied");
      } catch (final IllegalStateException unavailable) {
        copy.setText("Not copied");
      }
    });
    return copy;
  }

  /**
   * Returns everything known about an error, for a report of it.
   *
   * @param what What could not be done.
   * @param failure The error.
   * @return What could not be done, the versions of Java and of the system, and the stack trace.
   */
  static String details(final String what, final Throwable failure) {
    final StringWriter text = new StringWriter();
    final PrintWriter lines = new PrintWriter(text);
    lines.println(what);
    lines.println("Java " + System.getProperty("java.version") + ", " +
            System.getProperty("os.name") + " " + System.getProperty("os.version"));
    failure.printStackTrace(lines);
    lines.flush();
    return text.toString();
  }

  /**
   * Returns why something failed.
   *
   * @param failure The error.
   * @return The reason, as a sentence.
   */
  static String reason(final Throwable failure) {
    Throwable cause = failure;
    while (cause.getCause() != null && (cause instanceof ExecutionException ||
            cause instanceof InvocationTargetException || cause instanceof LinkageError)) {
      cause = cause.getCause();
    }
    if (cause instanceof OutOfMemoryError) {
      return "There was not enough memory.";
    }
    if (cause instanceof IllegalStateException && cause.getMessage() != null) {
      return cause.getMessage();
    }
    return "The cause was an error in the program (" + cause.getClass().getSimpleName() + ").";
  }
}
