package engine.forPlayer.forAI;

/**
 * The Tunable class reads the values of the search constants that a tuning run may set. A
 * constant named NAME takes the value of the system property {@value #PREFIX}NAME when that
 * property is set, and its default otherwise. The search reads each value once, when the class
 * holding the constant is loaded, so a property must be given on the command line that starts the
 * Java process, for example {@code -Dtune.RAZOR_MARGIN=140}.
 *
 * @author Aaron Ho
 */
public final class Tunable {

  /** The prefix of the name of the system property that sets a constant. */
  public static final String PREFIX = "tune.";

  /** Prevents instantiation of this holder of static methods. */
  private Tunable() {
  }

  /**
   * Returns the value of an integer constant: the value of its system property if that is set,
   * and the given default otherwise.
   *
   * @param name The name of the constant.
   * @param defaultValue The value of the constant when its property is not set.
   * @return The value of the constant.
   * @throws NumberFormatException If the property is set to a value that is not an integer.
   */
  static int intValue(final String name, final int defaultValue) {
    final String value = System.getProperty(PREFIX + name);
    return value == null ? defaultValue : Integer.parseInt(value.trim());
  }

  /**
   * Returns the value of a constant held as a double: the value of its system property if that is
   * set, and the given default otherwise.
   *
   * @param name The name of the constant.
   * @param defaultValue The value of the constant when its property is not set.
   * @return The value of the constant.
   * @throws NumberFormatException If the property is set to a value that is not a number.
   */
  static double doubleValue(final String name, final double defaultValue) {
    final String value = System.getProperty(PREFIX + name);
    return value == null ? defaultValue : Double.parseDouble(value.trim());
  }
}
