package vn.flinters.adagg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static vn.flinters.adagg.TestData.totals;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class RowParserTest {

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** Receives the totals of every parser this test creates. */
    private final SharedCampaignTable table = new SharedCampaignTable();

    private RowParser newParser() {
        return new RowParser(table, AdAggregator.DEFAULT_LOCAL_CAMPAIGN_LIMIT);
    }

    /** Parses complete rows, each ending in '\n', and returns the parser. */
    private RowParser parseAll(String rows) {
        byte[] bytes = ascii(rows);
        RowParser parser = newParser();
        int position = 0;
        while (position < bytes.length) {
            position = parser.parseRow(bytes, position, bytes.length, position, false);
            assertNotEquals(RowParser.INCOMPLETE, position);
        }
        return parser;
    }

    private MalformedRowException rejected(String row) {
        return assertThrows(MalformedRowException.class, () -> parseAll(row + "\n"));
    }

    /** Drains the parser into the shared table and returns the table's totals by campaign id. */
    private Map<String, CampaignTotals> totalsOf(RowParser parser) {
        parser.finish();
        Map<String, CampaignTotals> result = new TreeMap<>();
        table.totals().forEach(totals -> result.put(totals.campaignId(), totals));
        return result;
    }

    @Test
    void returnsIndexAfterNewlineAndCountsRow() {
        byte[] bytes = ascii("CMP001,2025-01-01,10,1,2.50,1\nCMP002");
        RowParser parser = newParser();

        int next = parser.parseRow(bytes, 0, bytes.length, 0, false);

        assertEquals(30, next);
        assertEquals(1, parser.rowCount());
        assertEquals(RowParser.INCOMPLETE, parser.parseRow(bytes, next, bytes.length, next, false));
        assertEquals(1, parser.rowCount());
    }

    @Test
    void lastRowWithoutNewlineIsParsedAtEndOfInput() {
        byte[] bytes = ascii("CMP001,2025-01-01,10,1,2.50,1");
        RowParser parser = newParser();

        assertEquals(bytes.length, parser.parseRow(bytes, 0, bytes.length, 0, true));

        assertEquals(Map.of("CMP001", totals("CMP001", 10, 1, 2_500_000, 1)), totalsOf(parser));
    }

    @Test
    void truncatedLastRowIsRejectedOnlyAtEndOfInput() {
        byte[] bytes = ascii("CMP001,2025-01-01,10,1,2.50");
        RowParser parser = newParser();

        assertEquals(RowParser.INCOMPLETE, parser.parseRow(bytes, 0, bytes.length, 0, false));
        MalformedRowException e = assertThrows(MalformedRowException.class,
                () -> parser.parseRow(bytes, 0, bytes.length, 0, true));

        assertEquals("expected 6 fields but found 5", e.reason());
    }

    @Test
    void lastRowWithoutNewlineAndTooManyFieldsIsRejected() {
        byte[] bytes = ascii("CMP001,2025-01-01,10,1,2.50,1,extra");

        MalformedRowException e = assertThrows(MalformedRowException.class,
                () -> newParser().parseRow(bytes, 0, bytes.length, 77, true));

        assertEquals("expected 6 fields but found more", e.reason());
        assertEquals(77, e.byteOffset());
        assertEquals("CMP001,2025-01-01,10,1,2.50,1,extra", e.row());
    }

    @Test
    void lastRowThatIsOnlyACarriageReturnIsIgnored() {
        byte[] bytes = ascii("\r");
        RowParser parser = newParser();

        assertEquals(1, parser.parseRow(bytes, 0, bytes.length, 0, true));

        assertEquals(0, parser.rowCount());
        assertTrue(totalsOf(parser).isEmpty());
    }

    @Test
    void drainsIntoTheSharedTableWhenTheLocalLimitIsReachedAndAtFinish() {
        RowParser parser = new RowParser(table, 2);
        byte[] bytes = ascii("A,2025-01-01,1,1,1,1\nB,2025-01-01,1,1,1,1\nC,2025-01-01,1,1,1,1\n"
                + "A,2025-01-01,1,1,1,1\nD,2025-01-01,1,1,1,1\nA,2025-01-01,1,1,1,1\n");
        int position = 0;
        int drainedBeforeFinish = 0;
        while (position < bytes.length) {
            position = parser.parseRow(bytes, position, bytes.length, position, false);
            drainedBeforeFinish = Math.max(drainedBeforeFinish, table.size());
        }

        assertTrue(drainedBeforeFinish >= 2, "no early drain: " + drainedBeforeFinish);
        assertEquals(Map.of(
                "A", totals("A", 3, 3, 3_000_000, 3),
                "B", totals("B", 1, 1, 1_000_000, 1),
                "C", totals("C", 1, 1, 1_000_000, 1),
                "D", totals("D", 1, 1, 1_000_000, 1)), totalsOf(parser));
        assertEquals(6, parser.rowCount());
    }

    @Test
    void rejectsLocalLimitBelowOne() {
        assertThrows(IllegalArgumentException.class, () -> new RowParser(table, 0));
    }

    @Test
    void defersTooManyFieldsErrorUntilWholeLineIsBuffered() {
        byte[] partial = ascii("CMP001,2025-01-01,10,1,2.50,1,extra");
        byte[] whole = ascii("CMP001,2025-01-01,10,1,2.50,1,extra,more\r\n");
        RowParser parser = newParser();

        assertEquals(RowParser.INCOMPLETE, parser.parseRow(partial, 0, partial.length, 0, false));
        MalformedRowException e = assertThrows(MalformedRowException.class,
                () -> parser.parseRow(whole, 0, whole.length, 500, false));

        assertEquals("expected 6 fields but found more", e.reason());
        assertEquals(500, e.byteOffset());
        assertEquals("CMP001,2025-01-01,10,1,2.50,1,extra,more", e.row());
    }

    @Test
    void keepsCampaignsWhoseIdsHaveTheSameHashSeparate() {
        // "Aa" and "BB" hash alike under any 31-based polynomial hash, so these ids collide in CampaignTable.
        assertEquals("Aa".hashCode(), "BB".hashCode());

        RowParser parser = parseAll("CMPAa,2025-01-01,100,10,1.00,1\nCMPBB,2025-01-01,200,20,2.00,2\nCMPAa,2025-01-02,1,1,0.50,0\n");

        assertEquals(Map.of(
                "CMPAa", totals("CMPAa", 101, 11, 1_500_000, 1),
                "CMPBB", totals("CMPBB", 200, 20, 2_000_000, 2)), totalsOf(parser));
    }

    // --- date -------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"2024-02-29", "2000-02-29", "0000-02-29", "2025-02-28", "2025-01-31", "2025-03-31",
            "2025-04-30", "2025-06-30", "2025-07-31", "2025-08-31", "2025-12-31", "9999-12-31"})
    void acceptsValidCalendarDates(String date) {
        assertEquals(1, parseAll("CMP001," + date + ",1,1,1,1\n").rowCount());
    }

    @ParameterizedTest
    @ValueSource(strings = {"2025-02-29", "1900-02-29", "2100-02-29", "2024-02-30", "2025-04-31", "2025-06-31",
            "2025-09-31", "2025-11-31", "2025-01-32", "2025-00-10", "2025-13-01", "2025-01-00", "2025-99-99"})
    void rejectsImpossibleCalendarDates(String date) {
        assertEquals("date is not a valid calendar date", rejected("CMP001," + date + ",1,1,1,1").reason());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "2025-1-01", "2025-01-1", "2025-01-011", " 2025-01-01", "20250-1-01", "2025/01-01",
            "2025-01/01", "a025-01-01", "2a25-01-01", "20a5-01-01", "202a-01-01", "2025-a1-01", "2025-0a-01",
            "2025-01-a1", "2025-01-0a"})
    void rejectsDatesNotInIsoFormat(String date) {
        assertEquals("date must be in YYYY-MM-DD format", rejected("CMP001," + date + ",1,1,1,1").reason());
    }

    @Test
    void dateValidationAgreesWithJavaTime() {
        DateTimeFormatter strictIso = DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);
        int[] years = {0, 1, 4, 100, 400, 1900, 1996, 2000, 2023, 2024, 2025, 2100, 2400, 9999};
        for (int year : years) {
            for (int month = 0; month <= 13; month++) {
                for (int day = 0; day <= 32; day++) {
                    String date = String.format(Locale.ROOT, "%04d-%02d-%02d", year, month, day);
                    String row = "CMP001," + date + ",1,1,1,1";
                    if (isValid(strictIso, date)) {
                        assertEquals(1, parseAll(row + "\n").rowCount(), date);
                    } else {
                        assertEquals("date is not a valid calendar date", rejected(row).reason(), date);
                    }
                }
            }
        }
    }

    private static boolean isValid(DateTimeFormatter formatter, String date) {
        try {
            LocalDate.parse(date, formatter);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    // --- impressions, clicks, conversions ---------------------------------------------------

    @ParameterizedTest
    @CsvSource({"0, 0", "007, 7", "999999999999999999, 999999999999999999", "000000000000000001, 1"})
    void parsesCountsOfUpToEighteenDigits(String text, long expected) {
        RowParser parser = parseAll("CMP001,2025-01-01," + text + "," + text + ",0," + text + "\n");

        assertEquals(Map.of("CMP001", totals("CMP001", expected, expected, 0, expected)), totalsOf(parser));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1000000000000000000", "0000000000000000001", "1 ", "+1", "1_000", "0x10", "١"})
    void rejectsCountsThatAreNotPlainIntegersOfAtMostEighteenDigits(String clicks) {
        assertEquals("clicks must be a non-negative integer of at most 18 digits",
                rejected("CMP001,2025-01-01,1," + clicks + ",1.00,1").reason());
    }

    // --- spend ------------------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({"999999999999.999999, 999999999999999999", "000000000001.5, 1500000", "00.50, 500000",
            "0.000000, 0", "7, 7000000"})
    void parsesSpendAtItsLimits(String spend, long expectedMicros) {
        RowParser parser = parseAll("CMP001,2025-01-01,1,1," + spend + ",1\n");

        assertEquals(expectedMicros, totalsOf(parser).get("CMP001").spendMicros());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1000000000000", "1000000000000.5", "1.2a", "1.2.3", "1..2", "1.-2", "1.+2", "1 ", "a"})
    void rejectsSpendOutsideItsFormat(String spend) {
        assertEquals("spend must be a non-negative decimal with at most 6 decimal places",
                rejected("CMP001,2025-01-01,1,1," + spend + ",1").reason());
    }

    // --- allocation -------------------------------------------------------------------------

    @Test
    void doesNotAllocatePerRowForKnownNonAsciiCampaigns() {
        byte[] row = ascii("CMPé01,2025-01-01,10,1,2.50,1\n");
        RowParser parser = newParser();
        parser.parseRow(row, 0, row.length, 0, false);
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

        long before = threads.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 100_000; i++) {
            parser.parseRow(row, 0, row.length, 0, false);
        }
        long allocated = threads.getCurrentThreadAllocatedBytes() - before;

        assertEquals(100_001, parser.rowCount());
        assertTrue(allocated < 256 * 1024, "allocated " + allocated + " bytes for 100,000 rows of a known campaign");
    }
}
