package vn.flinters.adagg;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Open-addressing hash table keyed directly by the campaign-id bytes of the read buffer, so the hot
 * loop never allocates a String per row. A key is copied only the first time a campaign is seen.
 *
 * <p>Callers pass the key's hash, computed while they validate the id, so the id bytes are not
 * walked again here. Any hash works as long as equal byte sequences always get the same value.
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
        if ((size + 1) * 2 > keys.length) {
            grow();
        }
        byte[] key = new byte[end - start];
        System.arraycopy(source, start, key, 0, key.length);
        CampaignStats stats = new CampaignStats();
        place(key, hash, stats);
        size++;
        return stats;
    }

    Map<String, CampaignStats> toMap() {
        Map<String, CampaignStats> map = new HashMap<>();
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] != null) {
                map.put(new String(keys[i], StandardCharsets.UTF_8), values[i]);
            }
        }
        return map;
    }

    private void grow() {
        byte[][] oldKeys = keys;
        int[] oldHashes = hashes;
        CampaignStats[] oldValues = values;
        keys = new byte[oldKeys.length * 2][];
        hashes = new int[oldKeys.length * 2];
        values = new CampaignStats[oldKeys.length * 2];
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
