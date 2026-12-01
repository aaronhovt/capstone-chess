/**
 * The chess position and the rules that act on it: making and unmaking moves, generating them,
 * detecting attacks and hashing positions.
 * <p>
 * {@link engine.forBoard.Board} is the position. It holds a bitboard for each piece type of each
 * side together with the {@link engine.forPiece.Piece} on each square, and keeps the side to
 * move, the en passant pawn, the halfmove clock, the Zobrist hash, the repetition history and the
 * accumulators of the evaluation network. A board changes in place: each move made is recorded so
 * that {@link engine.forBoard.Board#unmakeMove} restores the position exactly, and a null move is
 * reversed the same way through a {@link engine.forBoard.NullMoveUndo}.
 * <p>
 * A move has two forms. {@link engine.forBoard.MoveCode} packs a move into an int, the form that
 * {@link engine.forBoard.MoveGenerator} writes and the search works on.
 * {@link engine.forBoard.Move} wraps a packed move together with the pieces it involves, for the
 * game window, the Universal Chess Interface engine and the testing tools.
 * <p>
 * {@link engine.forBoard.MoveGenerator} generates pseudo-legal moves, which may leave the mover's
 * king in check, and a caller that needs legal moves tests each one with
 * {@link engine.forBoard.Board#isLegal(int)}. {@link engine.forPlayer.Player#getPseudoLegalMoves}
 * returns the same pseudo-legal moves as {@link engine.forBoard.Move}s, so its moves need the same
 * test, through {@link engine.forBoard.Board#isLegal(Move)}. {@link engine.forBoard.AttackDetector}
 * tells whether a square is attacked. {@link engine.forBoard.ZobristHashing} computes and updates
 * the hash of a position. {@link engine.forBoard.BoardUtils} holds the square numbering, 0 to 63
 * from a8 to h1, and conversions between squares, rows and columns.
 */
package engine.forBoard;
