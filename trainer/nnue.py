"""The evaluation network: its input features, its PyTorch model, its quantised file format, and
an integer reference evaluation that the engine's implementation must reproduce exactly.

Architecture: KING_BUCKETS * 768 inputs -> HIDDEN accumulator per perspective (one weight matrix
shared by both perspectives) -> SCReLU -> the side to move's accumulator followed by the other
side's -> 1 output. The output weights and bias come in a number of buckets that divides 32, and the
number of pieces on the board, kings included, chooses the bucket of a position:

    bucket = min(max(pieces - 2, 0) // (32 // buckets), buckets - 1)

Input features. Each piece sets one feature in each perspective's accumulator. For a perspective p
and a piece of colour c, type t and square s, the plain index is

    plain = (0 if c == p else 1) * 384 + t * 64 + (s if p is White else s ^ 56)

Types are numbered pawn 0, knight 1, bishop 2, rook 3, queen 4, king 5. Squares are numbered from
a1 = 0, b1 = 1, ... h1 = 7, a2 = 8, ... h8 = 63, so s ^ 56 mirrors a square vertically. The engine
numbers squares from a8 = 0, so an engine square e is square e ^ 56 here.

King buckets. Let k be the square of p's own king as p sees it (k = plain - 320 of p's own king). A
mirrored network mirrors p's board left to right when k is on the e- to h-files: then k becomes
k ^ 7, and every plain index of p becomes plain ^ 7. The king bucket layout, a table of 64 entries
for the squares as p sees them, gives p's king bucket from the (mirrored) k, and the index is

    index = layout[k] * 768 + plain

with plain mirrored as above. A network without king buckets has one bucket, no mirroring, and
index = plain. KING_LAYOUTS names the layouts the trainer offers.

Output. The network's output, multiplied by SCALE, is the evaluation in centipawns from the point of
view of the side to move.

Quantised file (all values little-endian):

    bytes 0-3   magic "CCNN"
    int32       format version, 3
    int32       input size of one king bucket, 768
    int32       hidden size, HIDDEN
    int32       QA
    int32       QB
    int32       SCALE
    int32       output buckets, BUCKETS
    int32       king buckets, KING_BUCKETS
    int32       mirrored, 1 or 0
    uint8       king bucket layout, 64 entries, square a1 as p sees it first
    int16       feature weights, KING_BUCKETS * 768 rows of HIDDEN, row = feature index, each
                round(w * QA)
    int16       feature biases, HIDDEN, each round(b * QA)
    int16       output weights, BUCKETS rows of 2 * HIDDEN in bucket order, each the side to
                move's HIDDEN first, each round(w * QB)
    int32       output biases, BUCKETS, each round(b * QA * QB)

Version 2 files stop the header after the output bucket count, and version 1 files also have no
output bucket count and one output bucket; both are read as one king bucket without mirroring.

Factoriser. A network with more than one king bucket trains a second, shared set of 768 feature
weight rows that every king bucket adds to its own, so that what holds in every bucket is learned
from every position. The file holds each bucket's rows with the shared rows added.

Integer evaluation (see evaluate_quantised): each accumulator is the feature bias plus the sum of
the rows of its active features. With v = clamp(accumulator, 0, QA) for each of the 2 * HIDDEN
values, sum = sum of v * v * the position's bucket's output weight, each product fitting in 32 bits
and the sum needing 64; then
eval = (sum / QA + the bucket's output bias) * SCALE / (QA * QB), where both divisions truncate
toward zero.
"""

import struct

import numpy as np
import torch

INPUTS = 768
HIDDEN = 256
BUCKETS = 1
QA = 255
QB = 1024
SCALE = 400

# The plain feature index that stands for no piece, used to pad a position's feature list.
PAD = INPUTS

# The largest magnitude a weight may take, so that an accumulator of 32 pieces stays inside int16
# and a quantised output weight fits in int16. For a factorised network it bounds each bucket's
# rows with the shared rows added.
WEIGHT_CLIP = 1.98

MAGIC = b"CCNN"
VERSION = 3
BUCKETED_VERSION = 2
SINGLE_BUCKET_VERSION = 1

# The number of squares in a king bucket layout.
LAYOUT_SQUARES = 64

# The plain feature indices of a perspective's own king: colour 0, type 5.
OWN_KING_FIRST = 5 * 64
OWN_KING_END = 6 * 64

# The king bucket layouts the trainer offers, by name: whether the network is mirrored, and the
# king bucket of each square as the perspective sees it, a1 first. "eight" gives a1-d1 a bucket
# each, a2-b2 and c2-d2 one each, the third rank one, and every rank beyond one.
KING_LAYOUTS = {
    "none": (False, [0] * 64),
    "eight": (True, [0, 1, 2, 3, 3, 2, 1, 0,
                     4, 4, 5, 5, 5, 5, 4, 4,
                     6, 6, 6, 6, 6, 6, 6, 6,
                     7, 7, 7, 7, 7, 7, 7, 7,
                     7, 7, 7, 7, 7, 7, 7, 7,
                     7, 7, 7, 7, 7, 7, 7, 7,
                     7, 7, 7, 7, 7, 7, 7, 7,
                     7, 7, 7, 7, 7, 7, 7, 7]),
}

# The most pieces a position holds; the number of buckets must divide it.
MAX_PIECES = 32

PIECE_TYPES = "pnbrqk"


def check_buckets(buckets):
    """Raises ValueError unless buckets is a positive number that divides MAX_PIECES."""
    if buckets <= 0 or MAX_PIECES % buckets != 0:
        raise ValueError(f"the number of buckets must divide {MAX_PIECES}, found {buckets}")


def output_bucket(pieces, buckets):
    """Returns the output bucket of a piece count, kings included, as an int or, given a long
    tensor of counts, as a long tensor."""
    per_bucket = MAX_PIECES // buckets
    if isinstance(pieces, torch.Tensor):
        return ((pieces - 2).clamp(min=0) // per_bucket).clamp(max=buckets - 1)
    return min(max(pieces - 2, 0) // per_bucket, buckets - 1)


def white_features(placement):
    """Returns the White perspective feature index of every piece in a FEN piece placement field."""
    features = []
    rank = 7
    file = 0
    for symbol in placement:
        if symbol == "/":
            rank -= 1
            file = 0
        elif symbol.isdigit():
            file += int(symbol)
        else:
            colour = 0 if symbol.isupper() else 1
            features.append(colour * 384 + PIECE_TYPES.index(symbol.lower()) * 64 + rank * 8 + file)
            file += 1
    return features


def black_features(white):
    """Returns the Black perspective feature indices for White perspective indices, keeping PAD.

    Works on an int tensor or a numpy array of any shape.
    """
    colour = white // 384
    piece_type = (white % 384) // 64
    square = white % 64
    black = (1 - colour) * 384 + piece_type * 64 + (square ^ 56)
    if isinstance(white, torch.Tensor):
        return torch.where(white == PAD, white, black)
    return np.where(white == PAD, white, black)


def check_king_layout(name):
    """Raises ValueError unless name is a key of KING_LAYOUTS."""
    if name not in KING_LAYOUTS:
        raise ValueError(f"the king layout must be one of {', '.join(KING_LAYOUTS)}, found {name}")


def king_features(plain, mirrored, layout, king_buckets):
    """Returns one perspective's plain indices after mirroring and its king bucketed indices.

    plain holds the perspective's plain indices, PAD for no piece, one row per position, as a long
    tensor or an int64 numpy array; layout is the king bucket layout as a long tensor on plain's
    device or as an int64 numpy array. The mirrored plain indices keep PAD, and the bucketed indices
    stand for no piece with king_buckets * INPUTS.
    """
    where = torch.where if isinstance(plain, torch.Tensor) else np.where
    king = where((plain >= OWN_KING_FIRST) & (plain < OWN_KING_END), plain - OWN_KING_FIRST,
                 0).sum(1)
    flip = (king & 7) >= 4 if mirrored else king < 0
    present = plain != PAD
    seen = where(flip[:, None] & present, plain ^ 7, plain)
    bucket = layout[where(flip, king ^ 7, king)]
    return seen, where(present, bucket[:, None] * INPUTS + seen, king_buckets * INPUTS)


class Network(torch.nn.Module):
    """The evaluation network in floating point, for training."""

    def __init__(self, hidden=HIDDEN, buckets=BUCKETS, king_layout="none"):
        super().__init__()
        check_buckets(buckets)
        check_king_layout(king_layout)
        self.hidden = hidden
        self.buckets = buckets
        self.king_layout = king_layout
        self.mirrored, layout = KING_LAYOUTS[king_layout]
        self.king_buckets = max(layout) + 1
        self.register_buffer("layout", torch.tensor(layout, dtype=torch.long), persistent=False)
        rows = self.king_buckets * INPUTS
        self.feature_weights = torch.nn.EmbeddingBag(rows + 1, hidden, mode="sum",
                                                     padding_idx=rows)
        self.feature_bias = torch.nn.Parameter(torch.zeros(hidden))
        self.output = torch.nn.Linear(2 * hidden, buckets)
        self.factor_weights = None
        if self.king_buckets > 1:
            self.factor_weights = torch.nn.EmbeddingBag(INPUTS + 1, hidden, mode="sum",
                                                        padding_idx=PAD)
        with torch.no_grad():
            if self.factor_weights is None:
                self.feature_weights.weight.uniform_(-0.05, 0.05)
            else:
                self.feature_weights.weight.zero_()
                self.factor_weights.weight.uniform_(-0.05, 0.05)
                self.factor_weights.weight[PAD].zero_()
            self.feature_weights.weight[rows].zero_()

    def lookup_weights(self):
        """Returns the rows the bucketed indices select, the no piece row last, with a factorised
        network's shared rows added to each bucket's. Gradients reach both sets of rows."""
        weights = self.feature_weights.weight
        if self.factor_weights is None:
            return weights
        rows = self.king_buckets * INPUTS
        factor = self.factor_weights.weight[:INPUTS]
        merged = weights[:rows].view(self.king_buckets, INPUTS, self.hidden) + factor
        return torch.cat([merged.view(rows, self.hidden), weights[rows:]])

    def accumulator(self, plain, weights):
        """Returns one perspective's accumulators for a batch of its plain indices, given the rows
        lookup_weights returns."""
        if self.king_buckets == 1 and not self.mirrored:
            return self.feature_weights(plain) + self.feature_bias
        _, bucketed = king_features(plain, self.mirrored, self.layout, self.king_buckets)
        accumulator = torch.nn.functional.embedding_bag(bucketed, weights, mode="sum",
                                                        padding_idx=self.king_buckets * INPUTS)
        return accumulator + self.feature_bias

    def forward(self, white, white_to_move):
        """Returns the output for a batch, one value per position, from the side to move's view.

        white is a long tensor of White perspective plain indices, one row per position padded
        with PAD; white_to_move is a bool tensor, one value per position.
        """
        weights = self.lookup_weights()
        white_accumulator = self.accumulator(white, weights)
        black_accumulator = self.accumulator(black_features(white), weights)
        mover = torch.where(white_to_move[:, None], white_accumulator, black_accumulator)
        other = torch.where(white_to_move[:, None], black_accumulator, white_accumulator)
        hidden = torch.clamp(torch.cat([mover, other], dim=1), 0.0, 1.0) ** 2
        bucket = output_bucket((white != PAD).sum(1), self.buckets)
        return self.output(hidden).gather(1, bucket[:, None]).squeeze(1)

    def clip_weights(self):
        """Clips every weight to the range its quantised form can hold. A factorised network's
        shared rows are clipped first, then each bucket's rows so that they stay in range with the
        shared rows added."""
        with torch.no_grad():
            if self.factor_weights is None:
                self.feature_weights.weight.clamp_(-WEIGHT_CLIP, WEIGHT_CLIP)
            else:
                self.factor_weights.weight.clamp_(-WEIGHT_CLIP, WEIGHT_CLIP)
                factor = self.factor_weights.weight[:INPUTS]
                rows = self.feature_weights.weight[:self.king_buckets * INPUTS]
                rows = rows.view(self.king_buckets, INPUTS, self.hidden)
                rows.clamp_(-WEIGHT_CLIP - factor, WEIGHT_CLIP - factor)
            self.output.weight.clamp_(-WEIGHT_CLIP, WEIGHT_CLIP)

    def decay_bucket_weights(self, amount):
        """Multiplies a factorised network's own bucket rows by 1 - amount, leaving its shared rows
        as they are. Does nothing to a network without shared rows."""
        if self.factor_weights is None:
            return
        with torch.no_grad():
            self.feature_weights.weight[:self.king_buckets * INPUTS].mul_(1 - amount)

    def merged_feature_weights(self):
        """Returns the feature weights as the file holds them, king_buckets * INPUTS rows, with a
        factorised network's shared rows added to each bucket's, as a float64 numpy array."""
        rows = self.feature_weights.weight.detach().cpu().double()[:self.king_buckets * INPUTS]
        if self.factor_weights is not None:
            factor = self.factor_weights.weight.detach().cpu().double()[:INPUTS]
            rows = (rows.view(self.king_buckets, INPUTS, self.hidden) + factor).view(-1, self.hidden)
        return rows.numpy()


def quantise(network):
    """Returns the network's quantised parameters as numpy arrays.

    The arrays are the feature weights (king buckets * 768 x hidden, int16), feature biases
    (int16), output weights (buckets x 2 * hidden, int16) and output biases (buckets, int64).
    """
    feature_weights = network.merged_feature_weights()
    feature_bias = network.feature_bias.detach().cpu().double().numpy()
    output_weights = network.output.weight.detach().cpu().double().numpy()
    output_bias = network.output.bias.detach().cpu().double().numpy()
    return (np.round(feature_weights * QA).astype(np.int16),
            np.round(feature_bias * QA).astype(np.int16),
            np.round(output_weights * QB).astype(np.int16),
            np.round(output_bias * QA * QB).astype(np.int64))


def write_network(path, network):
    """Writes the network to a quantised file in the format the module description gives."""
    feature_weights, feature_bias, output_weights, output_bias = quantise(network)
    with open(path, "wb") as file:
        file.write(MAGIC)
        file.write(struct.pack("<9i", VERSION, INPUTS, network.hidden, QA, QB, SCALE,
                               network.buckets, network.king_buckets, int(network.mirrored)))
        file.write(bytes(KING_LAYOUTS[network.king_layout][1]))
        file.write(feature_weights.astype("<i2").tobytes())
        file.write(feature_bias.astype("<i2").tobytes())
        file.write(output_weights.astype("<i2").tobytes())
        file.write(output_bias.astype("<i4").tobytes())


def read_network(path):
    """Reads a quantised file of any version this module reads and returns its parameters as
    quantise returns them followed by the king buckets as (mirrored, layout), layout an int64 numpy
    array; a version 1 file has one output bucket, and a version 1 or 2 file one king bucket and no
    mirroring.

    Raises ValueError if the file is not a network file of a format this module reads.
    """
    with open(path, "rb") as file:
        data = file.read()
    if data[:4] != MAGIC:
        raise ValueError(f"{path} is not a network file")
    version, inputs, hidden, qa, qb, scale = struct.unpack_from("<6i", data, 4)
    mirrored = False
    king_buckets = 1
    layout = np.zeros(LAYOUT_SQUARES, dtype=np.int64)
    if version == SINGLE_BUCKET_VERSION:
        buckets = 1
        offset = 28
    elif version == BUCKETED_VERSION:
        (buckets,) = struct.unpack_from("<i", data, 28)
        offset = 32
    elif version == VERSION:
        buckets, king_buckets, mirror_flag = struct.unpack_from("<3i", data, 28)
        if mirror_flag not in (0, 1):
            raise ValueError(f"{path} has mirror flag {mirror_flag}")
        mirrored = mirror_flag == 1
        layout = np.frombuffer(data, np.uint8, LAYOUT_SQUARES, 40).astype(np.int64)
        if layout.max() >= king_buckets:
            raise ValueError(f"{path} has a layout naming bucket {layout.max()} of {king_buckets}")
        offset = 40 + LAYOUT_SQUARES
    else:
        raise ValueError(f"{path} has version {version}, which this module does not read")
    if (inputs, qa, qb, scale) != (INPUTS, QA, QB, SCALE):
        raise ValueError(f"{path} has inputs {inputs}, QA {qa}, QB {qb}, scale {scale}, which "
                         f"this module does not read")
    check_buckets(buckets)
    rows = king_buckets * INPUTS
    feature_weights = np.frombuffer(data, "<i2", rows * hidden, offset).reshape(rows, hidden)
    offset += rows * hidden * 2
    feature_bias = np.frombuffer(data, "<i2", hidden, offset)
    offset += hidden * 2
    output_weights = np.frombuffer(data, "<i2", buckets * 2 * hidden, offset).reshape(buckets,
                                                                                    2 * hidden)
    offset += buckets * 2 * hidden * 2
    output_bias = np.frombuffer(data, "<i4", buckets, offset).astype(np.int64)
    offset += buckets * 4
    if offset != len(data):
        raise ValueError(f"{path} is {len(data)} bytes, expected {offset}")
    return feature_weights, feature_bias, output_weights, output_bias, (mirrored, layout)


def truncating_divide(numerator, denominator):
    """Divides two integers, truncating toward zero as Java's integer division does."""
    quotient = abs(numerator) // abs(denominator)
    return quotient if (numerator < 0) == (denominator < 0) else -quotient


def evaluate_quantised(parameters, fen):
    """Returns the integer evaluation of a FEN position in centipawns from the side to move's view.

    parameters are as read_network returns them. This is the reference the engine must match.
    """
    feature_weights, feature_bias, output_weights, output_bias, (mirrored, layout) = parameters
    hidden = feature_bias.shape[0]
    king_buckets = feature_weights.shape[0] // INPUTS
    fields = fen.split()
    white = np.array(white_features(fields[0]), dtype=np.int64)
    bucket = output_bucket(len(white), output_weights.shape[0])
    output_weights = output_weights[bucket]
    output_bias = output_bias[bucket]
    _, white_rows = king_features(white[None, :], mirrored, layout, king_buckets)
    _, black_rows = king_features(black_features(white)[None, :], mirrored, layout, king_buckets)
    white_accumulator = (feature_bias.astype(np.int64) +
                         feature_weights[white_rows[0]].astype(np.int64).sum(0))
    black_accumulator = (feature_bias.astype(np.int64) +
                         feature_weights[black_rows[0]].astype(np.int64).sum(0))
    if fields[1] == "w":
        mover, other = white_accumulator, black_accumulator
    else:
        mover, other = black_accumulator, white_accumulator
    total = 0
    for accumulator, weights in ((mover, output_weights[:hidden]), (other, output_weights[hidden:])):
        clipped = np.clip(accumulator, 0, QA)
        total += int((clipped * clipped * weights.astype(np.int64)).sum())
    return truncating_divide((truncating_divide(total, QA) + int(output_bias)) * SCALE, QA * QB)


def evaluate_float(network, fen):
    """Returns the floating point network's evaluation of a FEN position in centipawns from the
    side to move's view."""
    fields = fen.split()
    device = next(network.parameters()).device
    white = torch.tensor([white_features(fields[0])], dtype=torch.long, device=device)
    white_to_move = torch.tensor([fields[1] == "w"], device=device)
    with torch.no_grad():
        return float(network(white, white_to_move)[0]) * SCALE


if __name__ == "__main__":
    import argparse

    parser = argparse.ArgumentParser(description="Evaluate FEN positions with a quantised network.")
    parser.add_argument("network", help="the quantised network file")
    parser.add_argument("fen", nargs="+", help="a FEN position, quoted")
    arguments = parser.parse_args()
    loaded = read_network(arguments.network)
    for position in arguments.fen:
        print(f"{evaluate_quantised(loaded, position):6d}  {position}")
