package vn.flinters.adagg;

import java.nio.file.Path;

/**
 * Parsed command-line options.
 *
 * @param input     CSV file to aggregate (plain or gzip-compressed), or {@code -} for standard input
 * @param outputDir directory receiving the reports
 * @param threads   number of worker threads, 1 to {@link AdAggregator#MAX_THREADS}
 */
record CliOptions(Path input, Path outputDir, int threads) {

    static final String STDIN = "-";

    static final String USAGE =
            "Usage: java -jar ad-aggregator.jar --input <file.csv | file.csv.gz | -> --output <dir> [--threads <n>]";

    /** Whether the input is standard input ({@code --input -}), which is read sequentially. */
    boolean inputIsStdin() {
        return input.toString().equals(STDIN);
    }

    static CliOptions parse(String[] args) {
        Path input = null;
        Path output = null;
        int threads = Math.min(Runtime.getRuntime().availableProcessors(), AdAggregator.MAX_THREADS);
        for (int i = 0; i < args.length; i++) {
            String option = args[i];
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("Missing value for " + option);
            }
            String value = args[++i];
            switch (option) {
                case "--input" -> input = Path.of(value);
                case "--output" -> output = Path.of(value);
                case "--threads" -> threads = parseThreads(value);
                default -> throw new IllegalArgumentException("Unknown option: " + option);
            }
        }
        if (input == null) {
            throw new IllegalArgumentException("Missing required option --input");
        }
        if (output == null) {
            throw new IllegalArgumentException("Missing required option --output");
        }
        return new CliOptions(input, output, threads);
    }

    private static int parseThreads(String value) {
        try {
            int threads = Integer.parseInt(value);
            if (threads < 1 || threads > AdAggregator.MAX_THREADS) {
                throw new IllegalArgumentException(
                        "--threads must be between 1 and " + AdAggregator.MAX_THREADS + ", was " + value);
            }
            return threads;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("--threads must be an integer, was " + value);
        }
    }
}
