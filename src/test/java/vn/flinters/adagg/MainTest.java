package vn.flinters.adagg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MainTest {

    @TempDir
    Path dir;

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();
    private InputStream stdin = InputStream.nullInputStream();

    @Test
    void writesBothReportsForReadmeExample() throws IOException {
        Path input = TestData.writeCsv(dir, TestData.README_EXAMPLE);
        Path output = dir.resolve("nested/results");

        assertEquals(Main.EXIT_OK, run("--input", input.toString(), "--output", output.toString(), "--threads", "2"));

        assertEquals("""
                campaign_id,total_impressions,total_clicks,total_spend,total_conversions,CTR,CPA
                CMP001,26000,640,93.70,27,0.0246,3.47
                CMP002,16500,270,59.00,9,0.0164,6.56
                CMP003,5000,60,15.00,3,0.0120,5.00
                """, Files.readString(output.resolve(OutputReport.TOP_CTR.fileName())));
        assertEquals("""
                campaign_id,total_impressions,total_clicks,total_spend,total_conversions,CTR,CPA
                CMP001,26000,640,93.70,27,0.0246,3.47
                CMP003,5000,60,15.00,3,0.0120,5.00
                CMP002,16500,270,59.00,9,0.0164,6.56
                """, Files.readString(output.resolve(OutputReport.TOP_CPA.fileName())));
        assertTrue(out.toString(StandardCharsets.UTF_8).contains("Processed 5 rows for 3 campaigns"));
    }

    @Test
    void missingInputFileIsUsageError() {
        int code = run("--input", dir.resolve("missing.csv").toString(), "--output", dir.toString());

        assertEquals(Main.EXIT_USAGE, code);
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("input file not found"));
    }

    @Test
    void badArgumentsAreUsageError() {
        assertEquals(Main.EXIT_USAGE, run("--input"));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains(CliOptions.USAGE));
    }

    @Test
    void malformedRowStopsWithoutWritingOutput() throws IOException {
        Path input = TestData.writeCsv(dir, TestData.HEADER + "\nCMP001,2025-01-01,1,1,1,1\nCMP002,2025-01-01,x,1,1,1\n");
        Path output = dir.resolve("results");

        int code = run("--input", input.toString(), "--output", output.toString());

        assertEquals(Main.EXIT_INVALID_DATA, code);
        String error = err.toString(StandardCharsets.UTF_8);
        assertTrue(error.contains("byte offset 80"), error);
        assertTrue(error.contains("impressions must be a non-negative integer"), error);
        assertFalse(Files.exists(output.resolve(OutputReport.TOP_CTR.fileName())));
        assertFalse(Files.exists(output.resolve(OutputReport.TOP_CPA.fileName())));
    }

    @Test
    void overflowWhenMergingChunksStopsWithoutWritingOutput() throws IOException {
        // With 2 threads the rows split 7 + 5: each chunk's total fits in a long, the sum (1.2e19) does not.
        String rows = "CMP001,2025-01-01,999999999999999999,1,1.00,1\n".repeat(12);
        Path input = TestData.writeCsv(dir, TestData.HEADER + "\n" + rows);
        Path output = dir.resolve("results");

        int code = run("--input", input.toString(), "--output", output.toString(), "--threads", "2");

        assertEquals(Main.EXIT_INVALID_DATA, code);
        String error = err.toString(StandardCharsets.UTF_8);
        assertTrue(error.contains("campaign totals overflow a 64-bit integer"), error);
        assertFalse(Files.exists(output.resolve(OutputReport.TOP_CTR.fileName())));
        assertFalse(Files.exists(output.resolve(OutputReport.TOP_CPA.fileName())));
    }

    @Test
    void outputPathThatIsAFileIsIoError() throws IOException {
        Path input = TestData.writeCsv(dir, TestData.README_EXAMPLE);
        Path blocker = Files.writeString(dir.resolve("blocker"), "not a directory");

        assertEquals(Main.EXIT_IO_ERROR, run("--input", input.toString(), "--output", blocker.toString()));
    }

    @Test
    void readsStandardInputWhenInputIsDash() throws IOException {
        stdin = new ByteArrayInputStream(TestData.README_EXAMPLE.getBytes(StandardCharsets.UTF_8));
        Path output = dir.resolve("results");

        assertEquals(Main.EXIT_OK, run("--input", "-", "--output", output.toString(), "--threads", "8"));

        assertTrue(Files.readString(output.resolve(OutputReport.TOP_CPA.fileName())).contains("CMP003,5000,60,15.00,3,0.0120,5.00"));
        assertTrue(out.toString(StandardCharsets.UTF_8).contains("Processed 5 rows for 3 campaigns"));
        assertTrue(out.toString(StandardCharsets.UTF_8).contains("(threads: 1)"));
    }

    @Test
    void readErrorOnStandardInputIsIoError() {
        stdin = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("pipe broken");
            }
        };

        assertEquals(Main.EXIT_IO_ERROR, run("--input", "-", "--output", dir.toString()));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("pipe broken"));
    }

    @Test
    void unexpectedFailureIsInternalErrorNotUsageError() {
        stdin = new InputStream() {
            @Override
            public int read() {
                throw new IllegalStateException("simulated bug");
            }
        };
        Path output = dir.resolve("results");

        int code = run("--input", "-", "--output", output.toString());

        assertEquals(Main.EXIT_INTERNAL_ERROR, code);
        String error = err.toString(StandardCharsets.UTF_8);
        assertTrue(error.contains("internal failure: java.lang.IllegalStateException: simulated bug"), error);
        assertTrue(error.contains("No output was written."), error);
        assertFalse(Files.exists(output));
    }

    @Test
    void outOfMemoryIsInternalError() {
        stdin = new InputStream() {
            @Override
            public int read() {
                throw new OutOfMemoryError("simulated");
            }
        };

        assertEquals(Main.EXIT_INTERNAL_ERROR, run("--input", "-", "--output", dir.toString()));
    }

    private int run(String... args) {
        return Main.run(args, stdin, new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
    }
}
