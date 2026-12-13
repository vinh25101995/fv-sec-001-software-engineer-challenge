package vn.flinters.adagg;

import java.io.IOException;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * CLI entry point: aggregates the input CSV and writes top10_ctr.csv and top10_cpa.csv.
 */
public final class Main {

    static final int EXIT_OK = 0;
    static final int EXIT_USAGE = 1;
    static final int EXIT_IO_ERROR = 2;
    static final int EXIT_INVALID_DATA = 3;

    static final String CTR_FILE = "top10_ctr.csv";
    static final String CPA_FILE = "top10_cpa.csv";
    static final int TOP_N = 10;

    private Main() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        CliOptions options;
        try {
            options = CliOptions.parse(args);
        } catch (IllegalArgumentException e) {
            err.println("Error: " + e.getMessage());
            err.println(CliOptions.USAGE);
            return EXIT_USAGE;
        }
        if (!Files.isRegularFile(options.input()) || !Files.isReadable(options.input())) {
            err.println("Error: input file not found or not readable: " + options.input());
            return EXIT_USAGE;
        }

        long startNanos = System.nanoTime();
        try {
            AggregationResult result = new AdAggregator(options.threads()).aggregate(options.input());
            List<CampaignTotals> topCtr = Rankings.topByCtr(result.campaigns(), TOP_N);
            List<CampaignTotals> topCpa = Rankings.topByCpa(result.campaigns(), TOP_N);

            Files.createDirectories(options.outputDir());
            Path ctrFile = options.outputDir().resolve(CTR_FILE);
            Path cpaFile = options.outputDir().resolve(CPA_FILE);
            CsvReportWriter.writeAll(List.of(
                    new CsvReportWriter.Report(ctrFile, topCtr),
                    new CsvReportWriter.Report(cpaFile, topCpa)));

            double seconds = (System.nanoTime() - startNanos) / 1e9;
            out.printf(Locale.ROOT, "Processed %,d rows for %d campaigns in %.2f s (threads: %d)%n",
                    result.rowCount(), result.campaigns().size(), seconds, options.threads());
            out.println("Wrote " + ctrFile);
            out.println("Wrote " + cpaFile);
            out.printf(Locale.ROOT, "Peak JVM heap used: %.1f MB%n", peakHeapBytes() / (1024.0 * 1024.0));
            return EXIT_OK;
        } catch (MalformedRowException e) {
            err.println("Error: " + e.getMessage());
            err.println("No output was written.");
            return EXIT_INVALID_DATA;
        } catch (ArithmeticException e) {
            err.println("Error: campaign totals overflow a 64-bit integer. No output was written.");
            return EXIT_INVALID_DATA;
        } catch (IOException e) {
            err.println("Error: I/O failure: " + e);
            return EXIT_IO_ERROR;
        }
    }

    /** Sum of the peak usage of every heap memory pool (an upper bound on the true peak). */
    private static long peakHeapBytes() {
        long total = 0;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP && pool.getPeakUsage() != null) {
                total += pool.getPeakUsage().getUsed();
            }
        }
        return total;
    }
}
