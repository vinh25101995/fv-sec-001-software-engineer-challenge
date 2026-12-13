package vn.flinters.adagg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static vn.flinters.adagg.TestData.HEADER;
import static vn.flinters.adagg.TestData.snapshot;
import static vn.flinters.adagg.TestData.sorted;
import static vn.flinters.adagg.TestData.totals;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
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
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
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
                totals("CMP003", 5_000, 60, 15_000_000, 3)), sorted(result));
    }

    @ParameterizedTest
    @CsvSource({"12, 12000000", "12.3, 12300000", "12.34, 12340000", "0.000001, 1", "1.123456, 1123456", "0, 0"})
    void parsesSpendExactlyUpToSixDecimals(String spend, long expectedMicros) throws IOException {
        AggregationResult result = aggregate(HEADER + "\nCMP001,2025-01-01,10,1," + spend + ",1\n", 1);

        assertEquals(expectedMicros, sorted(result).getFirst().spendMicros());
    }

    @Test
    void handlesCrlfLineEndingsAndMissingTrailingNewline() throws IOException {
        String csv = HEADER + "\r\nCMP001,2025-01-01,100,5,1.50,1\r\nCMP001,2025-01-02,100,5,1.50,0";

        AggregationResult result = aggregate(csv, 1);

        assertEquals(List.of(totals("CMP001", 200, 10, 3_000_000, 1)), sorted(result));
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
                sorted(result));
    }

    static List<String> headerOnlyFiles() {
        return List.of(HEADER, HEADER + "\n", HEADER + "\r\n");
    }

    @ParameterizedTest
    @MethodSource("headerOnlyFiles")
    void headerOnlyFileYieldsNoCampaigns(String csv) throws IOException {
        AggregationResult result = aggregate(csv, 4);

        assertEquals(0, result.rowCount());
        assertEquals(0, result.campaignCount());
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
                totals("キャンペーン", 10, 1, 2_000_000, 1)), sorted(result));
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
        assertThrows(IllegalArgumentException.class, () -> new AdAggregator(1, ChunkAggregator.DEFAULT_BUFFER_SIZE, 0));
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
    void reportsTheFirstMalformedRowInFileOrderWhateverTheThreadTiming() throws IOException {
        // With 4 threads the first bad row sits at the end of chunk 0, while chunks 1-3 have bad rows near
        // their start, so they usually fail first. The report must still be the first bad row in the file.
        String good = "CMP001,2025-01-01,1,1,1,1\n";
        StringBuilder csv = new StringBuilder(HEADER).append('\n');
        long expectedOffset = -1;
        for (int i = 0; i < 20_000; i++) {
            boolean bad = i == 4_990 || i == 5_010 || i == 10_005 || i == 15_001;
            if (i == 4_990) {
                expectedOffset = csv.length();
            }
            csv.append(bad ? "CMP001,2025-01-01,x" + i + ",1,1,1\n" : good);
        }
        Path file = TestData.writeCsv(dir, csv.toString());

        for (int run = 0; run < 20; run++) {
            for (int threads : new int[] {2, 4, 16}) {
                MalformedRowException e = assertThrows(MalformedRowException.class,
                        () -> new AdAggregator(threads, 256).aggregate(file));
                assertEquals(expectedOffset, e.byteOffset(), "threads=" + threads);
                assertEquals("CMP001,2025-01-01,x4990,1,1,1", e.row());
            }
        }
    }

    @Test
    void reportsAMalformedRowEvenWhenMergedTotalsAlsoOverflow() throws IOException {
        // Chunks 0 and 1 overflow only when merged; chunk 2 ends with a malformed row. A local limit of 1
        // makes workers drain constantly, so the overflow is usually seen before the malformed row.
        String big = "CMP001,2025-01-01,999999999999999999,1,1,1\nCMP002,2025-01-01,1,1,1,1\n";
        String csv = HEADER + "\n" + big.repeat(12) + "CMP003,2025-01-01,1,1,1,1\n".repeat(20) + "CMP003,bad,1,1,1,1\n";
        Path file = TestData.writeCsv(dir, csv);

        for (int run = 0; run < 20; run++) {
            MalformedRowException e = assertThrows(MalformedRowException.class,
                    () -> new AdAggregator(3, 256, 1).aggregate(file));
            assertEquals("date must be in YYYY-MM-DD format", e.reason());
        }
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

        TestData.Snapshot reference = snapshot(new AdAggregator(1).aggregate(file));
        for (int threads : new int[] {2, 3, 7, 16}) {
            for (int bufferSize : new int[] {64, 1000, ChunkAggregator.DEFAULT_BUFFER_SIZE}) {
                for (int localLimit : new int[] {1, 5, AdAggregator.DEFAULT_LOCAL_CAMPAIGN_LIMIT}) {
                    assertEquals(reference, snapshot(new AdAggregator(threads, bufferSize, localLimit).aggregate(file)),
                            "threads=" + threads + ", bufferSize=" + bufferSize + ", localLimit=" + localLimit);
                }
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

    static List<String> blankHeadersAndRepeatedBom() {
        String bom = "﻿";
        return List.of("\n", "\r\n", bom, bom + "\n", bom + "\r\n", bom + bom + HEADER + "\n");
    }

    @ParameterizedTest
    @MethodSource("blankHeadersAndRepeatedBom")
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
     * thread counts, buffer sizes and local campaign limits, so chunk and buffer boundaries and drains
     * into the shared table fall at every kind of position. The same bytes are also read as a stream,
     * as a stream that returns a few bytes per read, and as a gzip file.
     */
    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4, 5})
    void matchesAnIndependentReferenceOnRandomFiles(long seed) throws IOException {
        SplittableRandom random = new SplittableRandom(seed);
        String csv = randomCsv(random, 3_000);
        TestData.Snapshot expected = referenceAggregate(csv);
        Path file = TestData.writeCsv(dir, csv);
        byte[] bytes = csv.getBytes(StandardCharsets.UTF_8);

        for (int threads : new int[] {1, 2, 3, 7, 16}) {
            for (int bufferSize : new int[] {96, 257, 1000, ChunkAggregator.DEFAULT_BUFFER_SIZE}) {
                for (int localLimit : new int[] {1, 7, AdAggregator.DEFAULT_LOCAL_CAMPAIGN_LIMIT}) {
                    assertEquals(expected, snapshot(new AdAggregator(threads, bufferSize, localLimit).aggregate(file)),
                            "seed=" + seed + ", threads=" + threads + ", bufferSize=" + bufferSize + ", localLimit=" + localLimit);
                }
            }
        }
        for (int bufferSize : new int[] {96, 257, ChunkAggregator.DEFAULT_BUFFER_SIZE}) {
            AdAggregator aggregator = new AdAggregator(4, bufferSize, 7);
            assertEquals(expected, snapshot(aggregator.aggregate(new ByteArrayInputStream(bytes))), "stream, " + bufferSize);
            assertEquals(expected, snapshot(aggregator.aggregate(new TrickleInputStream(bytes, random.nextLong()))),
                    "trickle stream, " + bufferSize);
        }
        Path gzip = dir.resolve("input.csv.gz");
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(gzip))) {
            out.write(bytes);
        }
        AggregationResult fromGzip = new AdAggregator(8).aggregate(gzip);
        assertEquals(expected, snapshot(fromGzip), "gzip");
        assertEquals(1, fromGzip.workers());
    }

    /** Returns 1 to 7 bytes per read call, so every refill and header read sees partial data. */
    private static final class TrickleInputStream extends InputStream {
        private final byte[] bytes;
        private final SplittableRandom random;
        private int position;

        TrickleInputStream(byte[] bytes, long seed) {
            this.bytes = bytes;
            this.random = new SplittableRandom(seed);
        }

        @Override
        public int read() {
            return position < bytes.length ? bytes[position++] & 0xFF : -1;
        }

        @Override
        public int read(byte[] target, int offset, int length) {
            if (length == 0) {
                return 0;
            }
            if (position == bytes.length) {
                return -1;
            }
            int count = Math.min(Math.min(length, 1 + random.nextInt(7)), bytes.length - position);
            System.arraycopy(bytes, position, target, offset, count);
            position += count;
            return count;
        }
    }

    // --- sequential input: streams and gzip files ----------------------------------------------

    @Test
    void aggregatesAStreamWithTheSameResultAsTheFile() throws IOException {
        AggregationResult fromStream = new AdAggregator(4).aggregate(
                new ByteArrayInputStream(TestData.README_EXAMPLE.getBytes(StandardCharsets.UTF_8)));

        assertEquals(snapshot(aggregate(TestData.README_EXAMPLE, 4)), snapshot(fromStream));
        assertEquals(1, fromStream.workers());
    }

    @Test
    void reportsStreamOffsetsFromTheStartOfTheStream() {
        String csv = HEADER + "\nCMP001,2025-01-01,1,1,1,1\nCMP001,2025-01-01,x,1,1,1\n";

        MalformedRowException e = assertThrows(MalformedRowException.class,
                () -> new AdAggregator(1).aggregate(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8))));

        assertEquals(HEADER.length() + 1 + "CMP001,2025-01-01,1,1,1,1\n".length(), e.byteOffset());
    }

    @Test
    void rejectsAnEmptyStreamAndAnOverlongHeaderInAStream() {
        AdAggregator aggregator = new AdAggregator(1);

        MalformedRowException empty = assertThrows(MalformedRowException.class,
                () -> aggregator.aggregate(new ByteArrayInputStream(new byte[0])));
        MalformedRowException overlong = assertThrows(MalformedRowException.class,
                () -> aggregator.aggregate(new ByteArrayInputStream("x".repeat(5_000).getBytes(StandardCharsets.US_ASCII))));

        assertTrue(empty.reason().startsWith("file is empty"), empty.reason());
        assertEquals("header line exceeds 4096 bytes", overlong.reason());
    }

    @Test
    void leavesTheStreamOpen() throws IOException {
        boolean[] closed = {false};
        InputStream stream = new ByteArrayInputStream(TestData.README_EXAMPLE.getBytes(StandardCharsets.UTF_8)) {
            @Override
            public void close() {
                closed[0] = true;
            }
        };

        new AdAggregator(1).aggregate(stream);

        assertFalse(closed[0]);
    }

    @Test
    void detectsGzipFilesByContentNotByName() throws IOException {
        Path gzip = dir.resolve("no-extension");
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(gzip))) {
            out.write(TestData.README_EXAMPLE.getBytes(StandardCharsets.UTF_8));
        }

        assertEquals(snapshot(aggregate(TestData.README_EXAMPLE, 1)), snapshot(new AdAggregator(4).aggregate(gzip)));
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
    private static TestData.Snapshot referenceAggregate(String csv) {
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
        return new TestData.Snapshot(campaigns, rows);
    }

    private AggregationResult aggregate(String csv, int threads) throws IOException {
        return new AdAggregator(threads).aggregate(TestData.writeCsv(dir, csv));
    }
}
