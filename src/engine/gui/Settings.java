package engine.gui;

import java.util.prefs.Preferences;

/**
 * The choices the game window keeps from one run to the next, each a value under a key in the
 * user's {@link Preferences}, which on Windows are in the registry. A value is stored as soon as it
 * is put. Reading a value that is missing, malformed or not allowed gives the fallback asked for.
 *
 * @author Aaron Ho
 */
final class Settings {

  /** The name of the node of the user's preferences that holds the window's values. */
  private static final String NODE_NAME = "capstone-chess";

  /** The node that holds the values. */
  private final Preferences values;

  /** Creates the settings of the user running the program. */
  Settings() {
    this(Preferences.userRoot().node(NODE_NAME));
  }

  /**
   * Creates settings held in the given node.
   *
   * @param values The node.
   */
  Settings(final Preferences values) {
    this.values = values;
  }

  /**
   * Returns a text value.
   *
   * @param key The key.
   * @param fallback The value to return if none is stored, which may be {@code null}.
   * @return The stored value, or the fallback.
   */
  String getText(final String key, final String fallback) {
    return this.values.get(key, fallback);
  }

  /**
   * Returns a true or false value.
   *
   * @param key The key.
   * @param fallback The value to return if none can be read.
   * @return The stored value, or the fallback.
   */
  boolean getBoolean(final String key, final boolean fallback) {
    return this.values.getBoolean(key, fallback);
  }

  /**
   * Returns a whole number.
   *
   * @param key The key.
   * @param fallback The value to return if none can be read or it is out of range.
   * @param minimum The smallest value allowed.
   * @param maximum The largest value allowed.
   * @return The stored value, or the fallback.
   */
  int getInt(final String key, final int fallback, final int minimum, final int maximum) {
    final int value = this.values.getInt(key, fallback);
    return value >= minimum && value <= maximum ? value : fallback;
  }

  /**
   * Returns a number.
   *
   * @param key The key.
   * @param fallback The value to return if none can be read or it is out of range.
   * @param minimum The smallest value allowed.
   * @param maximum The largest value allowed.
   * @return The stored value, or the fallback.
   */
  double getDouble(final String key, final double fallback, final double minimum,
                   final double maximum) {
    final double value = this.values.getDouble(key, fallback);
    return value >= minimum && value <= maximum ? value : fallback;
  }

  /**
   * Returns a constant of an enumeration.
   *
   * @param <E> The enumeration.
   * @param key The key.
   * @param fallback The value to return if none is stored or it names no constant.
   * @return The constant stored, or the fallback.
   */
  <E extends Enum<E>> E getConstant(final String key, final E fallback) {
    final String name = this.values.get(key, fallback.name());
    for (final E constant : fallback.getDeclaringClass().getEnumConstants()) {
      if (constant.name().equals(name)) {
        return constant;
      }
    }
    return fallback;
  }

  /**
   * Stores a value, a constant of an enumeration by its name and any other value as its text. Text
   * the preferences cannot hold, such as text over {@link Preferences#MAX_VALUE_LENGTH} characters
   * long, leaves the value stored before.
   *
   * @param key The key.
   * @param value The value.
   */
  void put(final String key, final Object value) {
    try {
      this.values.put(key,
              value instanceof final Enum<?> constant ? constant.name() : value.toString());
    } catch (final IllegalArgumentException unstorable) {
    }
  }
}
