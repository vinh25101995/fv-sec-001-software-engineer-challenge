package vn.flinters.adagg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.management.ManagementFactory;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChunkAggregatorTest {

    private static final String ROW = "CMP001,2025-01-01,1000,30,12.34,2\n";

    @TempDir
    Path dir;

    private Path write(String name, String content) throws IOException {
        return Files.writeString(dir.resolve(name), content);
    }

    private static long aggregate(Path file, int bufferSize, SharedCampaignTable totals) throws IOException {
        try (FileChannel channel = FileChannel.open(file)) {
            return new ChunkAggregator(channel, 0, channel.size(), totals, bufferSize,
                    AdAggregator.DEFAULT_LOCAL_CAMPAIGN_LIMIT).call();
        }
    }

    @Test
    void readsABoundedRangeIntoTheSharedTable() throws IOException {
        Path file = write("data.csv", ROW.repeat(3) + "garbage that is outside the range");
        SharedCampaignTable totals = new SharedCampaignTable();

        try (FileChannel channel = FileChannel.open(file)) {
            long rows = new ChunkAggregator(channel, 0, ROW.length() * 3L, totals, 64, 1).call();
            assertEquals(3, rows);
        }

        assertEquals(List.of(new CampaignTotals("CMP001", 3_000, 90, 37_020_000, 6)), TestData.sorted(totals.totals()));
    }

    @Test
    void readsAStreamToItsEnd() throws IOException {
        SharedCampaignTable totals = new SharedCampaignTable();
        String data = ROW.repeat(5) + "CMP002,2025-01-01,1,1,1,1";

        long rows = new ChunkAggregator(Channels.newChannel(new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8))),
                100, ChunkAggregator.TO_END, totals, 64, 4).call();

        assertEquals(6, rows);
        assertEquals(2, totals.size());
    }

    @Test
    void reportsOffsetsFromTheGivenStartOffset() {
        String data = ROW + "CMP001,2025-01-01,x,1,1,1\n";

        MalformedRowException e = assertThrows(MalformedRowException.class,
                () -> new ChunkAggregator(Channels.newChannel(new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8))),
                        1_000, ChunkAggregator.TO_END, new SharedCampaignTable(), 64, 4).call());

        assertEquals(1_000 + ROW.length(), e.byteOffset());
    }

    @Test
    void failsWhenTheFileIsShorterThanTheChunk() throws IOException {
        Path file = write("short.csv", ROW);

        try (FileChannel channel = FileChannel.open(file)) {
            ChunkAggregator aggregator = new ChunkAggregator(channel, 0, channel.size() + 100, new SharedCampaignTable(), 64, 4);

            EOFException e = assertThrows(EOFException.class, aggregator::call);
            assertTrue(e.getMessage().startsWith("File shrank while reading"), e.getMessage());
        }
    }

    @Test
    void stopsWhenTheWorkerIsInterrupted() throws IOException {
        Path file = write("data.csv", ROW.repeat(10));

        try (FileChannel channel = FileChannel.open(file)) {
            ChunkAggregator aggregator = new ChunkAggregator(channel, 0, channel.size(), new SharedCampaignTable(), 64, 4);
            Thread.currentThread().interrupt();
            try {
                InterruptedIOException e = assertThrows(InterruptedIOException.class, aggregator::call);
                assertEquals("Aggregation cancelled", e.getMessage());
            } finally {
                Thread.interrupted();
            }
        }
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test
    void allocationDoesNotGrowWithTheNumberOfRows() throws IOException {
        Path small = write("small.csv", ROW.repeat(1_000));
        Path large = write("large.csv", ROW.repeat(200_000));
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        aggregate(small, ChunkAggregator.DEFAULT_BUFFER_SIZE, new SharedCampaignTable());

        long before = threads.getCurrentThreadAllocatedBytes();
        aggregate(small, ChunkAggregator.DEFAULT_BUFFER_SIZE, new SharedCampaignTable());
        long smallAllocation = threads.getCurrentThreadAllocatedBytes() - before;
        before = threads.getCurrentThreadAllocatedBytes();
        long rows = aggregate(large, ChunkAggregator.DEFAULT_BUFFER_SIZE, new SharedCampaignTable());
        long largeAllocation = threads.getCurrentThreadAllocatedBytes() - before;

        assertEquals(200_000, rows);
        // 199,000 more rows: even 8 bytes per row would add about 1.6 MB.
        assertTrue(largeAllocation - smallAllocation < 256 * 1024,
                "small file allocated " + smallAllocation + " bytes, large file " + largeAllocation);
    }
}
