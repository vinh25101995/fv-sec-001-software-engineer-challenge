package vn.flinters.adagg;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Validates the header, splits the data section into newline-aligned chunks, aggregates them in
 * parallel and merges the per-chunk results. Fails fast on the first malformed row.
 */
public final class AdAggregator {

    public static final String EXPECTED_HEADER = "campaign_id,date,impressions,clicks,spend,conversions";

    /**
     * Upper bound on worker threads. Each one holds a read buffer on the heap plus an equally sized NIO
     * temporary direct buffer; 64 x 128 KiB still fits comfortably in the recommended -Xmx16m.
     */
    public static final int MAX_THREADS = 64;

    private static final int MAX_HEADER_BYTES = 4096;
    private static final byte[] UTF8_BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private final int threads;
    private final int bufferSize;

    public AdAggregator(int threads) {
        this(threads, ChunkAggregator.DEFAULT_BUFFER_SIZE);
    }

    AdAggregator(int threads, int bufferSize) {
        if (threads < 1 || threads > MAX_THREADS) {
            throw new IllegalArgumentException("threads must be between 1 and " + MAX_THREADS + ", was " + threads);
        }
        this.threads = threads;
        this.bufferSize = bufferSize;
    }

    public AggregationResult aggregate(Path input) throws IOException {
        try (FileChannel channel = FileChannel.open(input, StandardOpenOption.READ)) {
            long dataStart = readHeader(channel);
            List<ChunkSplitter.Chunk> chunks = ChunkSplitter.split(channel, dataStart, channel.size(), threads);
            if (chunks.isEmpty()) {
                return new AggregationResult(List.of(), 0);
            }
            ExecutorService pool = Executors.newFixedThreadPool(Math.min(threads, chunks.size()));
            try {
                return aggregateChunks(channel, chunks, pool);
            } finally {
                pool.shutdownNow();
            }
        }
    }

    private AggregationResult aggregateChunks(FileChannel channel, List<ChunkSplitter.Chunk> chunks,
                                              ExecutorService pool) throws IOException {
        ExecutorCompletionService<ChunkAggregator.ChunkResult> completion = new ExecutorCompletionService<>(pool);
        for (ChunkSplitter.Chunk chunk : chunks) {
            completion.submit(new ChunkAggregator(channel, chunk, bufferSize));
        }
        Map<String, CampaignStats> merged = new HashMap<>();
        long rowCount = 0;
        for (int i = 0; i < chunks.size(); i++) {
            ChunkAggregator.ChunkResult result = awaitNext(completion);
            result.stats().forEach((id, stats) -> merged.computeIfAbsent(id, key -> new CampaignStats()).merge(stats));
            rowCount += result.rowCount();
        }
        List<CampaignTotals> campaigns = new ArrayList<>(merged.size());
        merged.forEach((id, stats) -> campaigns.add(stats.toTotals(id)));
        campaigns.sort(Comparator.comparing(CampaignTotals::campaignId));
        return new AggregationResult(campaigns, rowCount);
    }

    private static ChunkAggregator.ChunkResult awaitNext(
            ExecutorCompletionService<ChunkAggregator.ChunkResult> completion) throws IOException {
        try {
            Future<ChunkAggregator.ChunkResult> future = completion.take();
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while aggregating");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof IOException io) {
                throw io;
            }
            throw new IllegalStateException("Unexpected failure in aggregation worker", cause);
        }
    }

    /** Validates the header line and returns the byte offset where data rows begin. */
    private static long readHeader(FileChannel channel) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(MAX_HEADER_BYTES, channel.size()));
        int read;
        do {
            read = channel.read(buffer, buffer.position());
        } while (read > 0 && buffer.hasRemaining());
        byte[] bytes = buffer.array();
        int length = buffer.position();
        if (length == 0) {
            throw new MalformedRowException(0, "file is empty; expected header '" + EXPECTED_HEADER + "'", "");
        }
        int newline = indexOf(bytes, length, (byte) '\n');
        int lineEnd = newline < 0 ? length : newline;
        long dataStart = newline < 0 ? length : newline + 1L;
        if (newline < 0 && length == MAX_HEADER_BYTES) {
            throw new MalformedRowException(0, "header line exceeds " + MAX_HEADER_BYTES + " bytes", "");
        }
        int textStart = startsWithBom(bytes, length) ? UTF8_BOM.length : 0;
        if (lineEnd > textStart && bytes[lineEnd - 1] == '\r') {
            lineEnd--;
        }
        String header = new String(bytes, textStart, lineEnd - textStart, StandardCharsets.UTF_8);
        if (!header.equals(EXPECTED_HEADER)) {
            throw new MalformedRowException(0, "unexpected header; expected '" + EXPECTED_HEADER + "'", header);
        }
        return dataStart;
    }

    private static int indexOf(byte[] bytes, int length, byte target) {
        for (int i = 0; i < length; i++) {
            if (bytes[i] == target) {
                return i;
            }
        }
        return -1;
    }

    private static boolean startsWithBom(byte[] bytes, int length) {
        return length >= UTF8_BOM.length
                && bytes[0] == UTF8_BOM[0] && bytes[1] == UTF8_BOM[1] && bytes[2] == UTF8_BOM[2];
    }
}
