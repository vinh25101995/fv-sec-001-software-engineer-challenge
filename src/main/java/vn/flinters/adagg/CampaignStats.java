package vn.flinters.adagg;

/**
 * Mutable per-campaign accumulator used while scanning. Every addition is overflow-checked so a
 * corrupt file can never wrap a total around silently.
 */
final class CampaignStats {

    private long impressions;
    private long clicks;
    private long spendMicros;
    private long conversions;

    void add(long impressions, long clicks, long spendMicros, long conversions) {
        this.impressions = Math.addExact(this.impressions, impressions);
        this.clicks = Math.addExact(this.clicks, clicks);
        this.spendMicros = Math.addExact(this.spendMicros, spendMicros);
        this.conversions = Math.addExact(this.conversions, conversions);
    }

    void merge(CampaignStats other) {
        add(other.impressions, other.clicks, other.spendMicros, other.conversions);
    }

    CampaignTotals toTotals(String campaignId) {
        return new CampaignTotals(campaignId, impressions, clicks, spendMicros, conversions);
    }
}
