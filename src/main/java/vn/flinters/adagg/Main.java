package vn.flinters.adagg;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * CLI entry point: aggregates the input CSV and writes the {@link OutputReport} files.
 */
public final class Main {

    static final int EXIT_OK = 0;
    static final int EXIT_USAGE = 1;
    static final int EXIT_IO_ERROR = 2;
    static final int EXIT_INVALID_DATA = 3;
    static final int EXIT_INTERNAL_ERROR = 4;

    private Main() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.in, System.out, System.err));
    }

    static int run(String[] args, InputStream stdin, PrintStream out, PrintStream err) {
        CliOptions options;
        try {
            options = CliOptions.parse(args);
        } catch (IllegalArgumentException e) {
            err.println("Error: " + e.getMessage());
            err.println(CliOptions.USAGE);
            return EXIT_USAGE;
        }
        if (!options.inputIsStdin() && (!Files.isRegularFile(options.input()) || !Files.isReadable(options.input()))) {
            err.println("Error: input file not found or not readable: " + options.input());
            return EXIT_USAGE;
        }

        long startNanos = System.nanoTime();
        try {
            AdAggregator aggregator = new AdAggregator(options.threads());
            AggregationResult result = options.inputIsStdin()
                    ? aggregator.aggregate(stdin)
                    : aggregator.aggregate(options.input());

            List<CsvReportWriter.Report> reports = new ArrayList<>();
            for (OutputReport report : OutputReport.values()) {
                reports.add(new CsvReportWriter.Report(
                        options.outputDir().resolve(report.fileName()), report.select(result.campaigns())));
            }
            Files.createDirectories(options.outputDir());
            CsvReportWriter.writeAll(reports);

            double seconds = (System.nanoTime() - startNanos) / 1e9;
            out.printf(Locale.ROOT, "Processed %,d rows for %d campaigns in %.2f s (threads: %d)%n",
                    result.rowCount(), result.campaignCount(), seconds, result.workers());
            for (CsvReportWriter.Report report : reports) {
                out.println("Wrote " + report.target());
            }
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
        } catch (RuntimeException | Error e) {
            // A bug or a resource limit such as OutOfMemoryError: not the user's arguments or data.
            err.println("Error: internal failure: " + e);
            e.printStackTrace(err);
            err.println("No output was written.");
            return EXIT_INTERNAL_ERROR;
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
