# Capstone Chess

A chess engine written in Java. It began as a STEM Academy capstone project at Essex High School
between January 2023 and May 2025 and has been developed continuously since. The repository holds
28,778 lines of Java and Javadoc across 86 source files and carries three front ends: a Swing
interface for playing the engine by hand, a UCI adapter that lets another program drive it, and a
testing package that validates move generation, search, and evaluation. It also holds the PyTorch
trainer for the engine's evaluation network.

## Requirements

JDK 25 or later. The build targets Java 25 and will not compile on an older release.

Neither the engine nor the graphical interface has dependencies beyond the JDK, so there is nothing
to download and no dependency manager to run.

Training an evaluation network needs Python with the PyTorch and NumPy versions pinned in
`trainer/requirements.txt`. Nothing else in the repository uses Python.

The project is developed on Windows and built primarily for it. `build.bat` is a Windows batch file
and its `compare` target depends on `git worktree` and on the script being able to invoke itself. On
Linux and other Unix-like systems the `Makefile` builds the UCI engine, and everything else compiles
and runs with the `javac` invocations shown below.

## Running a Release

Each entry on the [Releases](https://github.com/aaronhovt/capstone-chess/releases) page attaches
both jars, from 4.2 on also the UCI engine packaged for Windows, and from 4.3 on the graphical
interface packaged the same way.

`capstone-chess-gui.jar` is the graphical interface, described under Playing in the Game Window. It
is self contained, evaluation network, piece artwork, and opening book included.

```
java -jar capstone-chess-gui.jar
```

`capstone-chess-uci.jar` is the engine on its own, speaking UCI on standard input and output. It is
self contained, evaluation network included, and can be pointed at by a chess GUI or a match runner.
It has no opening book.

```
java -jar capstone-chess-uci.jar
```

It answers `uci`, `isready`, `ucinewgame`, `setoption`, `position`, `go`, `stop`, `ponderhit`, and
`quit`. The `position` command accepts `startpos` or `fen` with an optional `moves` list, and `go`
accepts `depth`, `nodes`, and `movetime` limits, the `wtime`, `btime`, `winc`, `binc`, and
`movestogo` clock, `infinite`, `ponder`, and `searchmoves`, which makes the search choose only from
the moves listed after it. Commands are read while a search runs, so `stop` plays the best move
found so far, and each finished iteration is reported in an `info` line with its depth, selective
depth, score, nodes, speed, share of the transposition table in use, time, and principal variation.

It has eight options. `Hash` is the transposition table in megabytes, 256 by default, and `Threads`
the number of search threads, one by default. A change to either applies from the next search, which
then starts with an empty table. `Move Overhead` is the milliseconds of the clock a search never
plans to spend. `MultiPV` searches and reports that many best lines instead of one. `Ponder` lets
the interface send `go ponder`, which searches the expected reply until `ponderhit` or `stop`
arrives, with the time spent pondering counted against the move's limits. With `UCI_Chess960` on,
castles are read and written as the king taking its own rook, as Chess960 interfaces expect. `fen`
reads castling rights in both the X-FEN and Shredder-FEN forms, so it sets up Chess960 positions as
well as standard ones. With `UCI_LimitStrength` on, the engine plays at about the rating `UCI_Elo`
sets, 150 to 2500 on the scale of Stockfish's option of the same name.
The engine identifies itself as `capstone-chess` followed by the version the jar was built as, such
as `capstone-chess 4.3`.

Started with the argument `bench`, it searches a fixed set of positions instead, prints the number of
nodes searched and the speed, and exits. The node count does not depend on the machine, so it
identifies the search a build carries.

```
java -jar capstone-chess-uci.jar bench
```

Each jar started without `--add-modules jdk.incubator.vector` starts Java again with it, so both
start faster as `java --add-modules jdk.incubator.vector -jar <jar>`.

`capstone-chess-<version>-windows-x64.zip` is the UCI engine bundled with its own Java runtime
for 64-bit Windows, which needs no Java installation. Unzip it and point a chess GUI or match
runner at `capstone-chess.exe`, which speaks UCI exactly as the UCI jar does. It starts with the
vector module already added and with the Java heap capped at 75% of physical memory, which bounds
the largest `Hash` it can allocate.

`capstone-chess-gui-<version>-windows-x64.zip` is the graphical interface for 64-bit Windows, which
needs no Java installation either. Unzip it and start `Capstone Chess.exe`, keeping it in its
folder. The program is not signed, so Windows may warn about it the first time; **More info** and
then **Run anyway** starts it.

A release documents one build. The repository moves ahead of it between releases, so build from
source to run current code.

## Playing in the Game Window

**New Game** chooses whether a person or the computer plays each side, how strongly the computer
plays, and the time control: a time per move, a fixed depth, or a game clock with an increment. The
computer plays at full strength or at one of ten limited levels, rated from about 150 to 2500 on the
scale of Stockfish's `UCI_Elo` option. At every strength it takes its first moves from the opening
book, at random but more often those that more of the book's lines play. **Move now**, or the space
bar, makes it play the best move it has found so far.

Pieces are moved by clicking or dragging. The arrow keys, Home, and End step through the game, as
does a click in the move list. Games are saved and loaded as PGN with their side lines, comments, and
marks, and positions are copied and loaded as FEN. Ctrl+V pastes either.

**Analysis mode** searches the position on the board until it changes, and shows up to five lines, an
evaluation bar, and an arrow for the best move. A move that differs from the game begins a side line.
**Review game** searches every position of a game, marks its brilliant and great moves and its
inaccuracies, mistakes, and blunders, shows a better line for the weak ones, and draws a graph of the
scores under the move list.

## Building from Source

Run `build.bat` from the repository root. With no argument it builds the `all` target.

The script locates a JDK by checking `JAVA_HOME`, then the directory holding the `javac` found on
`PATH`, then `%ProgramFiles%\Java\jdk-*`. It needs a directory holding `jar.exe` as well as
`javac.exe`, which the Oracle installer's shim directory on `PATH` does not provide.

| Target | Effect |
| --- | --- |
| `uci` | Compiles the engine and packages `capstone-chess-uci.jar` with the evaluation network inside it. |
| `gui` | Compiles the interface and packages `capstone-chess-gui.jar` with the evaluation network, the piece artwork, and the opening book inside it. |
| `perft` | Compiles `PerftSuite`. |
| `tactical` | Compiles `TacticalSuite`. |
| `book` | Compiles `OpeningBook`. |
| `match` | Compiles `SelfPlayMatch`. |
| `stats` | Compiles `SearchStatisticsRun`. |
| `datagen` | Compiles `TrainingDataRun`. |
| `rescore` | Compiles `RescoreRun`. |
| `spsa` | Compiles `SpsaTuner`. |
| `docs` | Writes the Javadoc to `out/docs` and reports what doclint finds in the comments. |
| `package` | Builds the `uci` target, bundles its jar with a Java runtime as `capstone-chess.exe`, and zips it with `LICENSE` and `NOTICE` under `out/package/`. `package <ref>` packages a revision, such as a release tag, instead of the working tree. |
| `package-gui` | Builds the `gui` target, bundles its jar with a Java runtime as `Capstone Chess.exe`, and zips it with `LICENSE` and `NOTICE` under `out/package-gui/`. `package-gui <ref>` packages a revision. |
| `compare` | Plays one revision against another. Described under Validation Tooling. |
| `all` | Every target above except `docs`, `package`, `package-gui`, and `compare`. This is the default. |
| `clean` | Removes `out/` and both jars, leaving the `jars/` cache alone. |

The `uci`, `gui`, `package`, and `package-gui` targets name the build by the newest release tag it
descends from, such as `4.3` for the tagged commit or `4.3-6-g<hash>` six commits past it, with
`-dirty` added for uncommitted changes. The two package targets refuse to build without a release
tag to name it by.

The suite targets compile only. Each one prints the command that runs what it just built, for
example:

```
java --add-modules jdk.incubator.vector -cp "out\tactical" engine.testing.TacticalSuite
```

On Linux and other Unix-like systems, `make` builds the UCI engine as one executable file named
`capstone-chess`, with the evaluation network inside it. It uses the JDK that `JAVA_HOME` names, or
else the one on `PATH`, and the file runs on the same one. `EXE=<name>` gives the file another name
and `EVALFILE=<network>` puts another network in it.

To build anything else without the batch script, compile an entry point directly. `javac` follows the
source path from there, so no file list is needed.

```
javac --release 25 --add-modules jdk.incubator.vector -nowarn -sourcepath src -d out/gui src/engine/EngineDriver.java
java --add-modules jdk.incubator.vector -cp out/gui engine.EngineDriver
```

Substitute another entry point for a different target: `src/engine/uci/UciEngine.java` for the UCI
engine, or any of the suite classes in `src/engine/testing`. None of them needs anything on the
classpath beyond its own output directory. Run from the repository root, they read the evaluation
network from `nets/default.nnue`, and the interface reads the piece artwork from `art/simple/` and
the opening book from `book/`. The build script copies the network into each output directory, and
the artwork and the book into the interface's, instead.

The evaluation network's arithmetic uses the incubating Vector API, so `javac` and `java` both need
`--add-modules jdk.incubator.vector`, and `java` prints a warning about the incubator module when it
starts. Every entry point run without the option starts Java again with it, at the cost of a
second JVM start, so `java -jar` works on both jars as it is.

## Validation Tooling

Every tool that makes a check exits with a non-zero status when the check fails, which is what
allows each one to gate a commit.

**PerftSuite** counts the leaf nodes of the move tree for seven reference positions and compares them
against published counts, to depth four by default. `--int-moves` takes the counts with the packed
int move generator instead of move objects. `--verify-hash` adds a walk checking that the
incrementally updated Zobrist hash of every position matches one computed from scratch.
`--verify-mutation` adds a walk checking that copying the board, making and unmaking a move, and
making and unmaking a null move each restore the position exactly, that the bitboards and piece
lists agree with the pieces on the board, that the int move generator produces exactly the legal
move list, and that making a move as a packed int matches making it as a move object.
`--verify-fen` adds a walk checking that every position written as FEN and read back gives the same
position. `--verify-nnue` adds a walk checking that the network accumulators the board keeps from
move to move match those computed from its pieces, on arriving at each position, after a null move
from it, and after its moves are unmade. The `divide`
subcommand breaks a single position down by root move, which is how a count mismatch gets
localized. Depths past five are expensive. This is the gate for any move generation change.

**TacticalSuite** searches nineteen positions grouped into mate, material, and draw categories. Each
position carries its own recorded depth, and it counts as solved only when the engine both plays an
accepted move and returns a score inside the band recorded against the position, so a mate found at
the wrong distance is a failure. `--workers` sets how many positions are searched at once and
defaults to one, which is the configuration to use when comparing runs, since each worker holds its
own transposition table. `--category` restricts the run and `--verbose` prints the detail of every
position. A depth argument overrides every recorded depth, and overriding downward is expected to
fail positions. This is the gate for any search or evaluation change.

**OpeningBook** verifies the 33,398-line book at `book/openings.txt`, or a book at a given path. A line
holds the moves of one opening in long algebraic notation, its ECO code, and its name, separated by
tabs.

**SelfPlayMatch** plays two engine processes against each other over paired openings, each opening
played twice with the colours reversed. Both sides run under the same node limit, 100,000 per move by
default, the same move time, or the same clock. It reports the result, an Elo estimate with a
confidence interval, and the time and mean depth of each engine. Adjudication from the reported
scores is on by default; `--no-adjudication` plays every game out, which matters when the two sides
evaluate on different scales, because asymmetric resign thresholds confound the result. `--sprt`
stops the match once a sequential test settles it. The suite exits with status 2 on a usage error
and 1 when the match itself fails. Run the class with `--help` for the full option list.

Matches are normally started through the build script:

```
build compare <first-ref> [second-ref] [match options]
```

A ref is anything git resolves to a commit. The first is engine A and the second is engine B, and the
word `working` stands for the working tree in either position, so an uncommitted change can be played
against a commit. Leaving the second ref out plays the working tree as engine B. Everything after the
refs is passed to `SelfPlayMatch` unchanged. The jar built from a revision is cached in `jars/` under
its commit hash and reused, so a baseline is built once. Only revisions carrying the `uci` target can
be built this way, which sets the oldest ref a comparison can reach back to.

**SearchStatisticsRun** plays self-play games under the conditions of a node-limited match, 100,000
nodes a move by default, and reports what the search did in them: where its nodes went, how often
each pruning and reduction fired, how well its moves were ordered, and how its iterations and
aspiration windows behaved.

**SpsaTuner** tunes the search constants that `Tunable` reads, by simultaneous perturbation
stochastic approximation. Each iteration starts two engines from the UCI jar, one with every
parameter raised by its perturbation size and one with every parameter lowered by it, passing the
values as `-Dtune.NAME=value` system properties, plays one pair of games between them under a node
limit, a move time, or a clock, and moves each parameter towards the side that scored better.
`tune/search.txt` and `tune/time.txt` list the search and time management parameters with their
bounds and step schedules. The values and totals are written to a state file after every pair, so
a stopped run resumes where it left off.

```
java --add-modules jdk.incubator.vector -cp "out\spsa" engine.testing.SpsaTuner --params tune/search.txt --iterations 20000 --movetime 55 --concurrency 8
```

## Network Training

The engine evaluates positions with a network trained on its own games.

**TrainingDataRun**, built by the `datagen` target, plays self-play games at a node limit, 5,000
nodes a move by default, each from a book opening followed by a few random moves. It writes every
position searched in them that is not in check, not answered by a capture or a promotion, and not
scored as mate, one per line as `<fen> | <score> | <result>`: the search score in centipawns and the
game result, both from White's point of view. The output file is appended to, so runs with different
seeds can add to one file.

`trainer/prepare.py` converts that text into the arrays `trainer/train.py` reads. The trainer fits
the network to a blend of the search score and the game result and writes the quantised network
every few epochs. `trainer/nnue.py` defines the network, its file format, and an integer reference
evaluation that the engine's implementation reproduces exactly. `trainer/pack.py` packs the text
into shuffled shards of fixed-size records for training sets too large to hold in memory, which
`train.py` streams one shard at a time, holding out the positions of a separately packed file.

```
python trainer/prepare.py data/training.txt data/training
python trainer/train.py data/training data/nets/first
```

```
python trainer/pack.py data/packed data/gen-4/chunk-4.txt data/gen-4/chunk-5.txt
python trainer/pack.py data/packed-validation data/gen-4/validation-99.txt
python trainer/train.py data/packed data/nets/fourth --validation-data data/packed-validation
```

A trained network becomes the engine's by replacing `nets/default.nnue`, which the build packages
into both jars. `trainer/requirements.txt` gives the command that installs the pinned PyTorch build
into a virtual environment at the repository root.

## Architecture

| Package | Lines | Responsibility |
| --- | --- | --- |
| `engine` | 190 | The alliance type and the entry point that opens the interface. |
| `engine.board` | 4,153 | Board state with piece bitboards, the move class and packed int moves, FEN reading and writing, the int move generator with castling in standard chess and Chess960, attack detection with magic bitboard tables for the sliding pieces, make and unmake, Zobrist hashing, and the evaluation network's accumulators, kept as moves are made and unmade. |
| `engine.piece` | 746 | The piece types and the immutable piece objects the board holds, one shared instance for each moved piece on each square. |
| `engine.player` | 302 | Per-colour move lists and check, mate, and castling state. |
| `engine.search` | 5,195 | Search, move ordering, history tables, tunable search constants, transposition table, evaluation cache, the mop-up scoring of bare king endings, static exchange evaluation, the division of a game clock among moves, the limited strength levels, and search statistics. |
| `engine.network` | 806 | The evaluation network: reading its weights from the trainer's file format, updating its 16-bit accumulators and computing its output from a pair of them with the Vector API, and starting Java again with the Vector API module when it is missing. |
| `engine.gui` | 9,079 | The Swing interface: the board with its evaluation bar, the move list with side lines, the game clocks, the engine panel, analysis mode, the game review with its graph, PGN reading and writing, the computer's opening moves, the game setup dialog, the settings kept between runs, and the reader that draws the SVG piece artwork as shapes. |
| `engine.testing` | 7,264 | Perft and tactical suites, the opening book, the self-play harness with its match statistics and adjudication, the search statistics, training data and rescoring runs, and the SPSA tuner. |
| `engine.uci` | 1,043 | The UCI adapter and the fixed search bench. |

Outside the source tree, `art/` holds the piece artwork and the program's icon, `book/` holds the
opening book, `nets/` holds the evaluation network the jars are built with, `trainer/` holds the
Python scripts that train it, and `tune/` holds the parameter lists of the SPSA tuner.
`match-nps.sh` reports the engine's speed from the logs of a move time match.

## Current Capability

Move generation runs on bitboards, with magic bitboard tables for the sliding pieces, castles in
Chess960 as well as standard chess, matches the published perft counts at the tested depths, and
passes the hash consistency, make and unmake, FEN round trip, and network accumulator walks.

Search is a fail-soft negamax alpha-beta with principal variation search, iterative deepening,
aspiration windows, Lazy SMP across threads that each keep their own history tables, a
transposition table, and a quiescence search with delta pruning and pruning of losing captures by
static exchange evaluation. It extends checks and singular table moves, a singular move by two
plies when every other move falls short by a further margin, and searches a table move that is not
singular one ply shallower when its table score reaches beta. It cuts off nodes where the singular
test finds several moves reaching beta and nodes whose window lies beyond the nearest possible
mate, and prunes with null moves verified at depth, ProbCut, reverse futility pruning with a
margin one ply smaller while the static evaluation is improving, futility pruning, razoring, late
move pruning, and pruning of captures and quiet moves that lose material by static exchange
evaluation. Nodes the transposition table holds no move for are searched at reduced depth. Late
move reductions are logarithmic, one ply less for quiet moves with a good history and continuation
history and at open-window nodes, and one ply more when the table move is a singular quiet move.
Moves are ordered by killer moves, countermoves, history, continuation history after the previous
two moves, and static exchange evaluation. The search constants were tuned with the SPSA tuner.

Under a clock it plans the remaining time divided by the moves to go, thirty when the command
names none, plus three quarters of the increment, and never plans to spend the last Move Overhead
milliseconds of the clock. It starts no iteration once that share has passed, scaled up while the
best move keeps changing and down once it has held for several iterations, lengthened or shortened
as the best move took less or more of the root search, and cut to a tenth when there is only one
move to choose from. It stops outright at three times the share.

Evaluation is a network of 768 inputs, one for each piece type of each colour on each square,
feeding an accumulator of 1024 values for each side, a squared clipped ReLU, and one output, whose
weights come in eight sets chosen by the number of pieces on the board. The accumulators are updated
as moves are made and unmade, and the network is computed in integer arithmetic on 16-bit
accumulators with the Vector API. The network in `nets/` was trained on one billion positions from
the self-play games of the third network. Each earlier network was trained on the games of the one
before it, and the first on the games of the hand-tuned evaluators. Endings in which one side has
only its king against enough material to mate are scored by a mop-up rule that drives the bare king
to the edge, and positions drawn by material are scored zero.

In a gauntlet of 2,408 games at 60 seconds plus 0.6 seconds a move, played single-threaded with
256 MB of hash for every engine against Seer 2.4.0, Koivisto 6.0, Halogen 12, and Serendipity 1.0,
revision f996593 rated 3501 ± 10 on the CCRL Blitz scale, fitted with Ordo using those four engines'
CCRL Blitz ratings as anchors. Seer 2.4.0 and Koivisto 6.0 are rated below it and Halogen 12 and
Serendipity 1.0 above. The self-play harness measures the difference between two revisions of this
engine and nothing else, so it shows whether a change helped, while a gauntlet against rated engines
is what says where the engine stands.

## Acknowledgments

The engine began from Amir Afghani's [BlackWidow-Chess](https://github.com/amir650/BlackWidow-Chess)
and his video walkthrough of it, which supplied the original board, move, piece, player, and Swing
interface classes. Those classes have since been reworked, and the search, evaluation, bitboard
move generation, and testing code were written for this project.

## License

MIT. See [LICENSE](LICENSE). The code derived from BlackWidow-Chess is distributed under the MIT
License with its author's written permission, as [NOTICE](NOTICE) records. The piece artwork in
`art/` is by Cburnett and is used under the 3-clause BSD License, whose terms NOTICE carries.

## Contact

Questions and suggestions are welcome at aaronho.vt@gmail.com, or as an issue on this repository.
