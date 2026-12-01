/**
 * The chess pieces. {@link engine.forPiece.Piece} is the common type and has one subclass for each
 * {@link engine.forPiece.Piece.PieceType}.
 * <p>
 * A piece is an immutable value holding its type, its side, its square and whether it has moved.
 * Moving a piece replaces it on the board with another piece standing on the destination square,
 * which {@link engine.forPiece.Piece#moved} returns from tables built once, so making a move
 * creates no piece. A side holds a castling right while its king and the rook on that corner have
 * not moved, as {@link engine.forBoard.ZobristHashing#canCastle} decides it, and a pawn may advance
 * two squares while it has not moved. A {@link engine.forPiece.King} also records whether it has
 * castled.
 * <p>
 * Pieces do not generate moves; {@link engine.forBoard.MoveGenerator} does.
 */
package engine.forPiece;
