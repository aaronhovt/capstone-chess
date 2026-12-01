/**
 * Each side's view of a position. A {@link engine.board.Board} holds one
 * {@link engine.player.WhitePlayer} and one {@link engine.player.BlackPlayer}, and
 * {@link engine.board.Board#currentPlayer()} returns the side to move.
 * <p>
 * A {@link engine.player.Player} answers questions about its side in the board's current
 * position: its king, its moves as {@link engine.board.Move}s, and whether it is in check,
 * checkmate or stalemate. It computes each answer the first time it is asked and keeps it. A
 * player describes the position the board stood in when the player was obtained, and the board
 * reuses player objects for later positions, so ask the board for its players again after every
 * move. A player does not apply moves; the board does.
 */
package engine.player;
