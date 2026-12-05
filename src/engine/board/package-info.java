/**
 * The chess position and the rules that act on it: making and unmaking moves, generating them,
 * detecting attacks and hashing positions.
 * <p>
 * {@link engine.board.Board} is the position. It holds a bitboard for each piece type of each
 * side together with the {@link engine.piece.Piece} on each square, and keeps the side to
 * move, the en passant pawn, the halfmove clock, the Zobrist hash, the repetition history and the
 * accumulators of the evaluation network. A board changes in place: each move made is recorded so
 * that {@link engine.board.Board#unmakeMove} restores the position exactly, and a null move is
 * reversed the same way through a {@link engine.board.NullMoveUndo}.
 * <p>
 * A move has two forms. {@link engine.board.MoveCode} packs a move into an int, the form that
 * {@link engine.board.MoveGenerator} writes and the search works on.
 * {@link engine.board.Move} wraps a packed move together with the pieces it involves, for the
 * game window, the Universal Chess Interface engine and the testing tools, and writes it in the
 * long algebraic notation of the Universal Chess Interface through
 * {@link engine.board.Move#toLongAlgebraicNotation}.
 * <p>
 * {@link engine.board.FenParser} reads a position in Forsyth-Edwards Notation into a board, and
 * {@link engine.board.FenWriter} writes a board back out in that notation.
 * <p>
 * {@link engine.board.MoveGenerator} generates pseudo-legal moves, which may leave the mover's
 * king in check, and a caller that needs legal moves tests each one with
 * {@link engine.board.Board#isLegal(int)}. {@link engine.player.Player#getPseudoLegalMoves}
 * returns the same pseudo-legal moves as {@link engine.board.Move}s, so its moves need the same
 * test, through {@link engine.board.Board#isLegal(Move)}. {@link engine.board.AttackDetector}
 * tells whether a square is attacked. {@link engine.board.ZobristHashing} computes and updates
 * the hash of a position. {@link engine.board.BoardUtils} holds the square numbering, 0 to 63
 * from a8 to h1, and conversions between squares, rows and columns.
 */
package engine.board;
