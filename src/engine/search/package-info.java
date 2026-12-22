/**
 * The search, which chooses the computer's move. {@link engine.search.AlphaBeta} is the
 * engine: an iterative deepening alpha-beta search with a quiescence search at its leaves, run on
 * one or more threads that share a {@link engine.search.TranspositionTable}.
 * <p>
 * An engine keeps its transposition table, its
 * {@link engine.search.EvaluationCache} and its move ordering history from one search to
 * the next, so two searches of the same position by one engine may return different results.
 * Create a new engine for results that must not depend on earlier searches, and call
 * {@link engine.search.AlphaBeta#shutdown()} when an engine is no longer needed, which
 * shuts down its search threads; the engine cannot search afterwards.
 * <p>
 * A position is scored by the evaluation network in {@link engine.network}, through
 * {@link engine.board.Board#evaluateNetwork()}, except that a position without the material to
 * mate is scored zero and a lone king against mating material is scored by a fixed formula that
 * drives the lone king to the edge. Scores are doubles. A score beyond
 * {@link engine.search.AlphaBeta#MATE_THRESHOLD} from zero is a mate, its distance from
 * {@link engine.search.AlphaBeta#MATE_VALUE} being the number of plies to it.
 * <p>
 * {@link engine.search.StaticExchangeEvaluator} estimates the material a sequence of
 * captures on one square wins or loses, for move ordering and pruning.
 * {@link engine.search.TimeAllocation} divides a game clock into the time limits of the search
 * for one move.
 * {@link engine.search.SkillLevel} holds the strengths the computer can play at and chooses the
 * moves of those below full strength.
 * {@link engine.search.Tunable} reads the search constants a tuning run may override with
 * system properties, and {@link engine.search.SearchStatistics} counts what the search
 * does when its system property is set. Both read their properties once, when
 * {@link engine.search.AlphaBeta} is loaded, so the properties must be set on the
 * command line that starts Java.
 */
package engine.search;
