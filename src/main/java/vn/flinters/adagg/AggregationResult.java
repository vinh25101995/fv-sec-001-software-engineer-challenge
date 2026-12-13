package vn.flinters.adagg;

/**
 * Outcome of a full scan: the merged per-campaign totals and the number of data rows read.
 *
 * <p>Campaigns are not copied into a list or sorted: {@link #campaigns()} builds each campaign's
 * {@link CampaignTotals} only while it is iterated, so ranking millions of campaigns keeps just the
 * merged table and the top-k candidates in memory.
 */
public final class AggregationResult {

    private final SharedCampaignTable totals;
    private final long rowCount;
    private final int workers;

    AggregationResult(SharedCampaignTable totals, long rowCount, int workers) {
        this.totals = totals;
        this.rowCount = rowCount;
        this.workers = workers;
    }

    /** Each campaign's totals, in no particular order. Can be iterated any number of times. */
    public Iterable<CampaignTotals> campaigns() {
        return totals.totals();
    }

    public int campaignCount() {
        return totals.size();
    }

    public long rowCount() {
        return rowCount;
    }

    /** Number of threads that parsed the input: 1 for gzip files and streams, which cannot be split. */
    public int workers() {
        return workers;
    }
}
