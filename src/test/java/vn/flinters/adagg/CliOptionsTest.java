package vn.flinters.adagg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class CliOptionsTest {

    @Test
    void parsesAllOptions() {
        CliOptions options = CliOptions.parse(new String[] {"--input", "in.csv", "--output", "out", "--threads", "3"});

        assertEquals(new CliOptions(Path.of("in.csv"), Path.of("out"), 3), options);
    }

    @Test
    void dashMeansStandardInput() {
        assertTrue(CliOptions.parse(new String[] {"--input", "-", "--output", "out"}).inputIsStdin());
        assertFalse(CliOptions.parse(new String[] {"--input", "in.csv", "--output", "out"}).inputIsStdin());
    }

    @Test
    void defaultsThreadsToAvailableProcessors() {
        CliOptions options = CliOptions.parse(new String[] {"--output", "out", "--input", "in.csv"});

        assertEquals(Math.min(Runtime.getRuntime().availableProcessors(), AdAggregator.MAX_THREADS), options.threads());
    }

    @Test
    void acceptsThreadCountAtUpperBound() {
        CliOptions options = CliOptions.parse(new String[] {"--input", "a", "--output", "b", "--threads", "64"});

        assertEquals(AdAggregator.MAX_THREADS, options.threads());
    }

    @Test
    void rejectsThreadCountAboveUpperBound() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> CliOptions.parse(new String[] {"--input", "a", "--output", "b", "--threads", "2000000000"}));

        assertEquals("--threads must be between 1 and 64, was 2000000000", e.getMessage());
    }

    @Test
    void rejectsInvalidArguments() {
        assertThrows(IllegalArgumentException.class, () -> CliOptions.parse(new String[] {}));
        assertThrows(IllegalArgumentException.class, () -> CliOptions.parse(new String[] {"--input", "in.csv"}));
        assertThrows(IllegalArgumentException.class, () -> CliOptions.parse(new String[] {"--input"}));
        assertThrows(IllegalArgumentException.class,
                () -> CliOptions.parse(new String[] {"--input", "a", "--output", "b", "--bogus", "c"}));
        assertThrows(IllegalArgumentException.class,
                () -> CliOptions.parse(new String[] {"--input", "a", "--output", "b", "--threads", "0"}));
        assertThrows(IllegalArgumentException.class,
                () -> CliOptions.parse(new String[] {"--input", "a", "--output", "b", "--threads", "x"}));
    }
}
