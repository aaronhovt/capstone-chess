"""Converts Leela Chess Zero training data into the text lines TrainingDataRun writes.

The input is the hourly tar files of a Leela Chess Zero training run, as published at
https://storage.lczero.org/files/training_data/ under the Open Database License. Each tar holds one
gzip file per game, and each game file is a sequence of 8,356-byte version 6 records, one per ply,
in the classical input format (input format 1). Records of any other version or format stop the
conversion of that tar with an error.

Each tar becomes one text file in the output directory, named after the tar with the extension
.txt, holding one line "<fen> | <score> | <result>" per position kept, the score in centipawns and
the result 1.0, 0.5 or 0.0, both from White's point of view, as pack.py reads them. The file is
written under a temporary name and renamed when the tar is finished, and a tar whose text file
already exists is skipped.

The score is scale * ln(e / (1 - e)) rounded, where e = (q + 1) / 2 is the expected score of the
record's best_q, the value of the most visited move from the side to move's view, with q first
limited to +-0.999. The result is the record's result_q.

A game is dropped whole when its first record is not the standard starting position with every
castling right, or when the move played between two of its records does not match the record's
played_idx. Within a kept game, a position is dropped when it lies in the first --skip-plies
plies, when the rescorer marked it for deletion, when the side to move is in check, or when its
best move is a capture or a promotion. Each remaining position is then kept with probability
1 / --sample, drawn from a generator seeded with --seed and the game file's name.

Usage: python trainer/leela.py data/leela-test80 training-run1-test80-20240401-0017.tar [options]
"""

import argparse
import gzip
import math
import multiprocessing
import os
import random
import struct
import tarfile
import time

RECORD_BYTES = 8356
VERSION = 6
CLASSICAL_FORMAT = 1
POLICY_SIZE = 1858
PLANES_OFFSET = 8 + 4 * POLICY_SIZE
PLANES_PER_BOARD = 13
TAIL_OFFSET = PLANES_OFFSET + 8 * 104
HEADER = struct.Struct("<II")
PIECE_PLANES = struct.Struct("<12Q")
TAIL = struct.Struct("<8B15fI2H2f")
SIDE_TO_MOVE = 4
RULE50 = 5
INVARIANCE = 6
BEST_Q = 9
RESULT_Q = 15
PLAYED_INDEX = 24
BEST_INDEX = 25
DELETED_BIT = 1 << 6
Q_LIMIT = 0.999
PIECE_SYMBOLS = "PNBRQK"
STARTING_PLACEMENT = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR"
ROOK_DIRECTIONS = ((1, 0), (-1, 0), (0, 1), (0, -1))
BISHOP_DIRECTIONS = ((1, 1), (1, -1), (-1, 1), (-1, -1))
KNIGHT_STEPS = ((1, 2), (2, 1), (-1, 2), (-2, 1), (1, -2), (2, -1), (-1, -2), (-2, -1))
KING_STEPS = ROOK_DIRECTIONS + BISHOP_DIRECTIONS


def policy_moves():
    """Returns the move of each policy index as (from, to, promotion) from the side to move's view,
    squares numbered a1 = 0 ... h8 = 63. Promotion is "q", "r" or "b", or "" for every other move,
    including a promotion to a knight; castling is the king's move to its own rook's square."""
    moves = []
    for origin in range(64):
        rank, file = divmod(origin, 8)
        targets = set()
        for rank_step, file_step in KING_STEPS:
            r, f = rank + rank_step, file + file_step
            while 0 <= r < 8 and 0 <= f < 8:
                targets.add(r * 8 + f)
                r += rank_step
                f += file_step
        for rank_step, file_step in KNIGHT_STEPS:
            r, f = rank + rank_step, file + file_step
            if 0 <= r < 8 and 0 <= f < 8:
                targets.add(r * 8 + f)
        moves.extend((origin, target, "") for target in sorted(targets))
    for origin in range(48, 56):
        for target in range(56, 64):
            if abs(target % 8 - origin % 8) <= 1:
                moves.extend((origin, target, promotion) for promotion in "qrb")
    assert len(moves) == POLICY_SIZE
    return moves


POLICY_MOVES = policy_moves()


def mover_board(record):
    """Returns the record's current board from the side to move's view as a list of 64 entries,
    a1 = 0, each None or a symbol, upper case for the side to move's pieces."""
    board = [None] * 64
    for plane, bitboard in enumerate(PIECE_PLANES.unpack_from(record, PLANES_OFFSET)):
        symbol = PIECE_SYMBOLS[plane % 6] if plane < 6 else PIECE_SYMBOLS[plane % 6].lower()
        while bitboard:
            low = bitboard & -bitboard
            bit = low.bit_length() - 1
            bitboard ^= low
            board[(bit & ~7) | (7 - (bit & 7))] = symbol
    return board


def white_board(board, white_to_move):
    """Returns a side to move's view board from White's view: upper case for White's pieces."""
    if white_to_move:
        return board
    return [None if board[square ^ 56] is None else board[square ^ 56].swapcase()
            for square in range(64)]


def attacked(board, square, by_white):
    """Returns whether a piece of the given colour attacks the square of a White's view board."""
    rank, file = divmod(square, 8)
    pawn, knight, bishop, rook, queen, king = "PNBRQK" if by_white else "pnbrqk"
    pawn_rank = rank - 1 if by_white else rank + 1
    if 0 <= pawn_rank < 8:
        for f in (file - 1, file + 1):
            if 0 <= f < 8 and board[pawn_rank * 8 + f] == pawn:
                return True
    for steps, piece in ((KNIGHT_STEPS, knight), (KING_STEPS, king)):
        for rank_step, file_step in steps:
            r, f = rank + rank_step, file + file_step
            if 0 <= r < 8 and 0 <= f < 8 and board[r * 8 + f] == piece:
                return True
    for directions, slider in ((ROOK_DIRECTIONS, rook), (BISHOP_DIRECTIONS, bishop)):
        for rank_step, file_step in directions:
            r, f = rank + rank_step, file + file_step
            while 0 <= r < 8 and 0 <= f < 8:
                occupant = board[r * 8 + f]
                if occupant is not None:
                    if occupant == slider or occupant == queen:
                        return True
                    break
                r += rank_step
                f += file_step
    return False


def in_check(board, white):
    """Returns whether the given side's king is attacked on a White's view board."""
    return attacked(board, board.index("K" if white else "k"), not white)


def played_move(before, after, white_moved):
    """Returns the move that turns one White's view board into the next as (from, to, promotion)
    in the policy's terms from the mover's view, or None if the boards differ by no single move."""
    gone = [s for s in range(64) if before[s] is not None and before[s].isupper() == white_moved
            and after[s] != before[s]]
    came = [s for s in range(64) if after[s] is not None and after[s].isupper() == white_moved
            and before[s] != after[s]]
    if len(gone) == 1 and len(came) == 1:
        origin, target = gone[0], came[0]
        promotion = ""
        if before[origin].upper() == "P" and after[target].upper() != "P":
            promotion = after[target].lower()
            if promotion == "n":
                promotion = ""
    elif len(gone) == 2 and len(came) == 2:
        kings = [s for s in gone if before[s].upper() == "K"]
        if len(kings) != 1 or after[kings[0]] is not None:
            return None
        origin = kings[0]
        rooks = [s for s in gone if before[s].upper() == "R"]
        if len(rooks) != 1:
            return None
        target = rooks[0]
        promotion = ""
    else:
        return None
    if not white_moved:
        origin, target = origin ^ 56, target ^ 56
    return origin, target, promotion


def is_noisy(board, move):
    """Returns whether a policy move on a side to move's view board is a capture or a promotion."""
    origin, target, promotion = move
    occupant = board[target]
    if promotion or (occupant is not None and occupant.islower()):
        return True
    return board[origin] == "P" and (target >= 56 or target % 8 != origin % 8)


def fen(board, white_to_move, castling, en_passant, halfmove, fullmove):
    """Returns the FEN of a White's view board."""
    ranks = []
    for rank in range(7, -1, -1):
        text = ""
        empty = 0
        for file in range(8):
            symbol = board[rank * 8 + file]
            if symbol is None:
                empty += 1
            else:
                text += (str(empty) if empty else "") + symbol
                empty = 0
        ranks.append(text + (str(empty) if empty else ""))
    return (f"{'/'.join(ranks)} {'w' if white_to_move else 'b'} {castling or '-'} {en_passant} "
            f"{halfmove} {fullmove}")


def castling_field(tail, white_to_move):
    """Returns the FEN castling field of a record's castling bytes."""
    us_queen, us_king, them_queen, them_king = tail[0:4]
    white = (us_king, us_queen) if white_to_move else (them_king, them_queen)
    black = (them_king, them_queen) if white_to_move else (us_king, us_queen)
    return ("K" if white[0] else "") + ("Q" if white[1] else "") + \
           ("k" if black[0] else "") + ("q" if black[1] else "")


def en_passant_field(before, after, white_to_move):
    """Returns the FEN en passant field after the move between two White's view boards, given
    the side now to move."""
    pawn = "p" if white_to_move else "P"
    start, end, step = (48, 32, -8) if white_to_move else (8, 24, 8)
    for file in range(8):
        if before[start + file] == pawn and after[start + file] is None and \
                after[end + file] == pawn and before[end + file] is None:
            square = start + file + step
            return "abcdefgh"[square % 8] + str(square // 8 + 1)
    return "-"


def score_of(q, scale):
    """Returns the centipawn score of a value q in [-1, 1]."""
    q = max(-Q_LIMIT, min(Q_LIMIT, q))
    expected = (q + 1) / 2
    return round(scale * math.log(expected / (1 - expected)))


def convert_game(raw, rng, skip_plies, sample, scale, counts):
    """Returns the text lines of the kept positions of one game's records, updating counts."""
    if len(raw) % RECORD_BYTES:
        counts["games with a partial record"] += 1
        return []
    records = [raw[i:i + RECORD_BYTES] for i in range(0, len(raw), RECORD_BYTES)]
    mover_boards = []
    boards = []
    tails = []
    for record in records:
        version, input_format = HEADER.unpack_from(record, 0)
        if version != VERSION or input_format != CLASSICAL_FORMAT:
            raise ValueError(f"version {version}, input format {input_format} is not supported")
        tail = TAIL.unpack_from(record, TAIL_OFFSET)
        mover_boards.append(mover_board(record))
        boards.append(white_board(mover_boards[-1], tail[SIDE_TO_MOVE] == 0))
        tails.append(tail)
    if fen(boards[0], True, "", "-", 0, 1).split(" ")[0] != STARTING_PLACEMENT or \
            tails[0][SIDE_TO_MOVE] != 0 or castling_field(tails[0], True) != "KQkq":
        counts["games dropped, not from the starting position"] += 1
        return []
    for ply in range(len(records) - 1):
        white_to_move = tails[ply][SIDE_TO_MOVE] == 0
        move = played_move(boards[ply], boards[ply + 1], white_to_move)
        if tails[ply + 1][SIDE_TO_MOVE] == tails[ply][SIDE_TO_MOVE] or \
                move != POLICY_MOVES[tails[ply][PLAYED_INDEX]]:
            counts["games dropped, played move mismatch"] += 1
            return []
    counts["games"] += 1
    counts["positions read"] += len(records)
    lines = []
    for ply, (board, tail) in enumerate(zip(boards, tails)):
        white_to_move = tail[SIDE_TO_MOVE] == 0
        if ply < skip_plies:
            counts["dropped, opening plies"] += 1
            continue
        if tail[INVARIANCE] & DELETED_BIT:
            counts["dropped, marked for deletion"] += 1
            continue
        if in_check(board, white_to_move):
            counts["dropped, in check"] += 1
            continue
        if is_noisy(mover_boards[ply], POLICY_MOVES[tail[BEST_INDEX]]):
            counts["dropped, capture or promotion"] += 1
            continue
        if rng.randrange(sample):
            counts["dropped, sampling"] += 1
            continue
        score = score_of(tail[BEST_Q], scale)
        result = 1 if tail[RESULT_Q] > 0.5 else -1 if tail[RESULT_Q] < -0.5 else 0
        if not white_to_move:
            score, result = -score, -result
        position = fen(board, white_to_move, castling_field(tail, white_to_move),
                       en_passant_field(boards[ply - 1], board, white_to_move), tail[RULE50],
                       ply // 2 + 1)
        lines.append(f"{position} | {score} | {('0.0', '0.5', '1.0')[result + 1]}\n")
        counts["positions kept"] += 1
    return lines


def convert_tar(path, out, skip_plies, sample, scale, seed):
    """Converts one tar into its text file in the output directory and returns its counts, or None
    if the text file already exists."""
    name = os.path.basename(path)
    if name.endswith(".tar"):
        name = name[:-4]
    target = os.path.join(out, name + ".txt")
    if os.path.exists(target):
        return None
    counts = {}
    for key in ("games", "games dropped, not from the starting position",
                "games dropped, played move mismatch", "games with a partial record",
                "positions read", "dropped, opening plies", "dropped, marked for deletion",
                "dropped, in check", "dropped, capture or promotion", "dropped, sampling",
                "positions kept"):
        counts[key] = 0
    temporary = target + ".part"
    with tarfile.open(path, "r|") as archive, open(temporary, "w", newline="\n") as text:
        for member in archive:
            if not member.isfile() or not member.name.endswith(".gz"):
                continue
            raw = gzip.decompress(archive.extractfile(member).read())
            rng = random.Random(f"{seed}:{os.path.basename(member.name)}")
            text.writelines(convert_game(raw, rng, skip_plies, sample, scale, counts))
    os.replace(temporary, target)
    return counts


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("out", help="the directory to write the text files to")
    parser.add_argument("tars", nargs="+", help="the training data tar files")
    parser.add_argument("--sample", type=int, default=2,
                        help="keep one in this many positions that pass the filters, default 2")
    parser.add_argument("--skip-plies", type=int, default=16,
                        help="plies at the start of each game to drop, at least 1, default 16")
    parser.add_argument("--scale", type=float, default=250.0,
                        help="centipawns per unit of the expected score's logit, default 250")
    parser.add_argument("--seed", type=int, default=1, help="seed of the sampling, default 1")
    parser.add_argument("--workers", type=int, default=max(1, (os.cpu_count() or 2) - 2),
                        help="processes converting tars, default all but two hardware threads")
    arguments = parser.parse_args()
    if arguments.sample < 1 or arguments.skip_plies < 1 or arguments.scale <= 0:
        parser.error("--sample and --skip-plies must be at least 1 and --scale positive")

    os.makedirs(arguments.out, exist_ok=True)
    workers = max(1, min(arguments.workers, len(arguments.tars)))
    start = time.time()
    tasks = [(path, arguments.out, arguments.skip_plies, arguments.sample, arguments.scale,
              arguments.seed) for path in arguments.tars]
    totals = {}
    with multiprocessing.Pool(workers) as pool:
        for path, counts in zip(arguments.tars, pool.starmap(convert_tar, tasks)):
            if counts is None:
                print(f"{path}: already converted, skipped", flush=True)
                continue
            print(f"{path}: {counts['games']:,} games, {counts['positions kept']:,} positions kept",
                  flush=True)
            for key, value in counts.items():
                totals[key] = totals.get(key, 0) + value
    for key, value in totals.items():
        print(f"{key}: {value:,}")
    print(f"{len(arguments.tars)} tars, {time.time() - start:.0f} s")


if __name__ == "__main__":
    main()
