package engine.gui;

import engine.Alliance;
import engine.player.Player;
import engine.search.SkillLevel;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.KeyStroke;
import javax.swing.SpinnerNumberModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.event.KeyEvent;
import java.text.ParseException;

/**
 * The dialog of New Game and Setup Game, which chooses whether a human or the computer plays each
 * side, how strongly the computer plays and the time control: a fixed number of seconds for each of
 * the computer's moves, a fixed depth for each, or a game clock for both sides. The choices take
 * effect, and are kept for the next run, when the dialog is confirmed with OK; Cancel, Escape or
 * closing it keeps the previous ones.
 *
 * @author dareTo81
 * @author Aaron Ho
 */
@SuppressWarnings("serial")
final class GameSetup extends JDialog {

  /** The depth the computer searches to until another is chosen. */
  private static final int DEFAULT_SEARCH_DEPTH = 6;

  /** The lowest search depth that may be chosen. */
  private static final int MINIMUM_SEARCH_DEPTH = 1;

  /** The seconds the computer searches each move for until another time is chosen. */
  private static final double DEFAULT_MOVE_SECONDS = 5.0;

  /** The fewest seconds per move that may be chosen. */
  private static final double MINIMUM_MOVE_SECONDS = 0.1;

  /** The most seconds per move that may be chosen. */
  private static final double MAXIMUM_MOVE_SECONDS = 600.0;

  /** The minutes on each side's clock at the start of a game until another time is chosen. */
  private static final double DEFAULT_CLOCK_MINUTES = 5.0;

  /** The fewest minutes on each clock that may be chosen. */
  private static final double MINIMUM_CLOCK_MINUTES = 0.5;

  /** The most minutes on each clock that may be chosen. */
  private static final double MAXIMUM_CLOCK_MINUTES = 300.0;

  /** The seconds added to a clock after each move until another increment is chosen. */
  private static final double DEFAULT_INCREMENT_SECONDS = 3.0;

  /** The most seconds of increment that may be chosen. */
  private static final double MAXIMUM_INCREMENT_SECONDS = 600.0;

  /** The settings key of whether the computer plays White. */
  private static final String WHITE_KEY = "white-is-computer";

  /** The settings key of whether the computer plays Black. */
  private static final String BLACK_KEY = "black-is-computer";

  /** The settings key of the strength the computer plays at. */
  private static final String LEVEL_KEY = "computer-strength";

  /** The settings key of the time control. */
  private static final String TIME_CONTROL_KEY = "time-control";

  /** The settings key of the seconds per move. */
  private static final String MOVE_SECONDS_KEY = "move-seconds";

  /** The settings key of the search depth. */
  private static final String DEPTH_KEY = "search-depth";

  /** The settings key of the minutes on each clock. */
  private static final String CLOCK_MINUTES_KEY = "clock-minutes";

  /** The settings key of the seconds added to a clock after each move. */
  private static final String INCREMENT_KEY = "increment-seconds";

  /** The entries of each side's player choice, the human first. */
  private static final String[] PLAYER_CHOICES = { "Human", "Computer" };

  /** The strength the computer plays at until another is chosen. */
  private static final SkillLevel DEFAULT_SKILL_LEVEL = SkillLevel.LEVEL_4;

  /** The index of the computer in {@link #PLAYER_CHOICES}. */
  private static final int COMPUTER_CHOICE = 1;

  /** The player choice for White. */
  private final JComboBox<String> whiteChoice = new JComboBox<>(PLAYER_CHOICES);

  /** The player choice for Black. */
  private final JComboBox<String> blackChoice = new JComboBox<>(PLAYER_CHOICES);

  /** The choice of the strength the computer plays at. */
  private final JComboBox<SkillLevel> levelChoice = new JComboBox<>(SkillLevel.values());

  /** The time control choice. */
  private final JComboBox<TimeControl> timeControlChoice = new JComboBox<>(TimeControl.values());

  /** The seconds per move choice, in tenths of a second. */
  private final JSpinner secondsChoice = new JSpinner(new SpinnerNumberModel(DEFAULT_MOVE_SECONDS,
          MINIMUM_MOVE_SECONDS, MAXIMUM_MOVE_SECONDS, 0.5));

  /** The search depth choice. */
  private final JSpinner depthChoice = new JSpinner(new SpinnerNumberModel(
          DEFAULT_SEARCH_DEPTH, MINIMUM_SEARCH_DEPTH, Integer.MAX_VALUE, 1));

  /** The choice of minutes on each clock at the start of a game. */
  private final JSpinner minutesChoice = new JSpinner(new SpinnerNumberModel(
          DEFAULT_CLOCK_MINUTES, MINIMUM_CLOCK_MINUTES, MAXIMUM_CLOCK_MINUTES, 1.0));

  /** The choice of seconds added to a clock after each move. */
  private final JSpinner incrementChoice = new JSpinner(new SpinnerNumberModel(
          DEFAULT_INCREMENT_SECONDS, 0.0, MAXIMUM_INCREMENT_SECONDS, 1.0));

  /** The settings the choices are kept in. */
  private final Settings settings;

  /** Whether the computer plays White. */
  private boolean whiteIsComputer;

  /** Whether the computer plays Black. */
  private boolean blackIsComputer;

  /** The strength the computer plays at. */
  private SkillLevel skillLevel;

  /** The time control. */
  private TimeControl timeControl;

  /** The seconds the computer searches each move for under {@link TimeControl#MOVE_TIME}. */
  private double moveSeconds;

  /** The depth the computer searches to under {@link TimeControl#DEPTH}. */
  private int searchDepth;

  /** The minutes on each clock at the start of a game under {@link TimeControl#CLOCK}. */
  private double clockMinutes;

  /** The seconds added to a clock after each move under {@link TimeControl#CLOCK}. */
  private double incrementSeconds;

  /** Whether the dialog was confirmed with OK since it was last shown. */
  private boolean confirmed;

  /**
   * Creates the dialog, hidden, with the choices the settings hold in effect. Where they hold none,
   * a human plays White and the computer plays Black at {@link #DEFAULT_SKILL_LEVEL}, searching for
   * at most {@link #DEFAULT_MOVE_SECONDS} per move.
   *
   * @param owner The frame the dialog belongs to.
   * @param modal Whether the dialog blocks input to the other windows while it is shown.
   * @param settings The settings to read the choices from and keep them in.
   */
  GameSetup(final JFrame owner, final boolean modal, final Settings settings) {
    super(owner, modal);
    this.settings = settings;
    readSettings();

    final JPanel choices = new JPanel(new GridLayout(0, 2, 8, 4));
    choices.add(new JLabel("White"));
    choices.add(this.whiteChoice);
    choices.add(new JLabel("Black"));
    choices.add(this.blackChoice);
    choices.add(new JLabel("Computer strength"));
    choices.add(this.levelChoice);
    choices.add(new JLabel("Time control"));
    choices.add(this.timeControlChoice);
    choices.add(new JLabel("Seconds per move"));
    choices.add(this.secondsChoice);
    choices.add(new JLabel("Search depth"));
    choices.add(this.depthChoice);
    choices.add(new JLabel("Clock minutes"));
    choices.add(this.minutesChoice);
    choices.add(new JLabel("Increment seconds"));
    choices.add(this.incrementChoice);
    this.levelChoice.setMaximumRowCount(SkillLevel.values().length);
    this.secondsChoice.setEditor(new JSpinner.NumberEditor(this.secondsChoice, "0.0"));
    this.minutesChoice.setEditor(new JSpinner.NumberEditor(this.minutesChoice, "0.##"));
    this.incrementChoice.setEditor(new JSpinner.NumberEditor(this.incrementChoice, "0.#"));
    this.timeControlChoice.addActionListener(event -> enableLimitChoice());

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
    getRootPane().registerKeyboardAction(event -> setVisible(false),
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
    pack();
  }

  /** Puts the choices the settings hold into effect, and the default of each they do not. */
  private void readSettings() {
    this.whiteIsComputer = this.settings.getBoolean(WHITE_KEY, false);
    this.blackIsComputer = this.settings.getBoolean(BLACK_KEY, true);
    this.skillLevel = this.settings.getConstant(LEVEL_KEY, DEFAULT_SKILL_LEVEL);
    this.timeControl = this.settings.getConstant(TIME_CONTROL_KEY, TimeControl.MOVE_TIME);
    this.moveSeconds = this.settings.getDouble(MOVE_SECONDS_KEY, DEFAULT_MOVE_SECONDS,
            MINIMUM_MOVE_SECONDS, MAXIMUM_MOVE_SECONDS);
    this.searchDepth = this.settings.getInt(DEPTH_KEY, DEFAULT_SEARCH_DEPTH,
            MINIMUM_SEARCH_DEPTH, Integer.MAX_VALUE);
    this.clockMinutes = this.settings.getDouble(CLOCK_MINUTES_KEY, DEFAULT_CLOCK_MINUTES,
            MINIMUM_CLOCK_MINUTES, MAXIMUM_CLOCK_MINUTES);
    this.incrementSeconds = this.settings.getDouble(INCREMENT_KEY, DEFAULT_INCREMENT_SECONDS, 0.0,
            MAXIMUM_INCREMENT_SECONDS);
  }

  /** Keeps the choices in effect in the settings. */
  private void keepSettings() {
    this.settings.put(WHITE_KEY, this.whiteIsComputer);
    this.settings.put(BLACK_KEY, this.blackIsComputer);
    this.settings.put(LEVEL_KEY, this.skillLevel);
    this.settings.put(TIME_CONTROL_KEY, this.timeControl);
    this.settings.put(MOVE_SECONDS_KEY, this.moveSeconds);
    this.settings.put(DEPTH_KEY, this.searchDepth);
    this.settings.put(CLOCK_MINUTES_KEY, this.clockMinutes);
    this.settings.put(INCREMENT_KEY, this.incrementSeconds);
  }

  /**
   * Shows the dialog over its owner with the choices now in effect, and returns once it is closed.
   *
   * @param title The dialog's title.
   * @return {@code true} if it was confirmed with OK, {@code false} if it was cancelled or closed.
   */
  boolean promptUser(final String title) {
    setTitle(title);
    this.confirmed = false;
    this.whiteChoice.setSelectedIndex(this.whiteIsComputer ? COMPUTER_CHOICE : 0);
    this.blackChoice.setSelectedIndex(this.blackIsComputer ? COMPUTER_CHOICE : 0);
    this.levelChoice.setSelectedItem(this.skillLevel);
    this.timeControlChoice.setSelectedItem(this.timeControl);
    this.secondsChoice.setValue(this.moveSeconds);
    this.depthChoice.setValue(this.searchDepth);
    this.minutesChoice.setValue(this.clockMinutes);
    this.incrementChoice.setValue(this.incrementSeconds);
    enableLimitChoice();
    setLocationRelativeTo(getOwner());
    setVisible(true);
    return this.confirmed;
  }

  /** Enables the spinners of the time control chosen and disables the others. */
  private void enableLimitChoice() {
    final Object chosen = this.timeControlChoice.getSelectedItem();
    this.secondsChoice.setEnabled(chosen == TimeControl.MOVE_TIME);
    this.depthChoice.setEnabled(chosen == TimeControl.DEPTH);
    this.minutesChoice.setEnabled(chosen == TimeControl.CLOCK);
    this.incrementChoice.setEnabled(chosen == TimeControl.CLOCK);
  }

  /**
   * Puts the choices shown in the dialog into effect, keeps them in the settings and hides it. A
   * value typed into a spinner that is not a number, or is out of its range, leaves the spinner's
   * last valid value in effect.
   */
  private void confirm() {
    commitTypedValue(this.secondsChoice);
    commitTypedValue(this.depthChoice);
    commitTypedValue(this.minutesChoice);
    commitTypedValue(this.incrementChoice);
    this.whiteIsComputer = this.whiteChoice.getSelectedIndex() == COMPUTER_CHOICE;
    this.blackIsComputer = this.blackChoice.getSelectedIndex() == COMPUTER_CHOICE;
    this.skillLevel = (SkillLevel) this.levelChoice.getSelectedItem();
    this.timeControl = (TimeControl) this.timeControlChoice.getSelectedItem();
    this.moveSeconds = ((Number) this.secondsChoice.getValue()).doubleValue();
    this.searchDepth = (Integer) this.depthChoice.getValue();
    this.clockMinutes = ((Number) this.minutesChoice.getValue()).doubleValue();
    this.incrementSeconds = ((Number) this.incrementChoice.getValue()).doubleValue();
    this.confirmed = true;
    keepSettings();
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
   * Returns the strength the computer plays at.
   *
   * @return The strength.
   */
  SkillLevel getSkillLevel() {
    return this.skillLevel;
  }

  /**
   * Returns the time control.
   *
   * @return The time control.
   */
  TimeControl getTimeControl() {
    return this.timeControl;
  }

  /**
   * Returns the depth the computer searches to under {@link TimeControl#DEPTH}.
   *
   * @return The search depth.
   */
  int getSearchDepth() {
    return this.searchDepth;
  }

  /**
   * Returns the milliseconds the computer searches each move for under
   * {@link TimeControl#MOVE_TIME}.
   *
   * @return The time per move, at least one millisecond.
   */
  long getMoveTimeMillis() {
    return Math.max(1, Math.round(this.moveSeconds * 1000));
  }

  /**
   * Returns the milliseconds on each side's clock at the start of a game under
   * {@link TimeControl#CLOCK}.
   *
   * @return The starting time, at least one millisecond.
   */
  long getClockMillis() {
    return Math.max(1, Math.round(this.clockMinutes * 60_000));
  }

  /**
   * Returns the milliseconds added to a side's clock after each of its moves under
   * {@link TimeControl#CLOCK}.
   *
   * @return The increment, zero or more.
   */
  long getIncrementMillis() {
    return Math.round(this.incrementSeconds * 1000);
  }

  /** How long the computer may think about each move, and whether the sides play on a clock. */
  enum TimeControl {

    /** A fixed time for each of the computer's moves, with no clock. */
    MOVE_TIME("Time per move"),

    /** A fixed depth for each of the computer's moves, with no clock. */
    DEPTH("Fixed depth"),

    /**
     * A clock for each side, both starting with the same time and gaining the same increment after
     * each move, the computer dividing its own clock among its moves.
     */
    CLOCK("Game clock");

    /** The name shown in the dialog. */
    private final String label;

    /**
     * Creates a time control.
     *
     * @param label The name shown in the dialog.
     */
    TimeControl(final String label) {
      this.label = label;
    }

    /**
     * Returns the name shown in the dialog.
     *
     * @return The name.
     */
    @Override
    public String toString() {
      return this.label;
    }
  }
}
