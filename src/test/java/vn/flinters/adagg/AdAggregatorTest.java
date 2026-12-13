package vn.flinters.adagg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static vn.flinters.adagg.TestData.HEADER;
import static vn.flinters.adagg.TestData.totals;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class AdAggregatorTest {

    @TempDir
    Path dir;

    @Test
    void aggregatesReadmeExample() throws IOException {
        AggregationResult result = aggregate(TestData.README_EXAMPLE, 1);

        assertEquals(5, result.rowCount());
        assertEquals(List.of(
                totals("CMP001", 26_000, 640, 93_700_000, 27),
                totals("CMP002", 16_500, 270, 59_000_000, 9),
                totals("CMP003", 5_000, 60, 15_000_000, 3)), result.campaigns());
    }

    @ParameterizedTest
    @CsvSource({"12, 12000000", "12.3, 12300000", "12.34, 12340000", "0.000001, 1", "1.123456, 1123456", "0, 0"})
    void parsesSpendExactlyUpToSixDecimals(String spend, long expectedMicros) throws IOException {
        AggregationResult result = aggregate(HEADER + "\nCMP001,2025-01-01,10,1," + spend + ",1\n", 1);

        assertEquals(expectedMicros, result.campaigns().getFirst().spendMicros());
    }

    @Test
    void handlesCrlfLineEndingsAndMissingTrailingNewline() throws IOException {
        String csv = HEADER + "\r\nCMP001,2025-01-01,100,5,1.50,1\r\nCMP001,2025-01-02,100,5,1.50,0";

        AggregationResult result = aggregate(csv, 1);

        assertEquals(List.of(totals("CMP001", 200, 10, 3_000_000, 1)), result.campaigns());
    }

    @Test
    void acceptsUtf8BomBeforeHeader() throws IOException {
        AggregationResult result = aggregate("﻿" + HEADER + "\nCMP001,2025-01-01,1,1,1,1\n", 1);

        assertEquals(1, result.rowCount());
    }

    @Test
    void skipsBlankLines() throws IOException {
        AggregationResult result = aggregate(HEADER + "\nCMP001,2025-01-01,1,1,1,1\n\n\r\nCMP001,2025-01-02,1,1,1,1\n\n", 1);

        assertEquals(2, result.rowCount());
    }

    @Test
    void keepsZeroConversionAndZeroImpressionCampaigns() throws IOException {
        String csv = HEADER + "\nCMP001,2025-01-01,100,5,2.00,0\nCMP002,2025-01-01,0,0,0,0\n";

        AggregationResult result = aggregate(csv, 1);

        assertEquals(List.of(totals("CMP001", 100, 5, 2_000_000, 0), totals("CMP002", 0, 0, 0, 0)),
                result.campaigns());
    }

    @ParameterizedTest
    @ValueSource(strings = {HEADER, HEADER + "\n", HEADER + "\r\n"})
    void headerOnlyFileYieldsNoCampaigns(String csv) throws IOException {
        AggregationResult result = aggregate(csv, 4);

        assertEquals(0, result.rowCount());
        assertTrue(result.campaigns().isEmpty());
    }

    @Test
    void rejectsEmptyFile() {
        MalformedRowException e = assertThrows(MalformedRowException.class, () -> aggregate("", 1));

        assertTrue(e.reason().contains("file is empty"));
    }

    @Test
    void rejectsUnexpectedHeader() {
        MalformedRowException e = assertThrows(MalformedRowException.class,
                () -> aggregate("campaign,date,impressions,clicks,spend,conversions\n", 1));

        assertEquals(0, e.byteOffset());
        assertTrue(e.reason().contains("unexpected header"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "CMP001,2025-01-01,100,5,1.00          | expected 6 fields but found 5",
            "CMP001,2025-01-01,100,5,1.00,1,9      | expected 6 fields but found more",
            ",2025-01-01,100,5,1.00,1              | campaign_id is empty",
            "CMP 001,2025-01-01,100,5,1.00,1       | campaign_id contains whitespace",
            "\"CMP001\",2025-01-01,100,5,1.00,1    | campaign_id contains whitespace, quotes",
            "=CMP001,2025-01-01,100,5,1.00,1       | campaign_id must not start with =, +, - or @",
            "+CMP001,2025-01-01,100,5,1.00,1       | campaign_id must not start with =, +, - or @",
            "-CMP001,2025-01-01,100,5,1.00,1       | campaign_id must not start with =, +, - or @",
            "@SUM(1),2025-01-01,100,5,1.00,1       | campaign_id must not start with =, +, - or @",
            "CMP001,2025/01/01,100,5,1.00,1        | date must be in YYYY-MM-DD format",
            "CMP001,2025-02-30,100,5,1.00,1        | date is not a valid calendar date",
            "CMP001,2025-13-01,100,5,1.00,1        | date is not a valid calendar date",
            "CMP001,2025-01-01,,5,1.00,1           | impressions is empty",
            "CMP001,2025-01-01,-100,5,1.00,1       | impressions must be a non-negative integer",
            "CMP001,2025-01-01,100,5.5,1.00,1      | clicks must be a non-negative integer",
            "CMP001,2025-01-01,100,abc,1.00,1      | clicks must be a non-negative integer",
            "CMP001,2025-01-01,100,5,1.1234567,1   | spend must be a non-negative decimal with at most 6",
            "CMP001,2025-01-01,100,5,-1.00,1       | spend must be a non-negative decimal",
            "CMP001,2025-01-01,100,5,.50,1         | spend must be a non-negative decimal",
            "CMP001,2025-01-01,100,5,1.,1          | spend must be a non-negative decimal",
            "CMP001,2025-01-01,100,5,1e3,1         | spend must be a non-negative decimal",
            "CMP001,2025-01-01,100,5,,1            | spend is empty",
            "CMP001,2025-01-01,100,5,1.00,         | conversions is empty",
            "CMP001,2025-01-01,100,5,1.00,1234567890123456789 | conversions must be a non-negative integer of at most 18 digits",
    })
    void rejectsMalformedRowWithReasonAndOffset(String badRow, String expectedReason) {
        String goodRow = "CMP009,2024-02-29,10,1,0.10,1\n";
        String csv = HEADER + "\n" + goodRow + badRow.strip() + "\n" + goodRow;

        MalformedRowException e = assertThrows(MalformedRowException.class, () -> aggregate(csv, 1));

        assertTrue(e.reason().startsWith(expectedReason.strip()), e.reason());
        assertEquals(HEADER.length() + 1 + goodRow.length(), e.byteOffset());
        assertEquals(badRow.strip(), e.row());
    }

    @Test
    void acceptsNonAsciiUtf8CampaignIds() throws IOException {
        String csv = HEADER + "\nCMPé01,2025-01-01,100,5,1.00,1\nキャンペーン,2025-01-01,10,1,2.00,1\nCMPé01,2025-01-02,100,5,1.00,1\n";

        AggregationResult result = aggregate(csv, 2);

        assertEquals(List.of(
                totals("CMPé01", 200, 10, 2_000_000, 2),
                totals("キャンペーン", 10, 1, 2_000_000, 1)), result.campaigns());
    }

    @Test
    void rejectsCampaignIdThatIsNotValidUtf8() throws IOException {
        byte[] header = (HEADER + "\n").getBytes(StandardCharsets.UTF_8);
        byte[] row = {'C', 'M', 'P', (byte) 0xFF, ',', '2', '0', '2', '5', '-', '0', '1', '-', '0', '1',
                ',', '1', ',', '1', ',', '1', ',', '1', '\n'};
        Path file = dir.resolve("invalid-utf8.csv");
        Files.write(file, header);
        Files.write(file, row, StandardOpenOption.APPEND);

        MalformedRowException e = assertThrows(MalformedRowException.class, () -> new AdAggregator(1).aggregate(file));

        assertEquals("campaign_id is not valid UTF-8", e.reason());
        assertEquals(header.length, e.byteOffset());
    }

    @Test
    void rejectsDeleteControlCharacterInCampaignId() {
        MalformedRowException e = assertThrows(MalformedRowException.class,
                () -> aggregate(HEADER + "\nCMP\u007F1,2025-01-01,1,1,1,1\n", 1));

        assertTrue(e.reason().startsWith("campaign_id contains whitespace"), e.reason());
    }

    @Test
    void rejectsThreadCountOutsideBounds() {
        assertThrows(IllegalArgumentException.class, () -> new AdAggregator(0));
        assertThrows(IllegalArgumentException.class, () -> new AdAggregator(AdAggregator.MAX_THREADS + 1));
    }

    @Test
    void rejectsTotalsThatOverflow() {
        String row = "CMP001,2025-01-01,900000000000000000,1,1,1\n";
        String csv = HEADER + "\n" + row.repeat(11);

        MalformedRowException e = assertThrows(MalformedRowException.class, () -> aggregate(csv, 1));

        assertTrue(e.reason().contains("overflow"));
    }

    @Test
    void rejectsLineLongerThanBuffer() {
        String csv = HEADER + "\nCMP001,2025-01-01,1,1,1,1\n" + "CMP" + "9".repeat(200) + ",2025-01-01,1,1,1,1\n";

        MalformedRowException e = assertThrows(MalformedRowException.class,
                () -> new AdAggregator(1, 64).aggregate(TestData.writeCsv(dir, csv)));

        assertTrue(e.reason().startsWith("line longer than 64 bytes"));
    }

    @Test
    void failsFastWhenMalformedRowIsInAnyParallelChunk() throws IOException {
        StringBuilder csv = new StringBuilder(HEADER).append('\n');
        for (int i = 0; i < 5_000; i++) {
            csv.append(i == 4_321 ? "CMP001,2025-01-01,oops,1,1,1" : "CMP001,2025-01-01,1,1,1,1").append('\n');
        }

        assertThrows(MalformedRowException.class,
                () -> new AdAggregator(8, 256).aggregate(TestData.writeCsv(dir, csv.toString())));
    }

    @Test
    void resultIsIdenticalRegardlessOfThreadCountAndBufferSize() throws IOException {
        Random random = new Random(42);
        StringBuilder csv = new StringBuilder(HEADER).append('\n');
        for (int i = 0; i < 20_000; i++) {
            csv.append("CMP").append(String.format("%03d", random.nextInt(37))).append(',')
                    .append("2025-0").append(1 + random.nextInt(6)).append('-').append(10 + random.nextInt(18)).append(',')
                    .append(random.nextInt(50_000)).append(',')
                    .append(random.nextInt(2_000)).append(',')
                    .append(random.nextInt(3_000)).append('.').append(random.nextInt(100)).append(',')
                    .append(random.nextInt(60))
                    .append(random.nextBoolean() ? "\n" : "\r\n");
        }
        Path file = TestData.writeCsv(dir, csv.toString());

        AggregationResult reference = new AdAggregator(1).aggregate(file);
        for (int threads : new int[] {2, 3, 7, 16}) {
            for (int bufferSize : new int[] {64, 1000, ChunkAggregator.DEFAULT_BUFFER_SIZE}) {
                assertEquals(reference, new AdAggregator(threads, bufferSize).aggregate(file),
                        "threads=" + threads + ", bufferSize=" + bufferSize);
            }
        }
        assertEquals(20_000, reference.rowCount());
    }

    @Test
    void detectsOverflowThatOnlyAppearsWhenMergingChunks() {
        // With 2 threads the rows split 7 + 5: each chunk's total fits in a long, the sum (1.2e19) does not.
        String csv = HEADER + "\n" + "CMP001,2025-01-01,999999999999999999,1,1.00,1\n".repeat(12);

        assertThrows(ArithmeticException.class, () -> aggregate(csv, 2));
        MalformedRowException singleThread = assertThrows(MalformedRowException.class, () -> aggregate(csv, 1));
        assertEquals("campaign totals overflow a 64-bit integer", singleThread.reason());
    }

    @Test
    void rejectsHeaderLongerThanLimit() {
        MalformedRowException e = assertThrows(MalformedRowException.class, () -> aggregate("x".repeat(5_000), 1));

        assertEquals(0, e.byteOffset());
        assertEquals("header line exceeds 4096 bytes", e.reason());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n", "﻿", "﻿\n", "﻿\r\n", "﻿﻿" + HEADER + "\n"})
    void rejectsBlankHeaderOrRepeatedBom(String csv) {
        MalformedRowException e = assertThrows(MalformedRowException.class, () -> aggregate(csv, 1));

        assertTrue(e.reason().startsWith("unexpected header"), e.reason());
    }

    @Test
    void rejectsTruncatedBom() throws IOException {
        Path file = dir.resolve("truncated-bom.csv");
        Files.write(file, new byte[] {(byte) 0xEF, (byte) 0xBB});
        Files.writeString(file, HEADER + "\nCMP001,2025-01-01,1,1,1,1\n", StandardOpenOption.APPEND);

        MalformedRowException e = assertThrows(MalformedRowException.class, () -> new AdAggregator(1).aggregate(file));

        assertTrue(e.reason().startsWith("unexpected header"), e.reason());
    }

    /**
     * Random files with varying line lengths, UTF-8 ids (including two whose hashes collide), CRLF, blank
     * lines and an optional final newline, compared with a simple reference implementation for many
     * thread counts and buffer sizes, so chunk and buffer boundaries fall at every kind of position.
     */
    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4, 5})
    void matchesAnIndependentReferenceOnRandomFiles(long seed) throws IOException {
        SplittableRandom random = new SplittableRandom(seed);
        String csv = randomCsv(random, 3_000);
        AggregationResult expected = referenceAggregate(csv);
        Path file = TestData.writeCsv(dir, csv);

        for (int threads : new int[] {1, 2, 3, 7, 16}) {
            for (int bufferSize : new int[] {96, 257, 1000, ChunkAggregator.DEFAULT_BUFFER_SIZE}) {
                assertEquals(expected, new AdAggregator(threads, bufferSize).aggregate(file),
                        "seed=" + seed + ", threads=" + threads + ", bufferSize=" + bufferSize);
            }
        }
    }

    private static String randomCsv(SplittableRandom random, int rows) {
        String[] alphabet = {"A", "B", "7", "a", "é", "日", "Ω", "😀"};
        List<String> ids = new ArrayList<>(List.of("CMPAa", "CMPBB"));
        while (ids.size() < 40) {
            StringBuilder id = new StringBuilder("C");
            for (int length = random.nextInt(1, 9); length > 0; length--) {
                id.append(alphabet[random.nextInt(alphabet.length)]);
            }
            ids.add(id.toString());
        }
        StringBuilder csv = new StringBuilder(random.nextBoolean() ? "﻿" : "").append(HEADER).append('\n');
        for (int i = 0; i < rows; i++) {
            YearMonth month = YearMonth.of(random.nextInt(2024, 2026), random.nextInt(1, 13));
            csv.append(ids.get(random.nextInt(ids.size()))).append(',')
                    .append(month.atDay(random.nextInt(1, month.lengthOfMonth() + 1))).append(',')
                    .append(random.nextInt(1_000_000)).append(',')
                    .append(random.nextInt(10_000)).append(',')
                    .append(random.nextInt(100_000));
            if (random.nextBoolean()) {
                csv.append('.');
                for (int digits = random.nextInt(1, 7); digits > 0; digits--) {
                    csv.append(random.nextInt(10));
                }
            }
            csv.append(',').append(random.nextInt(1_000));
            boolean last = i == rows - 1;
            if (!last || random.nextBoolean()) {
                csv.append(random.nextBoolean() ? "\n" : "\r\n");
            }
            if (!last && random.nextInt(50) == 0) {
                csv.append(random.nextBoolean() ? "\n" : "\r\n");
            }
        }
        return csv.toString();
    }

    /** Straightforward String/BigDecimal implementation, sharing no code with the byte parser. */
    private static AggregationResult referenceAggregate(String csv) {
        String[] lines = csv.replaceFirst("^﻿", "").split("\n", -1);
        assertEquals(HEADER, lines[0]);
        Map<String, long[]> sums = new TreeMap<>();
        long rows = 0;
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].endsWith("\r") ? lines[i].substring(0, lines[i].length() - 1) : lines[i];
            if (line.isEmpty()) {
                continue;
            }
            String[] fields = line.split(",", -1);
            long[] sum = sums.computeIfAbsent(fields[0], id -> new long[4]);
            sum[0] += Long.parseLong(fields[2]);
            sum[1] += Long.parseLong(fields[3]);
            sum[2] += new BigDecimal(fields[4]).movePointRight(CampaignTotals.SPEND_SCALE).longValueExact();
            sum[3] += Long.parseLong(fields[5]);
            rows++;
        }
        List<CampaignTotals> campaigns = new ArrayList<>();
        sums.forEach((id, sum) -> campaigns.add(totals(id, sum[0], sum[1], sum[2], sum[3])));
        return new AggregationResult(campaigns, rows);
    }

    private AggregationResult aggregate(String csv, int threads) throws IOException {
        return new AdAggregator(threads).aggregate(TestData.writeCsv(dir, csv));
    }
}
