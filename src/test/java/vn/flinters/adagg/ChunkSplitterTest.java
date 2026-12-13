package vn.flinters.adagg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChunkSplitterTest {

    @TempDir
    Path dir;

    @Test
    void chunksAreContiguousAndStartAfterNewlines() throws IOException {
        String content = "a,1\nbb,22\nccc,333\ndddd,4444\neeeee,55555\nf\n";
        byte[] bytes = content.getBytes(StandardCharsets.US_ASCII);
        Path file = dir.resolve("data.txt");
        Files.write(file, bytes);

        for (int parts = 1; parts <= 12; parts++) {
            List<ChunkSplitter.Chunk> chunks;
            try (FileChannel channel = FileChannel.open(file)) {
                chunks = ChunkSplitter.split(channel, 0, bytes.length, parts);
            }
            assertEquals(0, chunks.getFirst().start());
            assertEquals(bytes.length, chunks.getLast().end());
            for (int i = 1; i < chunks.size(); i++) {
                long start = chunks.get(i).start();
                assertEquals(chunks.get(i - 1).end(), start);
                assertEquals('\n', bytes[(int) start - 1], "chunk must begin right after a newline");
            }
            assertTrue(chunks.size() <= parts);
        }
    }

    @Test
    void findsTheBoundaryAfterALineLongerThanTheScanBuffer() throws IOException {
        // The middle of the range falls inside a 20,000-byte line, more than two 8 KiB scan reads long.
        String content = "a\n" + "x".repeat(20_000) + "\nb\n";
        Path file = write(content);

        try (FileChannel channel = FileChannel.open(file)) {
            assertEquals(List.of(new ChunkSplitter.Chunk(0, 20_003), new ChunkSplitter.Chunk(20_003, content.length())),
                    ChunkSplitter.split(channel, 0, content.length(), 2));
        }
    }

    @Test
    void keepsOneChunkWhenNoNewlineFollowsTheSplitPoint() throws IOException {
        String content = "a\n" + "x".repeat(20_000);
        Path file = write(content);

        try (FileChannel channel = FileChannel.open(file)) {
            assertEquals(List.of(new ChunkSplitter.Chunk(0, content.length())),
                    ChunkSplitter.split(channel, 0, content.length(), 2));
        }
    }

    @Test
    void stopsScanningAtTheEndOfTheFileWhenTheRangeIsLonger() throws IOException {
        // The file is shorter than the range (it shrank): the scan must end instead of looping forever.
        Path file = write("a\nbbbb");

        try (FileChannel channel = FileChannel.open(file)) {
            assertEquals(List.of(new ChunkSplitter.Chunk(0, 1_000)), ChunkSplitter.split(channel, 0, 1_000, 2));
        }
    }

    @Test
    void rejectsNonPositivePartCount() throws IOException {
        Path file = write("a\n");

        try (FileChannel channel = FileChannel.open(file)) {
            assertThrows(IllegalArgumentException.class, () -> ChunkSplitter.split(channel, 0, 2, 0));
        }
    }

    private Path write(String content) throws IOException {
        return Files.writeString(dir.resolve("data.txt"), content, StandardCharsets.US_ASCII);
    }

    @Test
    void emptyRangeGivesNoChunks() throws IOException {
        Path file = dir.resolve("empty.txt");
        Files.write(file, new byte[0]);

        try (FileChannel channel = FileChannel.open(file)) {
            assertTrue(ChunkSplitter.split(channel, 0, 0, 4).isEmpty());
        }
    }
}
