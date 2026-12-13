package vn.flinters.adagg;

import java.util.List;

/**
 * The reports the CLI writes. This is the single place for their file names, how each selects its
 * campaigns, and how many rows each holds.
 */
enum OutputReport {
    TOP_CTR("top10_ctr.csv", Rankings::topByCtr),
    TOP_CPA("top10_cpa.csv", Rankings::topByCpa);

    static final int TOP_N = 10;

    @FunctionalInterface
    private interface Selection {
        List<CampaignTotals> top(Iterable<CampaignTotals> campaigns, int k);
    }

    private final String fileName;
    private final Selection selection;

    OutputReport(String fileName, Selection selection) {
        this.fileName = fileName;
        this.selection = selection;
    }

    String fileName() {
        return fileName;
    }

    List<CampaignTotals> select(Iterable<CampaignTotals> campaigns) {
        return selection.top(campaigns, TOP_N);
    }
}
