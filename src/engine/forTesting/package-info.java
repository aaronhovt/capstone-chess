/**
 * The programs that test, measure and tune the engine, and the classes they share. Each program
 * has a {@code build.bat} target, which compiles it and prints the command that runs it:
 * <ul>
 *   <li>{@link engine.forTesting.PerftSuite} ({@code perft}) checks move generation against
 *       published node counts, along with hashing, board copies, null moves, Forsyth-Edwards
 *       Notation round trips and the network accumulators.
 *   <li>{@link engine.forTesting.TacticalSuite} ({@code tactical}) checks that the search finds the
 *       known best move and score in a set of positions.
 *   <li>{@link engine.forTesting.OpeningBook} ({@code book}) verifies an opening book file.
 *   <li>{@link engine.forTesting.SelfPlayMatch} ({@code match}, and {@code compare}, which builds
 *       the two engines first) plays a match between two engines run as separate processes and
 *       reports the result, with an optional sequential probability ratio test.
 *   <li>{@link engine.forTesting.SearchStatisticsRun} ({@code stats}) plays self-play games and
 *       reports what the search did in them.
 *   <li>{@link engine.forTesting.TrainingDataRun} ({@code datagen}) plays self-play games and
 *       writes their positions as training data for the evaluation network.
 *   <li>{@link engine.forTesting.SpsaTuner} ({@code spsa}) tunes the search constants by playing
 *       games between perturbed copies of the engine.
 * </ul>
 * <p>
 * The shared classes are {@link engine.forTesting.Perft}, which walks and counts the move tree and
 * writes moves in long algebraic notation; {@link engine.forTesting.FenParser} and
 * {@link engine.forTesting.FenWriter}, which read and write Forsyth-Edwards Notation;
 * {@link engine.forTesting.EngineProcess}, which drives an engine process over the Universal Chess
 * Interface; {@link engine.forTesting.Adjudicator}, which ends a game early on the engines'
 * scores; and {@link engine.forTesting.MatchStatistics}, which turns a match's results into an Elo
 * difference, an interval and the sequential test.
 * <p>
 * Two of these are also used outside testing: the game window and the Universal Chess Interface
 * engine read positions through {@link engine.forTesting.FenParser}, and the Universal Chess
 * Interface engine reads and writes moves through
 * {@link engine.forTesting.Perft#longAlgebraicNotation}.
 */
package engine.forTesting;
