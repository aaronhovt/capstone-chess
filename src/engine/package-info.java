/**
 * A chess engine with a graphical game and a Universal Chess Interface front end. This package
 * holds {@link engine.Alliance}, which names the two sides, and {@link engine.engineDriver}, the
 * entry point of the graphical game.
 * <p>
 * The subpackages are:
 * <ul>
 *   <li>{@link engine.forBoard}: the position, move generation, attack detection and hashing.
 *   <li>{@link engine.forPiece}: the pieces as values placed on a board.
 *   <li>{@link engine.forPlayer}: each side's view of a position, such as its legal moves and
 *       whether it is in check.
 *   <li>{@link engine.forPlayer.forAI}: the search.
 *   <li>{@link engine.forNetwork}: the evaluation network.
 *   <li>{@link engine.forGUI}: the game window.
 *   <li>{@link engine.forUCI}: the Universal Chess Interface engine.
 *   <li>{@link engine.forTesting}: the test suites, the match runner, the tuner and the training
 *       data generator.
 * </ul>
 * <p>
 * These conventions hold across every package:
 * <ul>
 *   <li>A square is an int from 0 to 63, numbered from a8 to h1 a row at a time, so row 0 is the
 *       eighth rank and row 7 the first. {@link engine.forBoard.BoardUtils} converts between
 *       squares, rows and columns.
 *   <li>The search and move generation work on moves packed into an int, described by
 *       {@link engine.forBoard.MoveCode}. Code outside the search works on
 *       {@link engine.forBoard.Move} objects.
 *   <li>A board changes in place, through {@link engine.forBoard.Board#makeMove} and
 *       {@link engine.forBoard.Board#unmakeMove}, and must not be used from more than one thread.
 *       The search and the game window each work on a copy, {@link engine.forBoard.Board#copy}.
 * </ul>
 * <p>
 * The evaluation network needs the incubator module {@code jdk.incubator.vector}, which Java
 * resolves only when the {@code java} command names it with {@code --add-modules}. Every entry
 * point first calls {@link engine.forNetwork.VectorModule#relaunchIfMissing}, which starts the
 * program again with the module when it was started without it. {@code build.bat} compiles each
 * program and prints the command that runs it.
 */
package engine;
