/**
 * The game window, a Swing interface for playing against the engine. {@link engine.forGUI.Table}
 * is the only public class; {@link engine.engineDriver} opens it through
 * {@link engine.forGUI.Table#open()}.
 * <p>
 * The window shows the board, the move list and the latest search report, and its Options menu
 * starts a new game, takes back a move, loads a position in Forsyth-Edwards Notation, chooses who
 * plays each side and how deep the computer searches, and flips the board. The computer searches
 * on a background thread over a copy of the game's board; everything else runs on the event
 * dispatch thread.
 * <p>
 * The pieces are drawn from the SVG images in {@code art/simple}, one file per piece, rendered with
 * Apache Batik. The images are read as files relative to the working directory, so the window must
 * be started from the repository root; a piece whose image cannot be read is not drawn. The Batik jars in {@code lib} are needed to compile and run this
 * package and nothing else.
 */
package engine.forGUI;
