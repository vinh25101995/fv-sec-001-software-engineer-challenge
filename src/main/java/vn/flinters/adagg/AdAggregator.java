package vn.flinters.adagg;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.GZIPInputStream;

/**
 * Aggregates per-campaign totals from a CSV file or stream.
 *
 * <p>A plain file is split into newline-aligned chunks that are parsed in parallel, each worker
 * through its own {@link FileChannel}. A gzip-compressed file (recognized by its magic bytes) or an
 * {@link InputStream} such as standard input cannot be split, so it is parsed sequentially by the
 * calling thread.
 */
public final class AdAggregator {

    public static final String EXPECTED_HEADER = Column.HEADER;

    /**
     * Upper bound on worker threads. Each one holds a read buffer on the heap plus an equally sized NIO
     * temporary direct buffer; 64 x 128 KiB still fits comfortably in the recommended -Xmx16m.
     */
    public static final int MAX_THREADS = 64;

    /**
     * Distinct campaigns a worker pre-aggregates before draining them into the shared table. Real
     * data has 50 campaigns, so workers never drain early; with millions of campaigns each worker
     * holds at most this many (well under 1 MB) instead of its own copy of all of them.
     */
    static final int DEFAULT_LOCAL_CAMPAIGN_LIMIT = 4096;

    private static final int MAX_HEADER_BYTES = 4096;
    private static final byte[] UTF8_BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
    private static final int GZIP_BUFFER_SIZE = 64 * 1024;

    private final int threads;
    private final int bufferSize;
    private final int localCampaignLimit;

    public AdAggregator(int threads) {
        this(threads, ChunkAggregator.DEFAULT_BUFFER_SIZE, DEFAULT_LOCAL_CAMPAIGN_LIMIT);
    }

    AdAggregator(int threads, int bufferSize) {
        this(threads, bufferSize, DEFAULT_LOCAL_CAMPAIGN_LIMIT);
    }

    AdAggregator(int threads, int bufferSize, int localCampaignLimit) {
        if (threads < 1 || threads > MAX_THREADS) {
            throw new IllegalArgumentException("threads must be between 1 and " + MAX_THREADS + ", was " + threads);
        }
        if (localCampaignLimit < 1) {
            throw new IllegalArgumentException("localCampaignLimit must be >= 1, was " + localCampaignLimit);
        }
        this.threads = threads;
        this.bufferSize = bufferSize;
        this.localCampaignLimit = localCampaignLimit;
    }

    /**
     * Aggregates a CSV file, in parallel unless it is gzip-compressed.
     *
     * @throws MalformedRowException for the first malformed row in file order, whatever the thread timing
     * @throws ArithmeticException   if a campaign total overflows only when the per-thread totals are merged
     */
    public AggregationResult aggregate(Path input) throws IOException {
        if (isGzip(input)) {
            try (InputStream in = new GZIPInputStream(Files.newInputStream(input), GZIP_BUFFER_SIZE)) {
                return aggregate(in);
            }
        }
        List<ChunkSplitter.Chunk> chunks;
        try (FileChannel channel = FileChannel.open(input, StandardOpenOption.READ)) {
            long dataStart = readHeader(channel);
            chunks = ChunkSplitter.split(channel, dataStart, channel.size(), threads);
        }
        SharedCampaignTable totals = new SharedCampaignTable();
        long rows = chunks.isEmpty() ? 0 : aggregateChunks(input, chunks, totals);
        return result(totals, rows, Math.max(1, chunks.size()));
    }

    /**
     * Aggregates CSV read sequentially from a stream, in the calling thread. The stream is not closed.
     * Byte offsets in error messages count from the start of the stream.
     */
    public AggregationResult aggregate(InputStream input) throws IOException {
        byte[] header = new byte[MAX_HEADER_BYTES];
        int length = 0;
        int b;
        while (length < header.length && (b = input.read()) >= 0) {
            header[length++] = (byte) b;
            if (b == '\n') {
                break;
            }
        }
        long dataStart = checkHeader(header, length);
        SharedCampaignTable totals = new SharedCampaignTable();
        long rows = new ChunkAggregator(Channels.newChannel(input), dataStart, ChunkAggregator.TO_END, totals,
                bufferSize, localCampaignLimit).call();
        return result(totals, rows, 1);
    }

    private static AggregationResult result(SharedCampaignTable totals, long rows, int workers) {
        if (totals.overflowed()) {
            throw new ArithmeticException("campaign totals overflow a 64-bit integer");
        }
        return new AggregationResult(totals, rows, workers);
    }

    private long aggregateChunks(Path input, List<ChunkSplitter.Chunk> chunks, SharedCampaignTable totals)
            throws IOException {
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(threads, chunks.size()));
        try {
            ExecutorCompletionService<ChunkOutcome> completion = new ExecutorCompletionService<>(pool);
            List<Future<ChunkOutcome>> futures = new ArrayList<>(chunks.size());
            for (int i = 0; i < chunks.size(); i++) {
                int index = i;
                ChunkSplitter.Chunk chunk = chunks.get(i);
                futures.add(completion.submit(() -> aggregateChunk(index, input, chunk, totals)));
            }
            return collect(completion, futures);
        } finally {
            pool.shutdownNow();
        }
    }

    /** Result of one chunk: its row count, or the failure that stopped it. */
    private record ChunkOutcome(int index, long rows, Throwable failure) {
    }

    private ChunkOutcome aggregateChunk(int index, Path input, ChunkSplitter.Chunk chunk, SharedCampaignTable totals) {
        // Each worker opens its own channel: interrupting a thread closes the channel it is reading,
        // so cancelling one worker must not close a channel that another worker still needs.
        try (FileChannel channel = FileChannel.open(input, StandardOpenOption.READ)) {
            channel.position(chunk.start());
            long rows = new ChunkAggregator(channel, chunk.start(), chunk.end() - chunk.start(), totals,
                    bufferSize, localCampaignLimit).call();
            return new ChunkOutcome(index, rows, null);
        } catch (Throwable failure) {
            return new ChunkOutcome(index, 0, failure);
        }
    }

    /**
     * Waits until every chunk before the first failed one has finished, then reports that failure, so
     * the error is always the first one in file order. Chunks after a failure are cancelled at once:
     * none of them can hold an earlier error.
     */
    private static long collect(ExecutorCompletionService<ChunkOutcome> completion, List<Future<ChunkOutcome>> futures)
            throws IOException {
        int chunkCount = futures.size();
        boolean[] finished = new boolean[chunkCount];
        int firstFailed = chunkCount;
        Throwable failure = null;
        int awaited = chunkCount;
        long rows = 0;
        while (awaited > 0) {
            ChunkOutcome outcome;
            try {
                outcome = completion.take().get();
            } catch (CancellationException e) {
                continue;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Interrupted while aggregating");
            } catch (ExecutionException e) {
                throw new IllegalStateException("aggregation worker failed outside its own error handling", e.getCause());
            }
            int index = outcome.index();
            finished[index] = true;
            if (index >= firstFailed) {
                continue;
            }
            awaited--;
            if (outcome.failure() == null) {
                rows += outcome.rows();
                continue;
            }
            for (int later = index + 1; later < firstFailed; later++) {
                if (!finished[later]) {
                    awaited--;
                    futures.get(later).cancel(true);
                }
            }
            firstFailed = index;
            failure = outcome.failure();
        }
        if (failure != null) {
            throw rethrow(failure);
        }
        return rows;
    }

    private static RuntimeException rethrow(Throwable failure) throws IOException {
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure instanceof IOException io) {
            throw io;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        throw new IllegalStateException("Unexpected failure in aggregation worker", failure);
    }

    private static boolean isGzip(Path input) throws IOException {
        try (InputStream in = Files.newInputStream(input)) {
            return in.read() == 0x1F && in.read() == 0x8B;
        }
    }

    /** Validates the header line and returns the byte offset where data rows begin. */
    private static long readHeader(FileChannel channel) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(MAX_HEADER_BYTES, channel.size()));
        int read;
        do {
            read = channel.read(buffer, buffer.position());
        } while (read > 0 && buffer.hasRemaining());
        return checkHeader(buffer.array(), buffer.position());
    }

    /** Validates the header at the start of {@code bytes} and returns the offset just after it. */
    private static long checkHeader(byte[] bytes, int length) {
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
