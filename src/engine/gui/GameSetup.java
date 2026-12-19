package engine.gui;

import engine.Alliance;
import engine.player.Player;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.text.ParseException;

/**
 * The Setup Game dialog, which chooses whether a human or the computer plays each side and how
 * long the computer searches: a fixed number of seconds per move, or to a fixed depth. The choices
 * take effect when the dialog is confirmed with OK; cancelling or closing it keeps the previous
 * ones.
 *
 * @author dareTo81
 * @author Aaron Ho
 */
@SuppressWarnings("serial")
final class GameSetup extends JDialog {

  /** The depth the computer searches to until another is chosen. */
  private static final int DEFAULT_SEARCH_DEPTH = 6;

  /** The seconds the computer searches each move for until another time is chosen. */
  private static final double DEFAULT_MOVE_SECONDS = 5.0;

  /** The fewest seconds per move that may be chosen. */
  private static final double MINIMUM_MOVE_SECONDS = 0.1;

  /** The most seconds per move that may be chosen. */
  private static final double MAXIMUM_MOVE_SECONDS = 600.0;

  /** The entries of the search limit choice, the time per move first. */
  private static final String[] LIMIT_CHOICES = { "Time per move", "Fixed depth" };

  /** The index of the fixed depth in {@link #LIMIT_CHOICES}. */
  private static final int DEPTH_CHOICE = 1;

  /** The entries of each side's player choice, the human first. */
  private static final String[] PLAYER_CHOICES = { "Human", "Computer" };

  /** The index of the computer in {@link #PLAYER_CHOICES}. */
  private static final int COMPUTER_CHOICE = 1;

  /** The player choice for White. */
  private final JComboBox<String> whiteChoice = new JComboBox<>(PLAYER_CHOICES);

  /** The player choice for Black. */
  private final JComboBox<String> blackChoice = new JComboBox<>(PLAYER_CHOICES);

  /** The choice between searching for a time per move and searching to a fixed depth. */
  private final JComboBox<String> limitChoice = new JComboBox<>(LIMIT_CHOICES);

  /** The seconds per move choice, in tenths of a second. */
  private final JSpinner secondsChoice = new JSpinner(new SpinnerNumberModel(DEFAULT_MOVE_SECONDS,
          MINIMUM_MOVE_SECONDS, MAXIMUM_MOVE_SECONDS, 0.5));

  /** The search depth choice, from 0 up. */
  private final JSpinner depthChoice = new JSpinner(
          new SpinnerNumberModel(DEFAULT_SEARCH_DEPTH, 0, Integer.MAX_VALUE, 1));

  /** Whether the computer plays White. */
  private boolean whiteIsComputer;

  /** Whether the computer plays Black. */
  private boolean blackIsComputer;

  /** Whether the computer searches to a fixed depth rather than for a time per move. */
  private boolean depthLimited;

  /** The seconds the computer searches each move for when it is not depth limited. */
  private double moveSeconds = DEFAULT_MOVE_SECONDS;

  /** The depth the computer searches to when it is depth limited. */
  private int searchDepth = DEFAULT_SEARCH_DEPTH;

  /**
   * Creates the dialog, hidden, with a human playing both sides and the computer searching for
   * {@link #DEFAULT_MOVE_SECONDS} per move.
   *
   * @param owner The frame the dialog belongs to.
   * @param modal Whether the dialog blocks input to the other windows while it is shown.
   */
  GameSetup(final JFrame owner, final boolean modal) {
    super(owner, "Setup Game", modal);

    final JPanel choices = new JPanel(new GridLayout(0, 2, 8, 4));
    choices.add(new JLabel("White"));
    choices.add(this.whiteChoice);
    choices.add(new JLabel("Black"));
    choices.add(this.blackChoice);
    choices.add(new JLabel("Computer limit"));
    choices.add(this.limitChoice);
    choices.add(new JLabel("Seconds per move"));
    choices.add(this.secondsChoice);
    choices.add(new JLabel("Search depth"));
    choices.add(this.depthChoice);
    this.secondsChoice.setEditor(new JSpinner.NumberEditor(this.secondsChoice, "0.0"));
    this.limitChoice.addActionListener(event -> enableLimitChoice());

    final JButton confirm = new JButton("OK");
    confirm.addActionListener(event -> confirm());
    final JButton cancel = new JButton("Cancel");
    cancel.addActionListener(event -> setVisible(false));
    final JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
    buttons.add(confirm);
    buttons.add(cancel);

    final JPanel content = new JPanel(new BorderLayout(0, 8));
    content.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
    content.add(choices, BorderLayout.CENTER);
    content.add(buttons, BorderLayout.SOUTH);
    setContentPane(content);
    getRootPane().setDefaultButton(confirm);
    pack();
    setLocationRelativeTo(owner);
  }

  /** Shows the dialog with the choices now in effect, and returns once it is closed. */
  void promptUser() {
    this.whiteChoice.setSelectedIndex(this.whiteIsComputer ? COMPUTER_CHOICE : 0);
    this.blackChoice.setSelectedIndex(this.blackIsComputer ? COMPUTER_CHOICE : 0);
    this.limitChoice.setSelectedIndex(this.depthLimited ? DEPTH_CHOICE : 0);
    this.secondsChoice.setValue(this.moveSeconds);
    this.depthChoice.setValue(this.searchDepth);
    enableLimitChoice();
    setVisible(true);
  }

  /** Enables the spinner of the search limit chosen and disables the other. */
  private void enableLimitChoice() {
    final boolean depth = this.limitChoice.getSelectedIndex() == DEPTH_CHOICE;
    this.secondsChoice.setEnabled(!depth);
    this.depthChoice.setEnabled(depth);
  }

  /**
   * Puts the choices shown in the dialog into effect and hides it. A value typed into a spinner
   * that is not a number, or is out of its range, leaves the spinner's last valid value in effect.
   */
  private void confirm() {
    commitTypedValue(this.secondsChoice);
    commitTypedValue(this.depthChoice);
    this.whiteIsComputer = this.whiteChoice.getSelectedIndex() == COMPUTER_CHOICE;
    this.blackIsComputer = this.blackChoice.getSelectedIndex() == COMPUTER_CHOICE;
    this.depthLimited = this.limitChoice.getSelectedIndex() == DEPTH_CHOICE;
    this.moveSeconds = ((Number) this.secondsChoice.getValue()).doubleValue();
    this.searchDepth = (Integer) this.depthChoice.getValue();
    setVisible(false);
  }

  /**
   * Takes the value typed into a spinner as its value, if it is a valid one.
   *
   * @param spinner The spinner.
   */
  private static void commitTypedValue(final JSpinner spinner) {
    try {
      spinner.commitEdit();
    } catch (final ParseException unparsable) {
    }
  }

  /**
   * Returns whether the computer plays the given player's side.
   *
   * @param player The player.
   * @return {@code true} if the computer plays that side, {@code false} if a human does.
   */
  boolean isAIPlayer(final Player player) {
    return player.getAlliance() == Alliance.WHITE ? this.whiteIsComputer : this.blackIsComputer;
  }

  /**
   * Returns whether the computer searches to a fixed depth, given by {@link #getSearchDepth()},
   * rather than for a fixed time per move, given by {@link #getMoveTimeMillis()}.
   *
   * @return {@code true} if the computer searches to a fixed depth.
   */
  boolean isDepthLimited() {
    return this.depthLimited;
  }

  /**
   * Returns the depth the computer searches to when it is depth limited.
   *
   * @return The search depth.
   */
  int getSearchDepth() {
    return this.searchDepth;
  }

  /**
   * Returns the milliseconds the computer searches each move for when it is not depth limited.
   *
   * @return The time per move, at least one millisecond.
   */
  long getMoveTimeMillis() {
    return Math.max(1, Math.round(this.moveSeconds * 1000));
  }
}
