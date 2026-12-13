package vn.flinters.adagg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static vn.flinters.adagg.TestData.totals;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CampaignTotalsTest {

    /** HALF_UP of numerator / denominator at the given scale, using integers only (independent of BigDecimal). */
    private static BigDecimal halfUp(BigInteger numerator, BigInteger denominator, int scale) {
        BigInteger scaled = numerator.multiply(BigInteger.TEN.pow(scale)).multiply(BigInteger.TWO);
        BigInteger twiceDenominator = denominator.multiply(BigInteger.TWO);
        return new BigDecimal(scaled.add(denominator).divide(twiceDenominator), scale);
    }

    /** Values from every magnitude a total can reach, including 0 and the long limit. */
    static long randomTotal(SplittableRandom random) {
        return switch (random.nextInt(5)) {
            case 0 -> random.nextLong(0, 10);
            case 1 -> random.nextLong(0, 1_000_000);
            case 2 -> random.nextLong(0, 1_000_000_000_000L);
            case 3 -> random.nextLong(0, Long.MAX_VALUE);
            default -> Long.MAX_VALUE - random.nextLong(0, 1_000);
        };
    }

    @Test
    void ratiosAreEmptyWhenTheDenominatorIsZero() {
        CampaignTotals campaign = totals("A", 0, 5, 1_000_000, 0);

        assertTrue(campaign.ctr(4).isEmpty());
        assertTrue(campaign.cpa(2).isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"20000, 1, 0.0001", "20000, 2, 0.0001", "20000, 3, 0.0002", "3, 1, 0.3333", "3, 2, 0.6667",
            "100, 0, 0.0000", "100, 250, 2.5000"})
    void ctrRoundsHalfUpToFourDecimals(long impressions, long clicks, String expected) {
        assertEquals(new BigDecimal(expected), totals("A", impressions, clicks, 0, 1).ctr(4).orElseThrow());
    }

    @ParameterizedTest
    @CsvSource({"5000, 1, 0.01", "4999, 1, 0.00", "15000, 2, 0.01", "1000000, 3, 0.33", "2000000, 3, 0.67",
            "0, 5, 0.00"})
    void cpaRoundsHalfUpToTwoDecimals(long spendMicros, long conversions, String expected) {
        assertEquals(new BigDecimal(expected), totals("A", 1, 1, spendMicros, conversions).cpa(2).orElseThrow());
    }

    @Test
    void cpaIsComputedFromTheExactSpendNotFromTheRoundedTotal() {
        // spend 0.025 is shown as 0.03, but CPA is 0.025 / 2 = 0.0125 -> 0.01, not 0.03 / 2 = 0.015 -> 0.02.
        assertEquals("A,1,1,0.03,2,1.0000,0.01", CsvReportWriter.formatRow(totals("A", 1, 1, 25_000, 2)));
    }

    @Test
    void roundingMatchesIntegerArithmeticOnRandomTotals() {
        SplittableRandom random = new SplittableRandom(20251213);
        BigInteger microsPerUnit = BigInteger.valueOf(1_000_000);
        for (int i = 0; i < 100_000; i++) {
            long impressions = Math.max(1, randomTotal(random));
            long clicks = randomTotal(random);
            long spendMicros = randomTotal(random);
            long conversions = Math.max(1, randomTotal(random));
            CampaignTotals campaign = totals("A", impressions, clicks, spendMicros, conversions);
            String context = campaign.toString();

            assertEquals(halfUp(BigInteger.valueOf(clicks), BigInteger.valueOf(impressions), 4),
                    campaign.ctr(4).orElseThrow(), context);
            assertEquals(halfUp(BigInteger.valueOf(spendMicros), BigInteger.valueOf(conversions).multiply(microsPerUnit), 2),
                    campaign.cpa(2).orElseThrow(), context);
            assertEquals(halfUp(BigInteger.valueOf(spendMicros), microsPerUnit, 2).toPlainString(),
                    CsvReportWriter.formatRow(campaign).split(",")[3], context);
        }
    }
}
