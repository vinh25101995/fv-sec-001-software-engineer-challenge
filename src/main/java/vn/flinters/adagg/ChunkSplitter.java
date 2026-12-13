package vn.flinters.adagg;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;

/**
 * Splits a byte range of a file into roughly equal chunks whose boundaries fall just after a
 * newline, so every chunk contains only whole lines and can be parsed independently.
 */
final class ChunkSplitter {

    private static final int SCAN_BUFFER_SIZE = 8 * 1024;

    /** Half-open byte range [start, end) of the file. */
    record Chunk(long start, long end) {
    }

    private ChunkSplitter() {
    }

    static List<Chunk> split(FileChannel channel, long start, long end, int parts) throws IOException {
        if (parts < 1) {
            throw new IllegalArgumentException("parts must be >= 1, was " + parts);
        }
        List<Chunk> chunks = new ArrayList<>();
        long chunkStart = start;
        for (int i = 1; i < parts && chunkStart < end; i++) {
            long target = start + (end - start) * i / parts;
            long boundary = nextLineStart(channel, Math.max(target, chunkStart), end);
            if (boundary > chunkStart) {
                chunks.add(new Chunk(chunkStart, boundary));
                chunkStart = boundary;
            }
        }
        if (chunkStart < end) {
            chunks.add(new Chunk(chunkStart, end));
        }
        return chunks;
    }

    /** Returns the offset just after the first '\n' at or after {@code from}, or {@code end} if there is none. */
    private static long nextLineStart(FileChannel channel, long from, long end) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(SCAN_BUFFER_SIZE);
        long position = from;
        while (position < end) {
            buffer.clear().limit((int) Math.min(SCAN_BUFFER_SIZE, end - position));
            int read = channel.read(buffer, position);
            if (read < 0) {
                break;
            }
            for (int i = 0; i < read; i++) {
                if (buffer.get(i) == '\n') {
                    return position + i + 1;
                }
            }
            position += read;
        }
        return end;
    }
}
