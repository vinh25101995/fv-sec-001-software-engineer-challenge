package vn.flinters.adagg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/**
 * Guards the parser's single-thread throughput, which the functional tests cannot see: a change that
 * makes {@link RowParser} twice as slow still passes every one of them.
 *
 * <p>Opt-in, because timing depends on the machine: {@code mvn test -Dtest=PerformanceTest -Dperf=true}.
 * Each run starts a fresh JVM with the recommended options, so the measurement includes JIT warm-up
 * exactly as a real run does (a per-byte loop in a once-per-thread method shows up as a slow cold run).
 * The limit is {@code -Dperf.maxNanosPerRow}, default {@value #DEFAULT_MAX_NANOS_PER_ROW}: about 1.5x
 * the time measured on the development machine, so it catches a 2x slowdown there. Set it for other
 * machines from a run of the last good commit.
 */
@EnabledIfSystemProperty(named = "perf", matches = "true")
class PerformanceTest {

    private static final int ROWS = 5_000_000;
    private static final int RUNS = 3;
    private static final double DEFAULT_MAX_NANOS_PER_ROW = 170;
    private static final Pattern PROCESSED = Pattern.compile("Processed ([\\d,]+) rows for \\d+ campaigns in ([\\d.]+) s");

    @TempDir
    Path dir;

    @Test
    void singleThreadThroughputStaysWithinTheLimit() throws IOException, InterruptedException {
        double limit = Double.parseDouble(System.getProperty("perf.maxNanosPerRow", String.valueOf(DEFAULT_MAX_NANOS_PER_ROW)));
        Path input = generate(dir.resolve("perf.csv"));

        double best = Double.MAX_VALUE;
        List<String> runs = new ArrayList<>();
        for (int run = 0; run < RUNS; run++) {
            double nanosPerRow = runFreshJvm(input, dir.resolve("out" + run));
            runs.add(String.format(Locale.ROOT, "%.1f", nanosPerRow));
            best = Math.min(best, nanosPerRow);
        }

        System.out.printf(Locale.ROOT, "PerformanceTest: ns/row per run %s, best %.1f, limit %.1f%n", runs, best, limit);
        assertTrue(best <= limit, String.format(Locale.ROOT,
                "single-thread parsing took %.1f ns/row (runs %s), limit %.1f", best, runs, limit));
    }

    /** Rows shaped like the challenge data: 50 campaigns, dates in 2025, spend with two decimals. */
    private static Path generate(Path file) throws IOException {
        SplittableRandom random = new SplittableRandom(20250101);
        try (BufferedWriter out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            out.write(AdAggregator.EXPECTED_HEADER);
            out.write('\n');
            StringBuilder row = new StringBuilder(64);
            for (int i = 0; i < ROWS; i++) {
                row.setLength(0);
                row.append("CMP").append(String.format(Locale.ROOT, "%03d", 1 + random.nextInt(50))).append(",2025-0")
                        .append(1 + random.nextInt(6)).append('-').append(10 + random.nextInt(19)).append(',')
                        .append(random.nextInt(100, 50_000)).append(',')
                        .append(random.nextInt(0, 1_500)).append(',')
                        .append(random.nextInt(0, 2_000)).append('.').append(random.nextInt(10)).append(random.nextInt(10)).append(',')
                        .append(random.nextInt(0, 60)).append('\n');
                out.append(row);
            }
        }
        return file;
    }

    private static double runFreshJvm(Path input, Path output) throws IOException, InterruptedException {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        Process process = new ProcessBuilder(java.toString(), "-Xmx16m", "-XX:+UseSerialGC",
                "-cp", System.getProperty("java.class.path"), Main.class.getName(),
                "--input", input.toString(), "--output", output.toString(), "--threads", "1")
                .redirectErrorStream(true)
                .start();
        String console = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), console);

        Matcher matcher = PROCESSED.matcher(console);
        assertTrue(matcher.find(), console);
        assertEquals(ROWS, Long.parseLong(matcher.group(1).replace(",", "")), console);
        return Double.parseDouble(matcher.group(2)) * 1e9 / ROWS;
    }
}
