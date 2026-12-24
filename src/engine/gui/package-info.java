/**
 * The game window, a Swing interface for playing against the engine. {@link engine.gui.Table}
 * is the only public class; {@link engine.EngineDriver} opens it through
 * {@link engine.gui.Table#open()}.
 * <p>
 * The window shows the board with an evaluation bar beside it, both sides' clocks under a game
 * clock, the move list, a graph of the scores of a game that has been reviewed or loaded with them,
 * and an engine panel with the computer's latest finished iteration, together in the middle of the
 * window. Its Options menu starts a new game, takes back a move, makes the computer play its best
 * move so far, resigns, loads a position in Forsyth-Edwards Notation, chooses who plays each side
 * and the time control, reviews the game, and flips the board. Its View menu turns analysis mode on
 * and off, shows or hides the evaluation and the best move arrow and chooses how many lines
 * analysis shows, and its Help menu tells about the program. In analysis mode the human moves for
 * both sides, a different move played earlier in the game begins a side line, and the engine
 * searches each position until it changes. The choices of a game's setup and of the View menu, and
 * the window's size and place, are kept in the user's preferences for the next run. The computer
 * plays from the opening book while the position is in it. Otherwise it searches on a background
 * thread over a copy of the game's board; everything else runs on the event dispatch thread. A
 * search that fails, or any other error in the program, is reported in a message that can be
 * copied.
 * <p>
 * The pieces are drawn from the SVG images in {@code art/simple}, one file per piece, which are read
 * into shapes and drawn at the size of a square, so they stay sharp at any window size and display
 * scale. Each image is read from the classpath, where the build packages it, or else from the
 * working directory; a piece whose image cannot be read is not drawn. The package needs nothing
 * beyond the JDK.
 */
package engine.gui;
