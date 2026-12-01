/**
 * The engine as a Universal Chess Interface program, the text protocol that chess graphical
 * interfaces and match runners use to talk to an engine over standard input and output.
 * {@link engine.forUCI.UciEngine} is its entry point and the main class of
 * {@code capstone-chess-uci.jar}, which {@code build.bat uci} builds.
 * <p>
 * The match runner and the tuner in {@link engine.forTesting} play this jar as a separate process,
 * and {@code build.bat compare} builds it from each revision it compares.
 */
package engine.forUCI;
