package vn.flinters.adagg;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/**
 * Final aggregated figures for one campaign. Spend is held exactly as micro-USD (USD x 1,000,000).
 */
public record CampaignTotals(
        String campaignId,
        long impressions,
        long clicks,
        long spendMicros,
        long conversions) {

    public static final int SPEND_SCALE = 6;

    public BigDecimal spend() {
        return BigDecimal.valueOf(spendMicros, SPEND_SCALE);
    }

    /** clicks / impressions, or empty when there are no impressions. */
    public Optional<BigDecimal> ctr(int scale) {
        if (impressions == 0) {
            return Optional.empty();
        }
        return Optional.of(BigDecimal.valueOf(clicks).divide(BigDecimal.valueOf(impressions), scale, RoundingMode.HALF_UP));
    }

    /** spend / conversions, or empty when there are no conversions. */
    public Optional<BigDecimal> cpa(int scale) {
        if (conversions == 0) {
            return Optional.empty();
        }
        return Optional.of(spend().divide(BigDecimal.valueOf(conversions), scale, RoundingMode.HALF_UP));
    }
}
