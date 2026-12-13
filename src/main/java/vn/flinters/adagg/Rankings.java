package vn.flinters.adagg;

import java.math.BigInteger;
import java.util.Comparator;
import java.util.List;

/**
 * Top-k selections over aggregated campaigns. Ratios are compared exactly by cross-multiplication
 * (a/b vs c/d as a*d vs c*b), so ranking never depends on rounding. Ties break by campaign id.
 */
public final class Rankings {

    /** Highest CTR first; campaigns without impressions have no CTR and must be filtered out beforehand. */
    static final Comparator<CampaignTotals> BY_CTR_DESC =
            ((Comparator<CampaignTotals>) (a, b) -> compareFractions(b.clicks(), b.impressions(), a.clicks(), a.impressions()))
                    .thenComparing(CampaignTotals::campaignId);

    /** Lowest CPA first; campaigns without conversions have no CPA and must be filtered out beforehand. */
    static final Comparator<CampaignTotals> BY_CPA_ASC =
            ((Comparator<CampaignTotals>) (a, b) -> compareFractions(a.spendMicros(), a.conversions(), b.spendMicros(), b.conversions()))
                    .thenComparing(CampaignTotals::campaignId);

    private Rankings() {
    }

    public static List<CampaignTotals> topByCtr(Iterable<CampaignTotals> campaigns, int k) {
        TopK<CampaignTotals> top = new TopK<>(k, BY_CTR_DESC);
        for (CampaignTotals campaign : campaigns) {
            if (campaign.impressions() > 0) {
                top.offer(campaign);
            }
        }
        return top.toSortedList();
    }

    public static List<CampaignTotals> topByCpa(Iterable<CampaignTotals> campaigns, int k) {
        TopK<CampaignTotals> top = new TopK<>(k, BY_CPA_ASC);
        for (CampaignTotals campaign : campaigns) {
            if (campaign.conversions() > 0) {
                top.offer(campaign);
            }
        }
        return top.toSortedList();
    }

    /** Compares n1/d1 with n2/d2 for positive denominators without overflow or rounding. */
    private static int compareFractions(long n1, long d1, long n2, long d2) {
        BigInteger left = BigInteger.valueOf(n1).multiply(BigInteger.valueOf(d2));
        BigInteger right = BigInteger.valueOf(n2).multiply(BigInteger.valueOf(d1));
        return left.compareTo(right);
    }
}
