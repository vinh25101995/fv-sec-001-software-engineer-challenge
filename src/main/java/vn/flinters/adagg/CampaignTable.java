package vn.flinters.adagg;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * Open-addressing hash table keyed directly by the campaign-id bytes of the read buffer, so the hot
 * loop never allocates a String per row. A key is copied only the first time a campaign is seen.
 *
 * <p>Callers pass the key's hash, computed while they validate the id, so the id bytes are not
 * walked again here. Any hash works as long as equal byte sequences always get the same value.
 *
 * <p>Not thread-safe: each worker fills its own table, and {@link SharedCampaignTable} serializes
 * merges into the shared one.
 */
final class CampaignTable {

    private static final int INITIAL_CAPACITY = 64;

    private byte[][] keys = new byte[INITIAL_CAPACITY][];
    private int[] hashes = new int[INITIAL_CAPACITY];
    private CampaignStats[] values = new CampaignStats[INITIAL_CAPACITY];
    private int size;

    /** Returns the stats stored for {@code source[start, end)}, or null if that id has not been inserted. */
    CampaignStats get(byte[] source, int start, int end, int hash) {
        int mask = keys.length - 1;
        int slot = spread(hash) & mask;
        byte[] key;
        while ((key = keys[slot]) != null) {
            if (hashes[slot] == hash && sameBytes(key, source, start, end)) {
                return values[slot];
            }
            slot = (slot + 1) & mask;
        }
        return null;
    }

    /** Adds a new, empty entry for {@code source[start, end)}, which must not be present yet. */
    CampaignStats insert(byte[] source, int start, int end, int hash) {
        byte[] key = new byte[end - start];
        System.arraycopy(source, start, key, 0, key.length);
        CampaignStats stats = new CampaignStats();
        add(key, hash, stats);
        return stats;
    }

    /** Receives the entries of a table without copying them. */
    @FunctionalInterface
    interface EntryVisitor {
        void visit(byte[] key, int hash, CampaignStats stats);
    }

    void forEachEntry(EntryVisitor visitor) {
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] != null) {
                visitor.visit(keys[i], hashes[i], values[i]);
            }
        }
    }

    /**
     * Adds {@code stats} to the entry for {@code key}, or takes over {@code key} and {@code stats} as a
     * new entry without copying them; the caller must not use either afterwards.
     *
     * @throws ArithmeticException if a merged total overflows
     */
    void merge(byte[] key, int hash, CampaignStats stats) {
        CampaignStats existing = get(key, 0, key.length, hash);
        if (existing == null) {
            add(key, hash, stats);
        } else {
            existing.merge(stats);
        }
    }

    int size() {
        return size;
    }

    /** Removes every entry but keeps the current capacity, so a refilled table does not grow again. */
    void clear() {
        Arrays.fill(keys, null);
        Arrays.fill(values, null);
        size = 0;
    }

    /**
     * Each campaign's totals, built one at a time while iterating: nothing is materialized or sorted.
     * The order is unspecified. The table must not change during iteration.
     */
    Iterable<CampaignTotals> totals() {
        return () -> new Iterator<>() {
            private int slot = nextOccupied(0);

            @Override
            public boolean hasNext() {
                return slot < keys.length;
            }

            @Override
            public CampaignTotals next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                CampaignTotals totals = values[slot].toTotals(new String(keys[slot], StandardCharsets.UTF_8));
                slot = nextOccupied(slot + 1);
                return totals;
            }
        };
    }

    private int nextOccupied(int from) {
        int slot = from;
        while (slot < keys.length && keys[slot] == null) {
            slot++;
        }
        return slot;
    }

    private void add(byte[] key, int hash, CampaignStats stats) {
        if ((size + 1) * 2 > keys.length) {
            grow();
        }
        place(key, hash, stats);
        size++;
    }

    private void grow() {
        // Allocate all three arrays before touching any field: if one allocation throws
        // OutOfMemoryError, the table must stay consistent, because other workers still merge into
        // the shared stripes and the error that gets reported should be the OutOfMemoryError itself.
        int capacity = keys.length * 2;
        byte[][] newKeys = new byte[capacity][];
        int[] newHashes = new int[capacity];
        CampaignStats[] newValues = new CampaignStats[capacity];
        byte[][] oldKeys = keys;
        int[] oldHashes = hashes;
        CampaignStats[] oldValues = values;
        keys = newKeys;
        hashes = newHashes;
        values = newValues;
        for (int i = 0; i < oldKeys.length; i++) {
            if (oldKeys[i] != null) {
                place(oldKeys[i], oldHashes[i], oldValues[i]);
            }
        }
    }

    private void place(byte[] key, int hash, CampaignStats stats) {
        int mask = keys.length - 1;
        int slot = spread(hash) & mask;
        while (keys[slot] != null) {
            slot = (slot + 1) & mask;
        }
        keys[slot] = key;
        hashes[slot] = hash;
        values[slot] = stats;
    }

    private static int spread(int hash) {
        return hash ^ (hash >>> 16);
    }

    /** Plain loop: campaign ids are a few bytes, too short for the vectorized Arrays.equals to pay off. */
    private static boolean sameBytes(byte[] key, byte[] source, int start, int end) {
        if (key.length != end - start) {
            return false;
        }
        for (int i = 0; i < key.length; i++) {
            if (key[i] != source[start + i]) {
                return false;
            }
        }
        return true;
    }
}
