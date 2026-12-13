package vn.flinters.adagg;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * The one table that holds every campaign's totals for a run. Workers pre-aggregate rows in a small
 * private {@link CampaignTable} and drain it into this one whenever it reaches its size limit and at
 * the end of their input, so memory holds one full copy of the campaigns instead of one per thread.
 *
 * <p>Campaigns are partitioned by hash into stripes, each a {@link CampaignTable} guarded by its own
 * lock, so workers draining at the same time rarely wait for each other.
 *
 * <p>A merged total that overflows does not stop the run here: the failure is recorded and reported
 * after every chunk has been checked, so a malformed row anywhere in the file is reported instead
 * and the outcome does not depend on thread timing. Totals only grow (all values are non-negative),
 * so whether an overflow happens does not depend on the merge order either.
 */
final class SharedCampaignTable {

    private static final int STRIPE_BITS = 6;

    private final CampaignTable[] stripes = new CampaignTable[1 << STRIPE_BITS];
    private volatile boolean overflowed;

    SharedCampaignTable() {
        for (int i = 0; i < stripes.length; i++) {
            stripes[i] = new CampaignTable();
        }
    }

    /** Moves every entry of {@code local} into this table and leaves {@code local} empty. */
    void drain(CampaignTable local) {
        if (!overflowed) {
            local.forEachEntry(this::merge);
        }
        local.clear();
    }

    private void merge(byte[] key, int hash, CampaignStats stats) {
        if (overflowed) {
            return;
        }
        CampaignTable stripe = stripes[stripeOf(hash)];
        synchronized (stripe) {
            try {
                stripe.merge(key, hash, stats);
            } catch (ArithmeticException e) {
                overflowed = true;
            }
        }
    }

    /**
     * Uses the high bits of a multiplicative hash, so the stripe choice does not correlate with the
     * low bits that pick a slot inside the stripe.
     */
    private static int stripeOf(int hash) {
        return (hash * 0x9E3779B9) >>> (Integer.SIZE - STRIPE_BITS);
    }

    boolean overflowed() {
        return overflowed;
    }

    // Read the results only after every worker has finished (Future.get makes their writes visible).

    int size() {
        int size = 0;
        for (CampaignTable stripe : stripes) {
            size += stripe.size();
        }
        return size;
    }

    /** Each campaign's totals, built one at a time while iterating, in no particular order. */
    Iterable<CampaignTotals> totals() {
        List<Iterable<CampaignTotals>> parts = new ArrayList<>(stripes.length);
        for (CampaignTable stripe : stripes) {
            parts.add(stripe.totals());
        }
        return () -> new Iterator<>() {
            private int part;
            private Iterator<CampaignTotals> current = parts.getFirst().iterator();

            @Override
            public boolean hasNext() {
                while (!current.hasNext() && part + 1 < parts.size()) {
                    current = parts.get(++part).iterator();
                }
                return current.hasNext();
            }

            @Override
            public CampaignTotals next() {
                hasNext();
                return current.next();
            }
        };
    }
}
