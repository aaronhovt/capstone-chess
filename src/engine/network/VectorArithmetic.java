package engine.network;

import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.LongVector;
import jdk.incubator.vector.ShortVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorShape;
import jdk.incubator.vector.VectorSpecies;

/**
 * The accumulator and evaluation loops of {@link Network}, written with the Vector API. Every
 * array it is given must hold a multiple of {@link #LANES}
 * values, and short arithmetic wraps, so the caller must guarantee that every accumulator value
 * written fits in a short.
 * <p>
 * This class must only be loaded when the module {@value VectorModule#NAME} is in the boot layer.
 *
 * @author Aaron Ho
 */
final class VectorArithmetic {

  /** The species of short vector, the platform's preferred, used for accumulators and weights. */
  private static final VectorSpecies<Short> SHORTS = ShortVector.SPECIES_PREFERRED;

  /**
   * The short vector of half the size of {@link #SHORTS}, holding as many values as {@link #INTS}.
   */
  private static final VectorSpecies<Short> HALF_SHORTS =
          VectorSpecies.of(short.class, VectorShape.forBitSize(SHORTS.vectorBitSize() / 2));

  /** The int vector of the same size as {@link #SHORTS}, holding half as many values. */
  private static final VectorSpecies<Integer> INTS =
          VectorSpecies.of(int.class, SHORTS.vectorShape());

  /** The long vector of the same size as {@link #SHORTS}, holding a quarter as many values. */
  private static final VectorSpecies<Long> LONGS =
          VectorSpecies.of(long.class, SHORTS.vectorShape());

  /** The number of short values one step of every loop handles. */
  static final int LANES = SHORTS.length();

  /** The number of int values in one half of a short vector. */
  private static final int HALF = INTS.length();

  /** Prevents instantiation. */
  private VectorArithmetic() {
  }

  /**
   * Adds a weight row to an accumulator.
   *
   * @param accumulator The accumulator, written.
   * @param row The weight row, as long as the accumulator.
   */
  static void add(final short[] accumulator, final short[] row) {
    for (int i = 0; i < accumulator.length; i += LANES) {
      ShortVector.fromArray(SHORTS, accumulator, i).add(ShortVector.fromArray(SHORTS, row, i))
              .intoArray(accumulator, i);
    }
  }

  /**
   * Writes into one accumulator another with one row subtracted and one added.
   *
   * @param source The accumulator read.
   * @param destination The accumulator written, as long as the source.
   * @param removed The row subtracted.
   * @param added The row added.
   */
  static void move(final short[] source, final short[] destination, final short[] removed,
                   final short[] added) {
    for (int i = 0; i < source.length; i += LANES) {
      ShortVector.fromArray(SHORTS, source, i)
              .sub(ShortVector.fromArray(SHORTS, removed, i))
              .add(ShortVector.fromArray(SHORTS, added, i))
              .intoArray(destination, i);
    }
  }

  /**
   * Writes into one accumulator another with two rows subtracted and one added.
   *
   * @param source The accumulator read.
   * @param destination The accumulator written, as long as the source.
   * @param removed The first row subtracted.
   * @param alsoRemoved The second row subtracted.
   * @param added The row added.
   */
  static void capture(final short[] source, final short[] destination, final short[] removed,
                      final short[] alsoRemoved, final short[] added) {
    for (int i = 0; i < source.length; i += LANES) {
      ShortVector.fromArray(SHORTS, source, i)
              .sub(ShortVector.fromArray(SHORTS, removed, i))
              .sub(ShortVector.fromArray(SHORTS, alsoRemoved, i))
              .add(ShortVector.fromArray(SHORTS, added, i))
              .intoArray(destination, i);
    }
  }

  /**
   * Writes into one accumulator another with two rows subtracted and two added.
   *
   * @param source The accumulator read.
   * @param destination The accumulator written, as long as the source.
   * @param removed The first row subtracted.
   * @param alsoRemoved The second row subtracted.
   * @param added The first row added.
   * @param alsoAdded The second row added.
   */
  static void castle(final short[] source, final short[] destination, final short[] removed,
                     final short[] alsoRemoved, final short[] added, final short[] alsoAdded) {
    for (int i = 0; i < source.length; i += LANES) {
      ShortVector.fromArray(SHORTS, source, i)
              .sub(ShortVector.fromArray(SHORTS, removed, i))
              .sub(ShortVector.fromArray(SHORTS, alsoRemoved, i))
              .add(ShortVector.fromArray(SHORTS, added, i))
              .add(ShortVector.fromArray(SHORTS, alsoAdded, i))
              .intoArray(destination, i);
    }
  }

  /**
   * Returns the sum over an accumulator pair of each value clipped to [0, ceiling], squared, and
   * multiplied by its output weight.
   * <p>
   * Each clipped value is squared in a short lane, so the ceiling must be at most 255 for its
   * square to fit in 16 unsigned bits. Products are summed in int lanes and added to a long total
   * after every {@code productsPerLane} steps, so the caller must choose it with
   * {@link #productsPerLane} for these weights and ceiling.
   *
   * @param mover The side to move's accumulator.
   * @param other The other side's accumulator, as long as the first.
   * @param moverWeights The output weights of the side to move's accumulator.
   * @param otherWeights The output weights of the other side's accumulator.
   * @param ceiling The clip ceiling, from 0 to 255.
   * @param productsPerLane The number of steps whose products an int lane may hold, at least 1.
   * @return The sum.
   */
  static long squaredClippedProducts(final short[] mover, final short[] other,
                                     final int[] moverWeights, final int[] otherWeights,
                                     final short ceiling, final int productsPerLane) {
    return clippedProducts(mover, moverWeights, ceiling, productsPerLane)
            + clippedProducts(other, otherWeights, ceiling, productsPerLane);
  }

  /**
   * Returns the largest number of steps, at most the length of a weight set divided by
   * {@link #LANES}, after which {@link #squaredClippedProducts} may add its int lanes to its long
   * total without any lane overflowing, for values clipped to [0, ceiling] and output weights from
   * any of the given sets. Every weight must fit in 16 bits, so that a single product always fits
   * in an int and the result is at least 1.
   *
   * @param weightSets The output weight sets, all of the same length, a multiple of
   *                   {@link #LANES}.
   * @param ceiling The clip ceiling, from 0 to 255.
   * @return The number of steps.
   */
  static int productsPerLane(final int[][] weightSets, final int ceiling) {
    final long square = (long) ceiling * ceiling;
    for (int steps = weightSets[0].length / LANES; steps > 1; steps--) {
      if (fitsInIntLanes(weightSets, square, steps)) {
        return steps;
      }
    }
    return 1;
  }

  /**
   * Returns whether, with the weights split into blocks of the given number of steps from the
   * first, every lane's sum over a block of the largest square times the weight's magnitude fits
   * in an int.
   *
   * @param weightSets The output weight sets.
   * @param square The square of the clip ceiling.
   * @param steps The number of steps in a block.
   * @return Whether every block fits.
   */
  private static boolean fitsInIntLanes(final int[][] weightSets, final long square,
                                        final int steps) {
    final int blockLength = steps * LANES;
    for (final int[] weights : weightSets) {
      for (int start = 0; start < weights.length; start += blockLength) {
        final int end = Math.min(weights.length, start + blockLength);
        for (int lane = 0; lane < LANES; lane++) {
          long magnitude = 0;
          for (int i = start + lane; i < end; i += LANES) {
            magnitude += Math.abs(weights[i]);
          }
          if (square * magnitude > Integer.MAX_VALUE) {
            return false;
          }
        }
      }
    }
    return true;
  }

  /**
   * Returns the sum over one accumulator of each value clipped to [0, ceiling], squared, and
   * multiplied by its output weight.
   *
   * @param accumulator The accumulator.
   * @param weights The accumulator's output weights.
   * @param ceiling The clip ceiling, from 0 to 255.
   * @param productsPerLane The number of steps whose products an int lane may hold, at least 1.
   * @return The sum.
   */
  private static long clippedProducts(final short[] accumulator, final int[] weights,
                                      final short ceiling, final int productsPerLane) {
    final ShortVector zero = ShortVector.zero(HALF_SHORTS);
    final ShortVector top = ShortVector.broadcast(HALF_SHORTS, ceiling);
    final int blockLength = Math.min(productsPerLane, accumulator.length / LANES) * LANES;
    long total = 0;
    for (int start = 0; start < accumulator.length; start += blockLength) {
      final int end = Math.min(accumulator.length, start + blockLength);
      IntVector low = IntVector.zero(INTS);
      IntVector high = IntVector.zero(INTS);
      for (int i = start; i < end; i += LANES) {
        final ShortVector lowValues = ShortVector.fromArray(HALF_SHORTS, accumulator, i)
                .max(zero).min(top);
        final ShortVector highValues = ShortVector.fromArray(HALF_SHORTS, accumulator, i + HALF)
                .max(zero).min(top);
        final IntVector lowSquares = ((IntVector) lowValues.mul(lowValues)
                .convertShape(VectorOperators.S2I, INTS, 0)).and(0xFFFF);
        final IntVector highSquares = ((IntVector) highValues.mul(highValues)
                .convertShape(VectorOperators.S2I, INTS, 0)).and(0xFFFF);
        low = low.add(lowSquares.mul(IntVector.fromArray(INTS, weights, i)));
        high = high.add(highSquares.mul(IntVector.fromArray(INTS, weights, i + HALF)));
      }
      total += ((LongVector) low.convertShape(VectorOperators.I2L, LONGS, 0))
              .add(low.convertShape(VectorOperators.I2L, LONGS, 1))
              .add(high.convertShape(VectorOperators.I2L, LONGS, 0))
              .add(high.convertShape(VectorOperators.I2L, LONGS, 1))
              .reduceLanes(VectorOperators.ADD);
    }
    return total;
  }
}
