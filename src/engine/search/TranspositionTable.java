package engine.search;

import engine.board.MoveCode;

/**
 * The transposition table, which every search thread of an {@link AlphaBeta} engine probes and
 * stores into without locking, together with the entry type a probe returns and the node types
 * that classify a stored score as exact or as a bound.
 * <p>
 * The table holds buckets of two slots, and a position's bucket is chosen by its hash. Each slot
 * is two consecutive words of one array: a check word and a data word packing the score, move
 * code, depth, node type and age. The check word is the key combined by exclusive or with the data
 * word, so a probe accepts a slot only when both words were written by the same store. A slot left
 * mixed by two threads storing into it at once reads as a miss. Two threads storing the same key
 * at once can leave that key in both slots of its bucket, and a probe then finds the first.
 * <p>
 * The age is kept in six bits, so it wraps after 63 searches.
 *
 * @author Aaron Ho
 * @author dareTo81
 */
public final class TranspositionTable {

  /** The node type of a score that is exact. */
  public static final byte EXACT = 0;

  /** The node type of a score that is a lower bound on the position's score. */
  public static final byte LOWERBOUND = 1;

  /** The node type of a score that is an upper bound on the position's score. */
  public static final byte UPPERBOUND = 2;

  /** The move code of an entry that holds no best move. */
  static final short NO_MOVE = 0;

  /** The number of words each slot occupies. */
  private static final int WORDS_PER_SLOT = 2;
  /**
   * The number of words left unused at the start of the array. With the array's data starting
   * 16 bytes into an object that starts on a 64-byte boundary, as a large array does with the
   * default object header, every two-slot bucket then starts on a 32-byte boundary and lies
   * within one cache line.
   */
  private static final int PADDING = 2;
  /** The offset within a slot of the key combined with the slot's data word. */
  private static final int CHECK = 0;
  /** The offset within a slot of the packed score, move code, depth, node type and age. */
  private static final int DATA = 1;
  /** The mask of the age within a data word, and of the values the age counter takes. */
  private static final int AGE_MASK = 0x3F;
  /** The position of the node type within a data word. */
  private static final int NODE_TYPE_SHIFT = 6;
  /** The mask of the node type, once shifted down. */
  private static final int NODE_TYPE_MASK = 0x3;
  /** The position of the depth within a data word. */
  private static final int DEPTH_SHIFT = 8;
  /** The position of the move code within a data word. */
  private static final int MOVE_SHIFT = 16;
  /** The position of the score within a data word. */
  private static final int SCORE_SHIFT = 32;

  /** The number of slots {@link #permilleUsed} reads, fewer than the smallest table has. */
  private static final int SAMPLED_SLOTS = 1000;

  /** The words of every slot, all zero for an empty slot. */
  private final long[] words;
  /** The mask reducing a Zobrist hash to a slot index. */
  private final int mask;
  /** The age stamped on entries stored in the current search, from 1 to {@link #AGE_MASK}. */
  private volatile byte currentAge;

  /**
   * Creates an empty table of the largest power of two of slots that fits in the given size.
   *
   * @param sizeMB The size of the table in megabytes, at least one.
   */
  TranspositionTable(int sizeMB) {
    long bytes = (long) sizeMB * 1024 * 1024;
    int entryCount = (int) (bytes / (WORDS_PER_SLOT * Long.BYTES));
    int size = Integer.highestOneBit(entryCount);

    words = new long[PADDING + size * WORDS_PER_SLOT];
    mask = size - 1;
    currentAge = 0;
  }

  /**
   * Returns the entry stored for the given position.
   *
   * @param zobristHash The Zobrist hash of the position.
   * @return A new entry holding the values of the slot that holds the position, or
   *         {@code null} if neither slot of its bucket does or the hash is zero.
   */
  Entry get(long zobristHash) {
    int index = (int) (zobristHash & mask) & ~1;

    final Entry entry = entryAt(index, zobristHash);
    return entry != null ? entry : entryAt(index + 1, zobristHash);
  }

  /**
   * Stores a transposition table entry for the given board position. A store for a position a
   * slot of the bucket already holds updates that slot; a bound searched shallower than the
   * entry already in that slot leaves its score, depth and node type in place.
   *
   * @param zobristHash The Zobrist hash of the board position.
   * @param score The evaluation score for the position.
   * @param depth The search depth for the evaluation.
   * @param nodeType The type of node (exact, lower bound, upper bound).
   * @param moveCode The {@link MoveCode#tableCode code} of the best move found at the
   *                 position, or {@link #NO_MOVE} if none was found.
   */
  void store(long zobristHash, int score, int depth, byte nodeType, short moveCode) {
    int index = (int) (zobristHash & mask) & ~1;

    final byte age = currentAge;
    final int target = replacementSlot(index, zobristHash);

    final int base = baseOf(target);
    final long heldData = words[base + DATA];
    if ((words[base + CHECK] ^ heldData) == zobristHash
            && depthOf(heldData) > depth && nodeType != EXACT) {
      write(target, zobristHash, pack(scoreOf(heldData), depthOf(heldData),
              nodeTypeOf(heldData), age, moveCodeOf(heldData)));
      return;
    }

    write(target, zobristHash,
            pack(score, depth, nodeType, age, moveCode));
  }

  /**
   * Advances the age stamped on entries stored from now on, which marks every entry stored
   * before as left by an earlier search. The age runs from 1 to {@link #AGE_MASK} and then
   * wraps to 1.
   */
  synchronized void incrementAge() {
    currentAge = (byte) ((currentAge + 1) & AGE_MASK);
    if (currentAge == 0) {
      currentAge = 1;
    }
  }

  /**
   * Returns how much of the table holds entries stored since the age last advanced, estimated from
   * its first {@link #SAMPLED_SLOTS} slots. It may be called while other threads store entries.
   *
   * @return The share of those slots that hold such an entry, in thousandths.
   */
  int permilleUsed() {
    final byte age = currentAge;
    int used = 0;
    for (int slot = 0; slot < SAMPLED_SLOTS; slot++) {
      final long data = dataAt(slot);
      if (data != 0 && ageOf(data) == age) {
        used++;
      }
    }
    return used * 1000 / SAMPLED_SLOTS;
  }

  /**
   * Returns a new entry holding the values of the given slot if the slot holds the given key.
   *
   * @param slot The index of the slot to read.
   * @param zobristHash The Zobrist hash of the board position.
   * @return A new entry holding the slot's values, or {@code null} if the slot does not hold the
   *         key or the key is zero.
   */
  private Entry entryAt(final int slot, final long zobristHash) {
    final int base = baseOf(slot);
    final long data = words[base + DATA];
    if ((words[base + CHECK] ^ data) != zobristHash || zobristHash == 0) {
      return null;
    }
    Entry entry = new Entry();
    entry.score = scoreOf(data);
    entry.depth = depthOf(data);
    entry.nodeType = nodeTypeOf(data);
    entry.moveCode = moveCodeOf(data);
    return entry;
  }

  /**
   * Returns the slot of a bucket a store should be written to. A slot already holding the
   * key is taken over any other, so a key occupies at most one slot of its bucket. Otherwise an
   * empty slot is taken, then a slot left by an earlier search, then the shallower slot, an
   * exact entry being kept over a bound of the same depth.
   *
   * @param first The index of the bucket's first slot; the second slot follows it.
   * @param key The Zobrist hash of the new entry.
   * @return The index of the slot the store should be written to.
   */
  private int replacementSlot(final int first, final long key) {
    final int second = first + 1;
    final long firstKey = keyAt(first);
    final long secondKey = keyAt(second);
    if (firstKey == key) return first;
    if (secondKey == key) return second;
    if (firstKey == 0) return first;
    if (secondKey == 0) return second;

    final long firstData = dataAt(first);
    final long secondData = dataAt(second);
    final byte age = currentAge;
    final boolean firstIsStale = ageOf(firstData) != age;
    final boolean secondIsStale = ageOf(secondData) != age;
    if (firstIsStale != secondIsStale) {
      return firstIsStale ? first : second;
    }

    final short firstDepth = depthOf(firstData);
    final short secondDepth = depthOf(secondData);
    if (firstDepth != secondDepth) {
      return firstDepth < secondDepth ? first : second;
    }

    final boolean firstIsExact = nodeTypeOf(firstData) == EXACT;
    final boolean secondIsExact = nodeTypeOf(secondData) == EXACT;
    if (firstIsExact != secondIsExact) {
      return firstIsExact ? second : first;
    }

    return first;
  }

  /**
   * Returns the key held in the given slot, zero for an empty slot. The key of a slot another
   * thread is writing can be any value.
   *
   * @param slot The index of the slot.
   * @return The slot's key.
   */
  private long keyAt(final int slot) {
    final int base = baseOf(slot);
    return words[base + CHECK] ^ words[base + DATA];
  }

  /**
   * Returns the data word of the given slot.
   *
   * @param slot The index of the slot.
   * @return The slot's data word.
   */
  private long dataAt(final int slot) {
    return words[baseOf(slot) + DATA];
  }

  /**
   * Writes the given key and data word into the given slot.
   *
   * @param slot The index of the slot.
   * @param key The Zobrist hash of the position.
   * @param data The packed data word.
   */
  private void write(final int slot, final long key, final long data) {
    final int base = baseOf(slot);
    words[base + CHECK] = key ^ data;
    words[base + DATA] = data;
  }

  /**
   * Returns the index in the array of the first word of the given slot.
   *
   * @param slot The index of the slot.
   * @return The index of the slot's check word.
   */
  private static int baseOf(final int slot) {
    return PADDING + slot * WORDS_PER_SLOT;
  }

  /**
   * Returns the data word holding the given values.
   *
   * @param score The score.
   * @param depth The search depth, of which only the low 8 bits are kept.
   * @param nodeType The node type.
   * @param age The age, of which only the bits of {@link #AGE_MASK} are kept.
   * @param moveCode The move code.
   * @return The packed data word.
   */
  private static long pack(final int score, final int depth, final byte nodeType,
                           final byte age, final short moveCode) {
    return (age & AGE_MASK) | (long) (nodeType & NODE_TYPE_MASK) << NODE_TYPE_SHIFT
            | (depth & 0xFFL) << DEPTH_SHIFT | (moveCode & 0xFFFFL) << MOVE_SHIFT
            | (long) score << SCORE_SHIFT;
  }

  /**
   * Returns the score held in a data word.
   *
   * @param data The data word.
   * @return The score.
   */
  private static int scoreOf(final long data) {
    return (int) (data >>> SCORE_SHIFT);
  }

  /**
   * Returns the depth held in a data word.
   *
   * @param data The data word.
   * @return The depth.
   */
  private static short depthOf(final long data) {
    return (byte) (data >>> DEPTH_SHIFT);
  }

  /**
   * Returns the node type held in a data word.
   *
   * @param data The data word.
   * @return The node type.
   */
  private static byte nodeTypeOf(final long data) {
    return (byte) ((data >>> NODE_TYPE_SHIFT) & NODE_TYPE_MASK);
  }

  /**
   * Returns the age held in a data word.
   *
   * @param data The data word.
   * @return The age.
   */
  private static byte ageOf(final long data) {
    return (byte) (data & AGE_MASK);
  }

  /**
   * Returns the move code held in a data word.
   *
   * @param data The data word.
   * @return The move code.
   */
  private static short moveCodeOf(final long data) {
    return (short) (data >>> MOVE_SHIFT);
  }

  /**
   * Returns the square a move with the given code leaves.
   *
   * @param moveCode A code returned by {@link MoveCode#tableCode}.
   * @return The move's origin square.
   */
  static int originOf(final short moveCode) {
    return (moveCode >>> 9) & 63;
  }

  /**
   * Returns the square a move with the given code arrives on.
   *
   * @param moveCode A code returned by {@link MoveCode#tableCode}.
   * @return The move's destination square.
   */
  static int destinationOf(final short moveCode) {
    return (moveCode >>> 3) & 63;
  }

  /**
   * The values of one transposition table slot, as a probe returns them: the score, the depth,
   * the node type and the best move's code. Changing an entry does not change the table.
   */
  static class Entry {

    /**
     * The score the search found for the position at {@link #depth}, from the point of view of the
     * side to move. {@link #nodeType} classifies it as exact or as a bound from that same point of
     * view.
     */
    int score;

    /** The remaining depth the position was searched to. */
    short depth;

    /** {@link #EXACT}, {@link #LOWERBOUND} or {@link #UPPERBOUND}. */
    byte nodeType;

    /**
     * The code of the best move found for this position, as given by {@link MoveCode#tableCode},
     * or {@link #NO_MOVE} if none was recorded.
     */
    short moveCode;

    /**
     * Creates an entry with a score, depth and node type of zero and no move.
     */
    Entry() {
      this.score = 0;
      this.depth = 0;
      this.nodeType = 0;
      this.moveCode = NO_MOVE;
    }
  }
}
