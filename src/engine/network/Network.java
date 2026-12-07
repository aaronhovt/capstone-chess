package engine.network;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * The weights of the evaluation network, and the arithmetic that computes its output from a pair
 * of accumulators. The network has {@link #INPUTS} inputs for each of {@link #kingBuckets()}
 * king buckets, an accumulator of {@link #hidden()} values for each side computed from one shared
 * weight matrix, a squared clipped ReLU, and one output. The output weights and bias come in
 * {@link #buckets()} sets, and the number of pieces on the board chooses the set an evaluation
 * uses.
 * <p>
 * Each piece sets one input in each side's accumulator, given by {@link #featureIndex}. Which
 * inputs a side's pieces set depends on that side's king square through its king key,
 * {@link #kingKey}: the key names the king bucket whose inputs are used and whether the board is
 * mirrored left to right for that side. An accumulator is the feature bias plus the feature weight
 * rows of the pieces on the board, and is kept by {@link engine.board.Board} as moves are made
 * and unmade; a move that changes a side's king key changes every input of that side's
 * accumulator.
 * <p>
 * The weights are read from the quantised file the trainer writes (trainer/nnue.py describes the
 * format), and the evaluation is integer arithmetic that reproduces trainer/nnue.py's
 * evaluate_quantised exactly. Accumulators hold 16-bit values, and a network whose accumulator
 * values could fall outside that range on some board is rejected when it is read. The default
 * network is read once, from the classpath resource {@value #DEFAULT_NETWORK} or, failing that,
 * the file of that name under the working directory, and is shared read-only by every board and
 * thread.
 * <p>
 * The arithmetic uses the Vector API, so java must be started with
 * {@code --add-modules jdk.incubator.vector}; {@link VectorModule#relaunchIfMissing} does that for
 * a program started without it.
 *
 * @author Aaron Ho
 */
public final class Network {

  /**
   * The path of the default network, as a classpath resource and relative to the working
   * directory.
   */
  public static final String DEFAULT_NETWORK = "nets/default.nnue";

  /** The number of inputs of one king bucket: six piece types of two colours on 64 squares. */
  public static final int INPUTS = 768;

  /**
   * The quantisation factor of the feature weights and biases, and the ceiling accumulator values
   * are clipped to.
   */
  public static final int QA = 255;

  /** The quantisation factor of the output weights. */
  public static final int QB = 1024;

  /** The factor that turns the network's output into centipawns. */
  public static final int SCALE = 400;

  /** The four bytes every network file starts with. */
  private static final int MAGIC = 'C' | 'C' << 8 | 'N' << 16 | 'N' << 24;

  /** The network file format with one set of output weights. */
  private static final int SINGLE_BUCKET_VERSION = 1;

  /** The network file format that gives the number of output buckets. */
  private static final int BUCKETED_VERSION = 2;

  /** The network file format that also gives the king buckets and the king bucket layout. */
  private static final int KING_BUCKETED_VERSION = 3;

  /**
   * The number of bytes before the weights in a single bucket file: the magic and six int32
   * fields.
   */
  private static final int SINGLE_BUCKET_HEADER_BYTES = 28;

  /**
   * The number of bytes before the weights in a bucketed file: the magic and seven int32 fields.
   */
  private static final int BUCKETED_HEADER_BYTES = 32;

  /** The number of squares in the king bucket layout of a king bucketed file. */
  private static final int LAYOUT_SQUARES = 64;

  /**
   * The number of bytes before the weights in a king bucketed file: the magic, nine int32 fields,
   * and the layout's {@value #LAYOUT_SQUARES} bytes.
   */
  private static final int KING_BUCKETED_HEADER_BYTES = 40 + LAYOUT_SQUARES;

  /** The value that turns a square into the square of the same rank on the mirrored file. */
  private static final int HORIZONTAL_FLIP = 7;

  /** The first file, numbered from the a-file as 0, that a mirrored network mirrors. */
  private static final int FIRST_MIRRORED_FILE = 4;

  /** The most pieces a board holds; the bucket count must divide it. */
  private static final int MAX_PIECES = 32;

  /** The number of pieces, the two kings, below which no bucket starts. */
  private static final int MIN_PIECES = 2;

  /** The number of inputs each colour's pieces occupy. */
  private static final int COLOUR_INPUTS = 384;

  /** The number of inputs each piece type occupies. */
  private static final int TYPE_INPUTS = 64;

  /** The value that turns an engine square, numbered from a8, into a square numbered from a1. */
  private static final int VERTICAL_FLIP = 56;

  /** The default network, read when this class is first used. */
  private static final Network DEFAULT = loadDefault();

  /** The size of each side's accumulator. */
  private final int hidden;

  /** The number of king buckets. */
  private final int kingBuckets;

  /** The king key of each engine square for White's accumulator, then for Black's. */
  private final int[][] kingKeys;

  /**
   * The feature weights, {@link #kingBuckets} times {@link #INPUTS} rows of {@link #hidden}
   * values, indexed by feature.
   */
  private final short[][] featureWeights;

  /** The feature biases, {@link #hidden} values. */
  private final short[] featureBias;

  /** The number of sets of output weights and biases. */
  private final int buckets;

  /** The output bucket of each piece count from 0 to {@link Long#SIZE}. */
  private final int[] bucketOfPieceCount;

  /**
   * The output weights applied to the side to move's accumulator, {@link #hidden} values per
   * bucket.
   */
  private final int[][] moverWeights;

  /**
   * The output weights applied to the other side's accumulator, {@link #hidden} values per bucket.
   */
  private final int[][] otherWeights;

  /** The output bias of each bucket, in units of QA * QB. */
  private final int[] outputBias;

  /**
   * The number of steps of the output sum whose products of a clipped value squared and an output
   * weight an int lane can hold the sum of, from {@link VectorArithmetic#productsPerLane}.
   */
  private final int productsPerLane;

  /**
   * Creates a network from the contents of a network file.
   *
   * @param data The bytes of the file.
   * @throws IllegalArgumentException If the bytes are not a network file this class reads.
   * @throws IllegalStateException If the module {@value VectorModule#NAME} is not in the boot
   *                               layer.
   */
  private Network(final byte[] data) {
    if (!VectorModule.isPresent()) {
      throw new IllegalStateException("The evaluation network needs the module " +
              VectorModule.NAME + ". Start java with --add-modules " + VectorModule.NAME + ".");
    }
    final ByteBuffer buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    if (data.length < SINGLE_BUCKET_HEADER_BYTES || buffer.getInt() != MAGIC) {
      throw new IllegalArgumentException("Not a network file.");
    }
    final int version = buffer.getInt();
    final int inputs = buffer.getInt();
    this.hidden = buffer.getInt();
    final int qa = buffer.getInt();
    final int qb = buffer.getInt();
    final int scale = buffer.getInt();
    final int headerBytes;
    final boolean mirrored;
    final byte[] layout = new byte[LAYOUT_SQUARES];
    if (version == SINGLE_BUCKET_VERSION) {
      headerBytes = SINGLE_BUCKET_HEADER_BYTES;
      this.buckets = 1;
      this.kingBuckets = 1;
      mirrored = false;
    } else if (version == BUCKETED_VERSION && data.length >= BUCKETED_HEADER_BYTES) {
      headerBytes = BUCKETED_HEADER_BYTES;
      this.buckets = buffer.getInt();
      this.kingBuckets = 1;
      mirrored = false;
    } else if (version == KING_BUCKETED_VERSION && data.length >= KING_BUCKETED_HEADER_BYTES) {
      headerBytes = KING_BUCKETED_HEADER_BYTES;
      this.buckets = buffer.getInt();
      this.kingBuckets = buffer.getInt();
      final int mirrorFlag = buffer.getInt();
      if (mirrorFlag != 0 && mirrorFlag != 1) {
        throw new IllegalArgumentException("Unsupported network mirror flag " + mirrorFlag + ".");
      }
      mirrored = mirrorFlag == 1;
      buffer.get(layout);
    } else {
      throw new IllegalArgumentException("Unsupported network file version " + version + ".");
    }
    if (inputs != INPUTS || qa != QA || qb != QB || scale != SCALE || this.hidden <= 0 ||
            this.buckets <= 0 || MAX_PIECES % this.buckets != 0 || this.kingBuckets <= 0 ||
            this.kingBuckets > LAYOUT_SQUARES) {
      throw new IllegalArgumentException("Unsupported network: version " + version + ", inputs " +
              inputs + ", hidden " + this.hidden + ", QA " + qa + ", QB " + qb + ", scale " +
              scale + ", buckets " + this.buckets + ", king buckets " + this.kingBuckets + ".");
    }
    for (final byte bucket : layout) {
      if (bucket < 0 || bucket >= this.kingBuckets) {
        throw new IllegalArgumentException("The king bucket layout names bucket " + bucket +
                " of a network with " + this.kingBuckets + " king buckets.");
      }
    }
    this.kingKeys = kingKeys(layout, mirrored);
    final int featureRows = this.kingBuckets * INPUTS;
    if (this.hidden % VectorArithmetic.LANES != 0) {
      throw new IllegalArgumentException("A hidden size of " + this.hidden + " is not a multiple " +
              "of the " + VectorArithmetic.LANES + " values the arithmetic handles at once.");
    }
    final int piecesPerBucket = MAX_PIECES / this.buckets;
    this.bucketOfPieceCount = new int[Long.SIZE + 1];
    for (int pieceCount = 0; pieceCount <= Long.SIZE; pieceCount++) {
      this.bucketOfPieceCount[pieceCount] =
              Math.min(Math.max(pieceCount - MIN_PIECES, 0) / piecesPerBucket, this.buckets - 1);
    }
    final long expected = headerBytes + 2L * (featureRows * (long) this.hidden + this.hidden +
            2L * this.buckets * this.hidden) + 4L * this.buckets;
    if (data.length != expected) {
      throw new IllegalArgumentException("A network of hidden size " + this.hidden + ", " +
              this.buckets + " buckets and " + this.kingBuckets + " king buckets is " + expected +
              " bytes, found " + data.length + ".");
    }
    this.featureWeights = new short[featureRows][];
    for (int feature = 0; feature < featureRows; feature++) {
      this.featureWeights[feature] = readShorts(buffer, this.hidden);
    }
    this.featureBias = readShorts(buffer, this.hidden);
    this.moverWeights = new int[this.buckets][];
    this.otherWeights = new int[this.buckets][];
    for (int bucket = 0; bucket < this.buckets; bucket++) {
      this.moverWeights[bucket] = readShortsAsInts(buffer, this.hidden);
      this.otherWeights[bucket] = readShortsAsInts(buffer, this.hidden);
    }
    this.outputBias = new int[this.buckets];
    for (int bucket = 0; bucket < this.buckets; bucket++) {
      this.outputBias[bucket] = buffer.getInt();
    }
    final int[][] outputWeights = new int[2 * this.buckets][];
    System.arraycopy(this.moverWeights, 0, outputWeights, 0, this.buckets);
    System.arraycopy(this.otherWeights, 0, outputWeights, this.buckets, this.buckets);
    this.productsPerLane = VectorArithmetic.productsPerLane(outputWeights, QA);
    final int largestAccumulator = largestAccumulatorMagnitude();
    if (largestAccumulator > Short.MAX_VALUE) {
      throw new IllegalArgumentException("An accumulator value of this network can reach " +
              largestAccumulator + ", beyond the 16-bit range the accumulators hold.");
    }
  }

  /**
   * Returns the king key of every engine square for each side: the king bucket the layout gives
   * the square, seen from that side and mirrored onto the a- to d-files when the network is
   * mirrored, shifted left one bit, with the low bit set when the square is mirrored.
   *
   * @param layout The king bucket of each square numbered from a1 as seen from the side, read
   *               after the mirroring.
   * @param mirrored Whether a king on the e- to h-files mirrors the board for its side.
   * @return The keys, White's squares first.
   */
  private static int[][] kingKeys(final byte[] layout, final boolean mirrored) {
    final int[][] keys = new int[2][LAYOUT_SQUARES];
    for (int side = 0; side < 2; side++) {
      for (int square = 0; square < LAYOUT_SQUARES; square++) {
        final int relative = side == 0 ? square ^ VERTICAL_FLIP : square;
        final boolean flip = mirrored && (relative & HORIZONTAL_FLIP) >= FIRST_MIRRORED_FILE;
        final int seen = flip ? relative ^ HORIZONTAL_FLIP : relative;
        keys[side][square] = layout[seen] << 1 | (flip ? 1 : 0);
      }
    }
    return keys;
  }

  /**
   * Returns a bound on the magnitude of every accumulator value: the largest, over the king
   * buckets and the hidden units, of the unit's bias magnitude plus the {@value #MAX_PIECES}
   * largest magnitudes of its feature weights in that king bucket.
   *
   * @return The bound.
   */
  private int largestAccumulatorMagnitude() {
    final int[] magnitudes = new int[INPUTS];
    int largest = 0;
    for (int kingBucket = 0; kingBucket < this.kingBuckets; kingBucket++) {
      final int first = kingBucket * INPUTS;
      for (int unit = 0; unit < this.hidden; unit++) {
        for (int feature = 0; feature < INPUTS; feature++) {
          magnitudes[feature] = Math.abs(this.featureWeights[first + feature][unit]);
        }
        Arrays.sort(magnitudes);
        int bound = Math.abs(this.featureBias[unit]);
        for (int rank = 0; rank < MAX_PIECES; rank++) {
          bound += magnitudes[INPUTS - 1 - rank];
        }
        largest = Math.max(largest, bound);
      }
    }
    return largest;
  }

  /**
   * Reads the next values of a buffer as 16-bit integers, advancing its position past them.
   *
   * @param buffer The buffer to read, in little-endian order.
   * @param count The number of values to read.
   * @return The values.
   */
  private static short[] readShorts(final ByteBuffer buffer, final int count) {
    final short[] values = new short[count];
    for (int i = 0; i < count; i++) {
      values[i] = buffer.getShort();
    }
    return values;
  }

  /**
   * Reads the next values of a buffer as 16-bit integers, advancing its position past them.
   *
   * @param buffer The buffer to read, in little-endian order.
   * @param count The number of values to read.
   * @return The values, widened to ints.
   */
  private static int[] readShortsAsInts(final ByteBuffer buffer, final int count) {
    final int[] values = new int[count];
    for (int i = 0; i < count; i++) {
      values[i] = buffer.getShort();
    }
    return values;
  }

  /**
   * Returns the default network, which is read when this class is first used and shared by every
   * caller. If it cannot be read, that first use throws {@link ExceptionInInitializerError}, and
   * every later use throws {@link NoClassDefFoundError}.
   *
   * @return The network read from {@value #DEFAULT_NETWORK}.
   */
  public static Network get() {
    return DEFAULT;
  }

  /**
   * Reads a network from a file.
   *
   * @param path The network file.
   * @return The network.
   * @throws IOException If the file cannot be read.
   * @throws IllegalArgumentException If the file is not a network file this class reads.
   * @throws IllegalStateException If the module {@value VectorModule#NAME} is not in the boot
   *                               layer.
   */
  public static Network load(final Path path) throws IOException {
    return new Network(Files.readAllBytes(path));
  }

  /**
   * Reads the default network from the classpath, or from the working directory if the classpath
   * does not hold it.
   *
   * @return The default network.
   * @throws IllegalStateException If neither place holds a readable network.
   */
  private static Network loadDefault() {
    try (InputStream resource = Network.class.getResourceAsStream("/" + DEFAULT_NETWORK)) {
      if (resource != null) {
        return new Network(resource.readAllBytes());
      }
      return load(Path.of(DEFAULT_NETWORK));
    } catch (final IOException | IllegalArgumentException exception) {
      throw new IllegalStateException("The evaluation network " + DEFAULT_NETWORK + " could not " +
              "be read from the classpath or the working directory.", exception);
    }
  }

  /**
   * Returns the size of each side's accumulator.
   *
   * @return The number of values in one side's accumulator.
   */
  public int hidden() {
    return this.hidden;
  }

  /**
   * Returns the number of sets of output weights and biases.
   *
   * @return The number of output buckets.
   */
  public int buckets() {
    return this.buckets;
  }

  /**
   * Returns the output bucket an evaluation uses: the number of pieces beyond the two kings,
   * divided by the number of piece counts each bucket covers, and capped at the last bucket.
   *
   * @param pieceCount The number of pieces on the board, kings included, from 0 to
   *                   {@link Long#SIZE}.
   * @return The bucket, from 0 to {@link #buckets()} - 1.
   */
  public int bucket(final int pieceCount) {
    return this.bucketOfPieceCount[pieceCount];
  }

  /**
   * Returns the number of king buckets.
   *
   * @return The number of king buckets, 1 for a network without them.
   */
  public int kingBuckets() {
    return this.kingBuckets;
  }

  /**
   * Returns the king key of one side's accumulator, which {@link #featureIndex} takes. Two king
   * squares with the same key give the side's pieces the same inputs.
   *
   * @param perspectiveWhite {@code true} for White's accumulator, {@code false} for Black's.
   * @param kingSquare The square of that side's king, numbered from a8 as the engine numbers
   *                   squares.
   * @return The king key, 0 for every square of a network without king buckets or mirroring.
   */
  public int kingKey(final boolean perspectiveWhite, final int kingSquare) {
    return this.kingKeys[perspectiveWhite ? 0 : 1][kingSquare];
  }

  /**
   * Returns the input a piece sets in one side's accumulator.
   *
   * @param perspectiveWhite {@code true} for White's accumulator, {@code false} for Black's.
   * @param pieceWhite {@code true} if the piece is White's.
   * @param pieceType The piece type's ordinal: pawn, knight, bishop, rook, queen, king.
   * @param square The piece's square, numbered from a8 as the engine numbers squares.
   * @param kingKey The king key of the accumulator's side, from {@link #kingKey}.
   * @return The feature index, from 0 to {@link #kingBuckets()} * {@link #INPUTS} - 1.
   */
  public static int featureIndex(final boolean perspectiveWhite, final boolean pieceWhite,
                                 final int pieceType, final int square, final int kingKey) {
    return (kingKey >>> 1) * INPUTS + (perspectiveWhite == pieceWhite ? 0 : COLOUR_INPUTS) +
            pieceType * TYPE_INPUTS +
            ((perspectiveWhite ? square ^ VERTICAL_FLIP : square)
                    ^ (kingKey & 1) * HORIZONTAL_FLIP);
  }

  /**
   * Sets an accumulator to the feature biases.
   *
   * @param accumulator The accumulator, {@link #hidden()} values.
   */
  public void reset(final short[] accumulator) {
    System.arraycopy(this.featureBias, 0, accumulator, 0, this.hidden);
  }

  /**
   * Adds a feature's weight row to an accumulator.
   *
   * @param accumulator The accumulator, {@link #hidden()} values.
   * @param feature The feature index.
   */
  public void add(final short[] accumulator, final int feature) {
    VectorArithmetic.add(accumulator, this.featureWeights[feature]);
  }

  /**
   * Writes into one accumulator another accumulator with one feature removed and one added.
   *
   * @param source The accumulator read, {@link #hidden()} values.
   * @param destination The accumulator written, {@link #hidden()} values.
   * @param removed The feature index removed.
   * @param added The feature index added.
   */
  public void move(final short[] source, final short[] destination, final int removed,
                   final int added) {
    VectorArithmetic.move(source, destination, this.featureWeights[removed],
            this.featureWeights[added]);
  }

  /**
   * Writes into one accumulator another accumulator with two features removed and one added.
   *
   * @param source The accumulator read, {@link #hidden()} values.
   * @param destination The accumulator written, {@link #hidden()} values.
   * @param removed The first feature index removed.
   * @param alsoRemoved The second feature index removed.
   * @param added The feature index added.
   */
  public void capture(final short[] source, final short[] destination, final int removed,
                      final int alsoRemoved, final int added) {
    VectorArithmetic.capture(source, destination, this.featureWeights[removed],
            this.featureWeights[alsoRemoved], this.featureWeights[added]);
  }

  /**
   * Writes into one accumulator another accumulator with two features removed and two added.
   *
   * @param source The accumulator read, {@link #hidden()} values.
   * @param destination The accumulator written, {@link #hidden()} values.
   * @param removed The first feature index removed.
   * @param alsoRemoved The second feature index removed.
   * @param added The first feature index added.
   * @param alsoAdded The second feature index added.
   */
  public void castle(final short[] source, final short[] destination, final int removed,
                     final int alsoRemoved, final int added, final int alsoAdded) {
    VectorArithmetic.castle(source, destination, this.featureWeights[removed],
            this.featureWeights[alsoRemoved], this.featureWeights[added],
            this.featureWeights[alsoAdded]);
  }

  /**
   * Returns the evaluation of a position from its two accumulators.
   *
   * @param mover The side to move's accumulator, {@link #hidden()} values.
   * @param other The other side's accumulator, {@link #hidden()} values.
   * @param pieceCount The number of pieces on the board, kings included, which chooses the output
   *                   bucket.
   * @return The evaluation in centipawns from the side to move's point of view.
   */
  public int evaluate(final short[] mover, final short[] other, final int pieceCount) {
    final int bucket = bucket(pieceCount);
    final long sum = VectorArithmetic.squaredClippedProducts(mover, other,
            this.moverWeights[bucket], this.otherWeights[bucket], (short) QA,
            this.productsPerLane);
    return (int) ((sum / QA + this.outputBias[bucket]) * SCALE / ((long) QA * QB));
  }
}
