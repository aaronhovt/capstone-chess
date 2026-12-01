package engine;

import engine.forGUI.Table;
import engine.forNetwork.VectorModule;

/**
 * The entry point of the graphical chess game, which opens the game window on the standard
 * starting position. It is the main class of {@code CapstoneChess.jar}, which
 * {@code build.bat gui} builds.
 *
 * @author Aaron Ho
 */
public class engineDriver {

  /** Prevents instantiation. */
  private engineDriver() {
  }

  /**
   * Opens the game window. The program ends when the window is closed. Started without the module
   * {@value VectorModule#NAME}, it opens the window from a new Java process that has the module,
   * as {@link VectorModule#relaunchIfMissing} describes. It must be started from the repository
   * root, where the piece images are read from.
   *
   * @param args Command line arguments, which are ignored.
   */
  public static void main(String[] args) {
    VectorModule.relaunchIfMissing(engineDriver.class, args);
    Table.open();
  }
}