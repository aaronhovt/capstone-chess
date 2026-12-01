package engine.forPlayer.forAI;

/**
 * A cache of static evaluations, indexed by a position's Zobrist hash, that any number of threads
 * may read and write at once. It is a fixed table of 2^20 slots, indexed by the low 20 bits of
 * the hash. A store overwrites whatever its slot held, and a lookup that finds another
 * position in the slot reports a miss.
 * <p>
 * Reads and writes take no locks. Each slot records its score twice, once as raw bits and once
 * combined with the position's hash by exclusive or, and a lookup accepts a slot only when the two
 * agree, so a lookup that runs while another thread writes the same slot reports a miss rather
 * than a wrong score. A slot that has never been written agrees for the hash zero and reports a
 * score of zero for it. Two positions with the same hash share an entry.
 * <p>
 * The cache counts nothing itself: callers count their own hits and misses, and {@link #describe}
 * formats the counts.
 *
 * @author Aaron Ho
 */
public class EvaluationCache {

  /** The number of slots in the table, which is a power of two. */
  private static final int CAPACITY = 1 << 20;

  /** The mask reducing a Zobrist hash to a slot index. */
  private static final int INDEX_MASK = CAPACITY - 1;

  /** The value a lookup returns when the position is not in the table. */
  private static final double MISS = Double.NaN;

  /** The number of words each slot occupies. */
  private static final int WORDS_PER_SLOT = 2;

  /** The offset within a slot of the Zobrist hash combined with the score bits by exclusive or. */
  private static final int KEY = 0;

  /** The offset within a slot of the raw bits of the evaluation score. */
  private static final int SCORE = 1;

  /** The words of every slot, all zero for a slot never written. */
  private final long[] words;

  /**
   * Creates an empty cache, allocating its whole table, which never grows.
   */
  public EvaluationCache() {
    this.words = new long[CAPACITY * WORDS_PER_SLOT];
  }

  /**
   * Stores a score for the given position, replacing whatever the position's slot held.
   *
   * @param zobristHash The Zobrist hash of the position.
   * @param score The score.
   */
  public void store(final long zobristHash, final double score) {
    final int base = ((int) zobristHash & INDEX_MASK) * WORDS_PER_SLOT;
    final long scoreBits = Double.doubleToRawLongBits(score);

    this.words[base + SCORE] = scoreBits;
    this.words[base + KEY] = zobristHash ^ scoreBits;
  }

  /**
   * Returns the score stored for the given position.
   *
   * @param zobristHash The Zobrist hash of the position.
   * @return The score, or {@link Double#NaN} if the position's slot holds another position.
   */
  public double probe(final long zobristHash) {
    final int base = ((int) zobristHash & INDEX_MASK) * WORDS_PER_SLOT;
    final long key = this.words[base + KEY];
    final long score = this.words[base + SCORE];

    if ((key ^ score) == zobristHash) {
      return Double.longBitsToDouble(score);
    }
    return MISS;
  }

  /**
   * Returns a line describing the given lookup counts: the slot count, the hit rate, and the hits
   * and misses.
   *
   * @param hits The number of lookups that found their position.
   * @param misses The number of lookups that did not.
   * @return The description, or a line saying there were no lookups if both counts are zero.
   */
  public static String describe(final long hits, final long misses) {
    final long total = hits + misses;
    if (total == 0) return "No cache lookups yet";

    final double hitRate = (double) hits / total * 100.0;
    return String.format("Cache: %d slots, %.2f%% hit rate (%d hits, %d misses)",
            CAPACITY, hitRate, hits, misses);
  }
}
