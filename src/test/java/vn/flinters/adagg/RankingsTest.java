package vn.flinters.adagg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static vn.flinters.adagg.TestData.totals;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class RankingsTest {

    private static List<String> ids(List<CampaignTotals> campaigns) {
        return campaigns.stream().map(CampaignTotals::campaignId).toList();
    }

    @Test
    void ranksByHighestCtr() {
        List<CampaignTotals> campaigns = List.of(
                totals("A", 1_000, 10, 1_000_000, 1),
                totals("B", 1_000, 50, 1_000_000, 1),
                totals("C", 1_000, 30, 1_000_000, 1));

        assertEquals(List.of("B", "C", "A"), ids(Rankings.topByCtr(campaigns, 10)));
    }

    @Test
    void ranksByLowestCpa() {
        List<CampaignTotals> campaigns = List.of(
                totals("A", 1, 1, 30_000_000, 1),
                totals("B", 1, 1, 10_000_000, 1),
                totals("C", 1, 1, 40_000_000, 2));

        assertEquals(List.of("B", "C", "A"), ids(Rankings.topByCpa(campaigns, 10)));
    }

    @Test
    void breaksTiesByCampaignIdAscending() {
        List<CampaignTotals> campaigns = List.of(
                totals("CMP003", 200, 20, 20_000_000, 2),
                totals("CMP001", 100, 10, 10_000_000, 1),
                totals("CMP002", 300, 30, 30_000_000, 3));

        assertEquals(List.of("CMP001", "CMP002", "CMP003"), ids(Rankings.topByCtr(campaigns, 10)));
        assertEquals(List.of("CMP001", "CMP002", "CMP003"), ids(Rankings.topByCpa(campaigns, 10)));
    }

    @Test
    void cpaRankingExcludesZeroConversions() {
        List<CampaignTotals> campaigns = List.of(
                totals("FREE", 100, 10, 0, 0),
                totals("PAID", 100, 10, 5_000_000, 1));

        assertEquals(List.of("PAID"), ids(Rankings.topByCpa(campaigns, 10)));
    }

    @Test
    void ctrRankingExcludesZeroImpressions() {
        List<CampaignTotals> campaigns = List.of(
                totals("NONE", 0, 0, 0, 0),
                totals("SOME", 100, 1, 0, 0));

        assertEquals(List.of("SOME"), ids(Rankings.topByCtr(campaigns, 10)));
    }

    @Test
    void returnsOnlyTopKFromManyCampaigns() {
        List<CampaignTotals> campaigns = new ArrayList<>();
        IntStream.rangeClosed(1, 50).forEach(i ->
                campaigns.add(totals(String.format("CMP%03d", i), 10_000, i, i * 1_000_000L, i)));

        List<String> topCtr = ids(Rankings.topByCtr(campaigns, 10));
        List<String> topCpa = ids(Rankings.topByCpa(campaigns, 10));

        assertEquals(IntStream.iterate(50, i -> i - 1).limit(10).mapToObj(i -> String.format("CMP%03d", i)).toList(), topCtr);
        assertEquals(10, topCpa.size());
        assertEquals("CMP001", topCpa.getFirst());
    }

    @Test
    void returnsFewerThanKWhenFewerCampaigns() {
        List<CampaignTotals> campaigns = List.of(totals("A", 10, 1, 1_000_000, 1));

        assertEquals(1, Rankings.topByCtr(campaigns, 10).size());
        assertEquals(1, Rankings.topByCpa(campaigns, 10).size());
    }

    @Test
    void comparesCpaExactlyEvenWhenRoundedValuesAreEqual() {
        // Both CPAs print as 3.33 but A = 10/3 = 3.3333... is lower than B = 3.334.
        List<CampaignTotals> campaigns = List.of(
                totals("B", 1, 1, 3_334_000, 1),
                totals("A", 1, 1, 10_000_000, 3));

        assertEquals(List.of("A", "B"), ids(Rankings.topByCpa(campaigns, 10)));
    }

    @Test
    void comparesCtrExactlyForLargeTotals() {
        long hugeImpressions = 4_000_000_000_000_000L;
        List<CampaignTotals> campaigns = List.of(
                totals("A", hugeImpressions, hugeImpressions / 2, 0, 0),
                totals("B", hugeImpressions - 1, hugeImpressions / 2, 0, 0));

        assertEquals(List.of("B", "A"), ids(Rankings.topByCtr(campaigns, 10)));
    }

    @Test
    void zeroSpendWithConversionsHasTheLowestCpa() {
        List<CampaignTotals> campaigns = List.of(
                totals("A", 1, 1, 1, 1),
                totals("B", 1, 1, 0, 5));

        assertEquals(List.of("B", "A"), ids(Rankings.topByCpa(campaigns, 10)));
    }

    @Test
    void comparatorsAgreeWithHighPrecisionDivisionOnRandomTotals() {
        SplittableRandom random = new SplittableRandom(7);
        MathContext precision = new MathContext(80);
        for (int i = 0; i < 50_000; i++) {
            CampaignTotals a;
            CampaignTotals b;
            if (i % 4 == 0) {
                // Same ratios built from different totals, so ties must fall back to the campaign id.
                long impressions = random.nextLong(1, 1_000_000_000L);
                long clicks = random.nextLong(0, 1_000_000_000L);
                long spend = random.nextLong(0, 1_000_000_000L);
                long conversions = random.nextLong(1, 1_000_000_000L);
                long scaleA = random.nextLong(1, 1_000_000_000L);
                long scaleB = random.nextLong(1, 1_000_000_000L);
                a = totals("A", impressions * scaleA, clicks * scaleA, spend * scaleA, conversions * scaleA);
                b = totals("B", impressions * scaleB, clicks * scaleB, spend * scaleB, conversions * scaleB);
            } else {
                a = randomCampaign(random, "A");
                b = randomCampaign(random, "B");
            }
            int ctrOrder = -ratio(a.clicks(), a.impressions(), precision).compareTo(ratio(b.clicks(), b.impressions(), precision));
            int cpaOrder = ratio(a.spendMicros(), a.conversions(), precision).compareTo(ratio(b.spendMicros(), b.conversions(), precision));
            String context = a + " vs " + b;

            assertEquals(ctrOrder == 0 ? -1 : ctrOrder, Integer.signum(Rankings.BY_CTR_DESC.compare(a, b)), context);
            assertEquals(cpaOrder == 0 ? -1 : cpaOrder, Integer.signum(Rankings.BY_CPA_ASC.compare(a, b)), context);
            assertEquals(-Integer.signum(Rankings.BY_CTR_DESC.compare(a, b)), Integer.signum(Rankings.BY_CTR_DESC.compare(b, a)), context);
            assertEquals(-Integer.signum(Rankings.BY_CPA_ASC.compare(a, b)), Integer.signum(Rankings.BY_CPA_ASC.compare(b, a)), context);
        }
    }

    private static CampaignTotals randomCampaign(SplittableRandom random, String id) {
        return totals(id,
                Math.max(1, CampaignTotalsTest.randomTotal(random)),
                CampaignTotalsTest.randomTotal(random),
                CampaignTotalsTest.randomTotal(random),
                Math.max(1, CampaignTotalsTest.randomTotal(random)));
    }

    private static BigDecimal ratio(long numerator, long denominator, MathContext precision) {
        return new BigDecimal(numerator).divide(new BigDecimal(denominator), precision);
    }
}
