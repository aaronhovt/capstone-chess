"""Scores networks on the positions of a directory pack.py wrote, split into bands by the size of
each position's search score, so that networks can be compared on one fixed set of positions.

Each network is a checkpoint.pt train.py wrote, evaluated in floating point, or a quantised file,
evaluated with the integers the engine uses (see nnue.evaluate_quantised). For each band, and for
all positions together, the table gives:

    share    the band's share of the positions
    loss     train.py's loss with the target blending score and result by --wdl
    score    the loss against the search score alone, wdl 0
    result   the loss against the game result alone, wdl 1
    cp err   the median of |evaluation - search score| in centipawns
    bias     the mean of (evaluation - search score) * sign(search score) in centipawns, negative
             when the network scores the side ahead lower than the search did

The bands' bounds are the absolute search scores --bands gives; a position belongs to the band
whose lower bound its score's absolute value reaches and whose upper bound it does not. With the
default --wdl and no --limit, the loss over all positions of a checkpoint is the validation loss
train.py reports for it on the same directory. --limit scores only the first positions in shard
order, which is a random sample of them, since pack.py shuffles positions across and within shards.

Usage: python trainer/score.py data/packed-5-validation data/nets/gen5-512x8/checkpoint.pt
           nets/default.nnue
       python trainer/score.py data/packed-5-validation data/nets/a/checkpoint.pt
           data/nets/b/checkpoint.pt --bands 100,300,700 --wdl 0.25 --limit 2000000
"""

import argparse
import os

import numpy as np
import torch

import nnue
import train

# Positions evaluated at once.
BATCH = 16384


class FloatNetwork:
    """A checkpoint.pt network, evaluated in floating point."""

    def __init__(self, path, device):
        checkpoint = torch.load(path, map_location=device)
        self.network = nnue.Network(checkpoint["hidden"], checkpoint.get("buckets") or 1,
                                    checkpoint.get("king_layout") or "none").to(device)
        self.network.load_state_dict(checkpoint["network"])
        self.network.eval()

    def evaluate(self, features, white_to_move):
        """Returns the evaluations of a batch in centipawns from the side to move's view."""
        return self.network(features, white_to_move).float() * nnue.SCALE


class QuantisedNetwork:
    """A quantised network file, evaluated exactly as nnue.evaluate_quantised does."""

    def __init__(self, path, device):
        feature_weights, feature_bias, output_weights, output_bias, king = nnue.read_network(path)
        self.mirrored = king[0]
        self.layout = torch.from_numpy(king[1]).to(device)
        self.king_buckets = feature_weights.shape[0] // nnue.INPUTS
        self.buckets = output_weights.shape[0]
        rows = np.vstack([feature_weights, np.zeros((1, feature_weights.shape[1]), np.int16)])
        self.feature_weights = torch.from_numpy(rows.astype(np.float32)).to(device)
        self.feature_bias = torch.from_numpy(feature_bias.astype(np.float32)).to(device)
        self.output_weights = torch.from_numpy(output_weights.astype(np.int64)).to(device)
        self.output_bias = torch.from_numpy(output_bias).to(device)

    def accumulator(self, plain):
        """Returns one perspective's integer accumulators for a batch of its plain indices. The
        float32 sums are exact, as every partial sum stays far below 2 ** 24."""
        _, rows = nnue.king_features(plain, self.mirrored, self.layout, self.king_buckets)
        sums = torch.nn.functional.embedding_bag(rows, self.feature_weights, mode="sum",
                                                 padding_idx=self.king_buckets * nnue.INPUTS)
        return (sums + self.feature_bias).round().long()

    def evaluate(self, features, white_to_move):
        """Returns the evaluations of a batch in centipawns from the side to move's view."""
        white = self.accumulator(features)
        black = self.accumulator(nnue.black_features(features))
        mover = torch.where(white_to_move[:, None], white, black)
        other = torch.where(white_to_move[:, None], black, white)
        clipped = torch.cat([mover, other], dim=1).clamp(0, nnue.QA)
        bucket = nnue.output_bucket((features != nnue.PAD).sum(1), self.buckets)
        total = (clipped * clipped * self.output_weights[bucket]).sum(1)
        inner = torch.div(total, nnue.QA, rounding_mode="trunc") + self.output_bias[bucket]
        return torch.div(inner * nnue.SCALE, nnue.QA * nnue.QB, rounding_mode="trunc").float()


def load_network(path, device):
    """Returns a checkpoint.pt as a FloatNetwork and any other file as a QuantisedNetwork."""
    if path.endswith(".pt"):
        return FloatNetwork(path, device)
    return QuantisedNetwork(path, device)


def read_positions(directory, limit, device):
    """Returns the White perspective features, side to move, score and result of the first limit
    positions of a directory's shards in shard order, or of all of them when limit is None."""
    parts = []
    remaining = limit
    for path in train.shard_paths(directory):
        if remaining is not None and remaining <= 0:
            break
        records = np.fromfile(path, dtype=np.uint8).reshape(-1, train.RECORD_BYTES)
        if remaining is not None:
            records = records[:remaining]
            remaining -= len(records)
        parts.append(torch.from_numpy(records).to(device))
    return torch.cat(parts)


def evaluations(network, records):
    """Returns a network's evaluation of every record in centipawns, with the records' scores and
    results, scores in centipawns and results as 1, 0.5 or 0, all from the side to move's view."""
    evaluated, scores, results = [], [], []
    with torch.no_grad():
        for start in range(0, len(records), BATCH):
            features, white_to_move, score, result = train.decode_records(
                records[start:start + BATCH])
            evaluated.append(network.evaluate(features.long(), white_to_move))
            scores.append(score.float())
            results.append(result.float() / 2)
    return torch.cat(evaluated), torch.cat(scores), torch.cat(results)


def band_row(evaluation, score, result, wdl):
    """Returns the loss, score loss, result loss, median centipawn error and bias of positions."""
    prediction = torch.sigmoid(evaluation / nnue.SCALE)
    from_score = torch.sigmoid(score / nnue.SCALE)
    target = (1 - wdl) * from_score + wdl * result
    error = evaluation - score
    return (float(torch.mean((prediction - target) ** 2)),
            float(torch.mean((prediction - from_score) ** 2)),
            float(torch.mean((prediction - result) ** 2)),
            float(error.abs().median()),
            float(torch.mean(error * torch.sign(score))))


def parse_bands(text):
    """Returns the ascending positive bounds of a comma separated --bands value.

    Raises ValueError if a bound is not a positive integer or the bounds do not ascend.
    """
    try:
        bounds = [int(part) for part in text.split(",")]
    except ValueError:
        bounds = []
    if not bounds or any(bound <= 0 for bound in bounds) or bounds != sorted(set(bounds)):
        raise ValueError(f"--bands must be ascending positive scores, found {text}")
    return bounds


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("data", help="a directory pack.py wrote")
    parser.add_argument("networks", nargs="+",
                        help="checkpoint.pt files or quantised network files")
    parser.add_argument("--bands", default="100,300,700",
                        help="comma separated bounds of the score bands, default 100,300,700")
    parser.add_argument("--wdl", type=float, default=0.25,
                        help="weight of the game result in the loss's target, default 0.25")
    parser.add_argument("--limit", type=int, help="score only this many positions")
    arguments = parser.parse_args()

    try:
        bounds = parse_bands(arguments.bands)
    except ValueError as error:
        parser.error(str(error))
    if arguments.limit is not None and arguments.limit <= 0:
        parser.error("--limit must be positive")
    if not train.shard_paths(arguments.data):
        parser.error(f"{arguments.data} holds no shards")
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    networks = []
    for path in arguments.networks:
        if not os.path.isfile(path):
            parser.error(f"{path} is not a file")
        try:
            networks.append((path, load_network(path, device)))
        except (ValueError, KeyError, RuntimeError) as error:
            message = str(error)
            parser.error(message if path in message else f"{path}: {message}")

    records = read_positions(arguments.data, arguments.limit, device)
    print(f"{arguments.data}: {len(records):,} positions, wdl {arguments.wdl}, on {device}")
    scored = [(path, evaluations(network, records)) for path, network in networks]

    _, score, result = scored[0][1]
    magnitude = score.abs()
    edges = [0] + bounds
    bands = [(f"{low}-{high}", (magnitude >= low) & (magnitude < high))
             for low, high in zip(edges, bounds)]
    bands.append((f"{bounds[-1]}+", magnitude >= bounds[-1]))
    bands.append(("all", torch.ones_like(magnitude, dtype=torch.bool)))
    width = max(len(path) for path, _ in scored)
    print(f"{'band':>10} {'share':>6}  {'network':<{width}}  {'loss':>9} {'score':>9} "
          f"{'result':>9} {'cp err':>7} {'bias':>7}")
    for name, mask in bands:
        share = float(mask.float().mean())
        for path, (evaluation, _, _) in scored:
            if not bool(mask.any()):
                print(f"{name:>10} {share:6.1%}  {path:<{width}}  no positions")
                continue
            loss, from_score, from_result, error, bias = band_row(evaluation[mask], score[mask],
                                                                  result[mask], arguments.wdl)
            print(f"{name:>10} {share:6.1%}  {path:<{width}}  {loss:9.6f} {from_score:9.6f} "
                  f"{from_result:9.6f} {error:7.1f} {bias:7.1f}")


if __name__ == "__main__":
    main()
