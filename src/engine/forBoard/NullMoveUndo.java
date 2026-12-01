package engine.forBoard;

import engine.Alliance;
import engine.forPiece.Pawn;

/**
 * The board state a null move overwrites, which {@link Board#unmakeNullMove()} restores. A null
 * move moves no piece, so no piece placement is recorded.
 *
 * @param priorEnPassantPawn The en passant pawn immediately before the null move, or
 *     {@code null}.
 * @param priorZobristHash The Zobrist hash immediately before the null move.
 * @param priorHalfMoveClock The halfmove clock immediately before the null move.
 * @param priorTransitionMove The transition move immediately before the null move.
 * @param priorMoveMaker The side to move immediately before the null move.
 *
 * @author Aaron Ho
 */
public record NullMoveUndo(Pawn priorEnPassantPawn,
                           long priorZobristHash,
                           int priorHalfMoveClock,
                           Move priorTransitionMove,
                           Alliance priorMoveMaker) {
}