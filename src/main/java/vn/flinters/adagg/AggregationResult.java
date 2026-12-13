package vn.flinters.adagg;

import java.util.List;

/**
 * Outcome of a full scan: one entry per campaign, sorted by campaign id, plus the number of data rows read.
 */
public record AggregationResult(List<CampaignTotals> campaigns, long rowCount) {

    public AggregationResult {
        campaigns = List.copyOf(campaigns);
    }
}
