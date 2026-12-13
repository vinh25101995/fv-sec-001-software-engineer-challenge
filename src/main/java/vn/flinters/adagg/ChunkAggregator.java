package vn.flinters.adagg;

import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.ReadableByteChannel;
import java.util.concurrent.Callable;

/**
 * Reads one part of the input sequentially through a single reusable buffer and hands each line to a
 * {@link RowParser}. Lines that span a buffer refill are carried to the front. The part is either a
 * byte range of a file (a newline-aligned chunk read through the worker's own channel) or a whole
 * stream read to its end, such as standard input or a decompressed gzip file.
 */
final class ChunkAggregator implements Callable<Long> {

    /**
     * 128 KiB: large enough to amortize read calls, small enough to stay below G1's humongous-object
     * threshold and to keep the per-thread NIO temporary direct buffer small.
     */
    static final int DEFAULT_BUFFER_SIZE = 128 * 1024;

    /** Length that means "read until the channel ends". */
    static final long TO_END = -1;

    private final ReadableByteChannel channel;
    private final long startOffset;
    private final long length;
    private final SharedCampaignTable target;
    private final int bufferSize;
    private final int localCampaignLimit;

    /**
     * @param channel            source positioned at the first byte to read
     * @param startOffset        input offset of that byte, for error messages
     * @param length             bytes to read, or {@link #TO_END}
     * @param target             table that receives the totals
     * @param localCampaignLimit campaigns the parser holds before draining them into {@code target}
     */
    ChunkAggregator(ReadableByteChannel channel, long startOffset, long length, SharedCampaignTable target,
                    int bufferSize, int localCampaignLimit) {
        this.channel = channel;
        this.startOffset = startOffset;
        this.length = length;
        this.target = target;
        this.bufferSize = bufferSize;
        this.localCampaignLimit = localCampaignLimit;
    }

    /** Aggregates the part and returns the number of data rows in it. */
    @Override
    public Long call() throws IOException {
        RowParser parser = new RowParser(target, localCampaignLimit);
        ByteBuffer buffer = ByteBuffer.allocate(bufferSize);
        byte[] bytes = buffer.array();
        boolean bounded = length != TO_END;
        long remaining = length;
        long bufferOffset = startOffset;
        int carried = 0;
        while (true) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Aggregation cancelled");
            }
            buffer.clear().position(carried);
            if (bounded) {
                buffer.limit((int) Math.min(bytes.length, carried + remaining));
            }
            boolean end = false;
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) {
                    if (bounded) {
                        throw new EOFException("File shrank while reading at offset " + (bufferOffset + buffer.position()));
                    }
                    end = true;
                    break;
                }
            }
            int filled = buffer.position();
            if (bounded) {
                remaining -= filled - carried;
                end = remaining == 0;
            }
            int lineStart = 0;
            while (lineStart < filled) {
                int next = parser.parseRow(bytes, lineStart, filled, bufferOffset + lineStart, end);
                if (next == RowParser.INCOMPLETE) {
                    break;
                }
                lineStart = next;
            }
            if (end) {
                parser.finish();
                return parser.rowCount();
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
