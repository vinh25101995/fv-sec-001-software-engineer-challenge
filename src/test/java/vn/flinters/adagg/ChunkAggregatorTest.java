package vn.flinters.adagg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.management.ManagementFactory;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChunkAggregatorTest {

    private static final String ROW = "CMP001,2025-01-01,1000,30,12.34,2\n";

    @TempDir
    Path dir;

    private Path write(String name, String content) throws IOException {
        return Files.writeString(dir.resolve(name), content);
    }

    private static ChunkAggregator.ChunkResult aggregate(Path file, int bufferSize) throws IOException {
        try (FileChannel channel = FileChannel.open(file)) {
            return new ChunkAggregator(channel, new ChunkSplitter.Chunk(0, channel.size()), bufferSize).call();
        }
    }

    @Test
    void failsWhenTheFileIsShorterThanTheChunk() throws IOException {
        Path file = write("short.csv", ROW);

        try (FileChannel channel = FileChannel.open(file)) {
            ChunkAggregator aggregator = new ChunkAggregator(channel, new ChunkSplitter.Chunk(0, channel.size() + 100), 64);

            EOFException e = assertThrows(EOFException.class, aggregator::call);
            assertTrue(e.getMessage().startsWith("File shrank while reading"), e.getMessage());
        }
    }

    @Test
    void stopsWhenTheWorkerIsInterrupted() throws IOException {
        Path file = write("data.csv", ROW.repeat(10));

        try (FileChannel channel = FileChannel.open(file)) {
            ChunkAggregator aggregator = new ChunkAggregator(channel, new ChunkSplitter.Chunk(0, channel.size()), 64);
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
        aggregate(small, ChunkAggregator.DEFAULT_BUFFER_SIZE);

        long before = threads.getCurrentThreadAllocatedBytes();
        aggregate(small, ChunkAggregator.DEFAULT_BUFFER_SIZE);
        long smallAllocation = threads.getCurrentThreadAllocatedBytes() - before;
        before = threads.getCurrentThreadAllocatedBytes();
        ChunkAggregator.ChunkResult result = aggregate(large, ChunkAggregator.DEFAULT_BUFFER_SIZE);
        long largeAllocation = threads.getCurrentThreadAllocatedBytes() - before;

        assertEquals(200_000, result.rowCount());
        // 199,000 more rows: even 8 bytes per row would add about 1.6 MB.
        assertTrue(largeAllocation - smallAllocation < 256 * 1024,
                "small file allocated " + smallAllocation + " bytes, large file " + largeAllocation);
    }
}
