package vn.flinters.adagg;

import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * Reads one newline-aligned chunk of the CSV through a single reusable buffer and hands each
 * complete line to a {@link RowParser}. Lines that span a buffer refill are carried to the front.
 */
final class ChunkAggregator implements Callable<ChunkAggregator.ChunkResult> {

    /**
     * 128 KiB: large enough to amortize read calls, small enough to stay below G1's humongous-object
     * threshold and to keep the per-thread NIO temporary direct buffer small.
     */
    static final int DEFAULT_BUFFER_SIZE = 128 * 1024;

    record ChunkResult(Map<String, CampaignStats> stats, long rowCount) {
    }

    private final FileChannel channel;
    private final ChunkSplitter.Chunk chunk;
    private final int bufferSize;

    ChunkAggregator(FileChannel channel, ChunkSplitter.Chunk chunk, int bufferSize) {
        this.channel = channel;
        this.chunk = chunk;
        this.bufferSize = bufferSize;
    }

    @Override
    public ChunkResult call() throws IOException {
        RowParser parser = new RowParser();
        ByteBuffer buffer = ByteBuffer.allocate(bufferSize);
        byte[] bytes = buffer.array();
        long readPosition = chunk.start();
        long bufferOffset = chunk.start();
        int carried = 0;
        while (true) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Aggregation cancelled");
            }
            int toRead = (int) Math.min(bytes.length - carried, chunk.end() - readPosition);
            buffer.clear().position(carried).limit(carried + toRead);
            while (buffer.hasRemaining()) {
                int read = channel.read(buffer, readPosition);
                if (read < 0) {
                    throw new EOFException("File shrank while reading at offset " + readPosition);
                }
                readPosition += read;
            }
            int filled = carried + toRead;
            int lineStart = 0;
            int nextLine;
            while ((nextLine = parser.parseRow(bytes, lineStart, filled, bufferOffset + lineStart)) != RowParser.INCOMPLETE) {
                lineStart = nextLine;
            }
            if (readPosition == chunk.end()) {
                if (lineStart < filled) {
                    parser.parseLastRow(bytes, lineStart, filled, bufferOffset + lineStart);
                }
                return new ChunkResult(parser.totals(), parser.rowCount());
            }
            carried = filled - lineStart;
            if (carried == bytes.length) {
                throw RowParser.malformed(bytes, 0, carried, bufferOffset, "line longer than " + bytes.length + " bytes");
            }
            System.arraycopy(bytes, lineStart, bytes, 0, carried);
            bufferOffset += lineStart;
        }
    }
}
