"""Downloads the tar files of a Leela Chess Zero training run and converts them with leela.py.

The run's directory listing, by default https://storage.lczero.org/files/training_data/test80/,
names the tars and their sizes. Tars of the listed size 10,240 bytes or less are empty and are
left out. The tars dated from --first to --last inclusive (YYYYMMDD) are taken in the listing's
order, and of those every --stride-th one starting at --offset is used, so runs with the same
stride and different offsets use disjoint tars, such as a training set and a validation set.

Up to --connections tars are downloaded at once into --work, each checked against its listed
size, and each finished tar is converted by one of --workers processes into a text file in the
output directory (see leela.py) and then deleted. No new download starts while the positions kept
so far plus an estimate for the tars in progress reach --positions, so the result is about
--positions positions, a little over when the last tars finish.

The output directory keeps ledger.tsv, one line "<tar> <positions kept> <games>" per converted tar,
and settings.txt, the conversion options, which must match on a later run. A later run with the
same output directory continues: converted tars are skipped, a complete tar left in --work is
converted without downloading it again, a text file missing from the ledger is counted and added
to it, and a tar that failed to download or convert is tried again. Failures are printed and do
not stop the run.

Every request sends the User-Agent leela-data-fetch/1.0; the server refuses Python's default one.

The data is published under the Open Database License; see the run's LICENSE.txt.

Usage: python trainer/fetch_leela.py data/leela-test80 --positions 1000000000 --stride 16 [options]
"""

import argparse
import concurrent.futures
import os
import re
import time
import urllib.request

import leela

DEFAULT_RUN = "https://storage.lczero.org/files/training_data/test80/"
EMPTY_TAR_BYTES = 10240
LISTING_ROW = re.compile(
    r'href="(training-run\d+-[^"/]*-(\d{8})-\d{4}\.tar)">[^<]*</a>\s+\S+\s+\S+\s+(\d+)')
BLOCK_BYTES = 1 << 20
ATTEMPTS = 5
RETRY_SECONDS = 30
TIMEOUT_SECONDS = 120
USER_AGENT = "leela-data-fetch/1.0"


def open_url(url):
    """Opens url with USER_AGENT and the request timeout and returns the response."""
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    return urllib.request.urlopen(request, timeout=TIMEOUT_SECONDS)


def list_tars(run_url):
    """Returns (name, date, size) for each non-empty tar in the run's directory listing."""
    with open_url(run_url) as response:
        html = response.read().decode("utf-8", "replace")
    return [(name, date, int(size)) for name, date, size in LISTING_ROW.findall(html)
            if int(size) > EMPTY_TAR_BYTES]


def download(url, path, size):
    """Downloads a file to path, retrying, and returns None, or the error if every attempt failed
    or the file never had the expected size."""
    partial = path + ".part"
    error = None
    for attempt in range(1, ATTEMPTS + 1):
        try:
            received = 0
            with open_url(url) as response, \
                    open(partial, "wb") as file:
                while block := response.read(BLOCK_BYTES):
                    file.write(block)
                    received += len(block)
            if received == size:
                os.replace(partial, path)
                return None
            error = f"received {received:,} bytes, listed {size:,}"
        except OSError as exception:
            error = str(exception)
        if attempt < ATTEMPTS:
            time.sleep(RETRY_SECONDS * attempt)
    if os.path.exists(partial):
        os.remove(partial)
    return error


def read_ledger(path):
    """Returns the positions kept by each tar named in a ledger file."""
    kept = {}
    if os.path.exists(path):
        with open(path) as file:
            for line in file:
                name, positions, _ = line.split()
                kept[name] = int(positions)
    return kept


def count_lines(path):
    """Returns the number of lines in a file, or None if there is no such file."""
    if not os.path.exists(path):
        return None
    with open(path, "rb") as file:
        return sum(1 for _ in file)


def check_settings(path, settings, parser):
    """Writes the conversion settings to path, or stops if it holds different ones."""
    if os.path.exists(path):
        with open(path) as file:
            if file.read().strip() != settings:
                parser.error(f"{path} holds other conversion settings; use a new output directory")
    else:
        with open(path, "w") as file:
            file.write(settings + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("out", help="the directory for the text files, ledger and settings")
    parser.add_argument("--run", default=DEFAULT_RUN,
                        help="the run's directory URL, default test80")
    parser.add_argument("--work", help="the directory to download tars to, default <out>/downloads")
    parser.add_argument("--positions", type=int, default=1_000_000_000,
                        help="positions to keep in total, default 1,000,000,000")
    parser.add_argument("--first", default="00000000", help="the first date to take, YYYYMMDD")
    parser.add_argument("--last", default="99999999", help="the last date to take, YYYYMMDD")
    parser.add_argument("--stride", type=int, default=1, help="take every stride-th tar, default 1")
    parser.add_argument("--offset", type=int, default=0, help="the first tar taken, default 0")
    parser.add_argument("--connections", type=int, default=4,
                        help="downloads at once, default 4")
    parser.add_argument("--workers", type=int, default=4, help="converting processes, default 4")
    parser.add_argument("--sample", type=int, default=2, help="leela.py --sample, default 2")
    parser.add_argument("--skip-plies", type=int, default=16,
                        help="leela.py --skip-plies, default 16")
    parser.add_argument("--scale", type=float, default=250.0, help="leela.py --scale, default 250")
    parser.add_argument("--seed", type=int, default=1, help="leela.py --seed, default 1")
    arguments = parser.parse_args()
    if min(arguments.connections, arguments.workers, arguments.stride, arguments.sample,
           arguments.skip_plies) < 1 or not 0 <= arguments.offset < arguments.stride or \
            arguments.scale <= 0:
        parser.error("counts must be at least 1, --offset below --stride and --scale positive")

    run_url = arguments.run if arguments.run.endswith("/") else arguments.run + "/"
    work = arguments.work or os.path.join(arguments.out, "downloads")
    os.makedirs(arguments.out, exist_ok=True)
    os.makedirs(work, exist_ok=True)
    check_settings(os.path.join(arguments.out, "settings.txt"),
                   f"sample {arguments.sample} skip-plies {arguments.skip_plies} "
                   f"scale {arguments.scale} seed {arguments.seed}", parser)
    ledger_path = os.path.join(arguments.out, "ledger.tsv")
    kept = read_ledger(ledger_path)

    listed = [tar for tar in list_tars(run_url) if arguments.first <= tar[1] <= arguments.last]
    chosen = listed[arguments.offset::arguments.stride]
    for name, _, _ in chosen:
        if name not in kept:
            positions = count_lines(os.path.join(arguments.out, name[:-4] + ".txt"))
            if positions is not None:
                with open(ledger_path, "a") as ledger:
                    ledger.write(f"{name} {positions} -\n")
                kept[name] = positions
    pending = [tar for tar in chosen if tar[0] not in kept]
    total = sum(kept.get(tar[0], 0) for tar in chosen)
    converted_bytes = sum(tar[2] for tar in chosen if tar[0] in kept)
    print(f"{len(listed):,} tars listed in range, {len(chosen):,} chosen, "
          f"{len(chosen) - len(pending):,} converted with {total:,} positions", flush=True)

    start = time.time()
    downloaded_bytes = 0
    failures = []
    in_progress = {}
    queue = list(reversed(pending))
    with concurrent.futures.ThreadPoolExecutor(arguments.connections) as downloads, \
            concurrent.futures.ProcessPoolExecutor(arguments.workers) as conversions:
        def convert(path):
            return conversions.submit(leela.convert_tar, path, arguments.out, arguments.skip_plies,
                                      arguments.sample, arguments.scale, arguments.seed)

        def estimate():
            rate = total / converted_bytes if converted_bytes else 1.5e-3
            return total + rate * sum(tar[2] for _, tar in in_progress.values())

        def start_more():
            busy = sum(1 for kind, _ in in_progress.values() if kind == "download")
            waiting = sum(1 for kind, _ in in_progress.values() if kind == "convert")
            while queue and busy < arguments.connections and \
                    waiting < 2 * arguments.workers and estimate() < arguments.positions:
                tar = queue.pop()
                path = os.path.join(work, tar[0])
                if os.path.exists(path) and os.path.getsize(path) == tar[2]:
                    in_progress[convert(path)] = ("convert", tar)
                    waiting += 1
                else:
                    future = downloads.submit(download, run_url + tar[0], path, tar[2])
                    in_progress[future] = ("download", tar)
                    busy += 1

        start_more()
        while in_progress:
            done, _ = concurrent.futures.wait(in_progress,
                                              return_when=concurrent.futures.FIRST_COMPLETED)
            for future in done:
                kind, tar = in_progress.pop(future)
                path = os.path.join(work, tar[0])
                if kind == "download":
                    error = future.result()
                    if error:
                        failures.append(tar[0])
                        print(f"{tar[0]}: download failed, {error}", flush=True)
                        continue
                    downloaded_bytes += tar[2]
                    in_progress[convert(path)] = ("convert", tar)
                    continue
                try:
                    counts = future.result()
                except Exception as exception:
                    failures.append(tar[0])
                    print(f"{tar[0]}: conversion failed, {exception}", flush=True)
                    os.remove(path)
                    continue
                os.remove(path)
                if counts is None:
                    counts = {"positions kept": count_lines(
                        os.path.join(arguments.out, tar[0][:-4] + ".txt")), "games": "-"}
                with open(ledger_path, "a") as ledger:
                    ledger.write(f"{tar[0]} {counts['positions kept']} {counts['games']}\n")
                total += counts["positions kept"]
                converted_bytes += tar[2]
                hours = (time.time() - start) / 3600
                rate = downloaded_bytes / max(hours * 3600, 1) / 1e6
                print(f"{tar[0]}: {counts['positions kept']:,} kept, {total:,} in total, "
                      f"{rate:.1f} MB/s, {hours:.1f} h", flush=True)
            start_more()

    print(f"{total:,} positions in {arguments.out}, {len(failures)} failures"
          + (f": {' '.join(failures)}" if failures else ""))


if __name__ == "__main__":
    main()
