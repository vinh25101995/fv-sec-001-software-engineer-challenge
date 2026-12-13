package vn.flinters.adagg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static vn.flinters.adagg.TestData.totals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CsvReportWriterTest {

    @Test
    void formatsWithFixedScales() {
        assertEquals("CMP042,125000,6250,12500.50,625,0.0500,20.00",
                CsvReportWriter.formatRow(totals("CMP042", 125_000, 6_250, 12_500_500_000L, 625)));
    }

    @Test
    void roundsHalfUp() {
        // spend 0.125 -> 0.13; CTR 1/8 = 0.125 -> 0.1250; CPA 0.125 / 1 -> 0.13
        assertEquals("X,8,1,0.13,1,0.1250,0.13", CsvReportWriter.formatRow(totals("X", 8, 1, 125_000, 1)));
        // CTR 3/16 = 0.1875 exactly; CTR 1/30000 = 0.0000333 -> 0.0000
        assertEquals("Y,16,3,0.00,0,0.1875,", CsvReportWriter.formatRow(totals("Y", 16, 3, 0, 0)));
        assertEquals("Z,30000,1,1.00,1,0.0000,1.00", CsvReportWriter.formatRow(totals("Z", 30_000, 1, 1_000_000, 1)));
    }

    @Test
    void writesEmptyCellsForUndefinedRatios() {
        assertEquals("X,0,0,0.00,0,,", CsvReportWriter.formatRow(totals("X", 0, 0, 0, 0)));
    }

    @Test
    void writeAllReplacesEveryTargetAndLeavesNoTemporaryFiles(@TempDir Path dir) throws IOException {
        Path first = Files.writeString(dir.resolve("first.csv"), "old first");
        Path second = dir.resolve("second.csv");

        CsvReportWriter.writeAll(List.of(
                new CsvReportWriter.Report(first, List.of(totals("A", 10, 1, 1_000_000, 1))),
                new CsvReportWriter.Report(second, List.of())));

        assertEquals(CsvReportWriter.HEADER + "\nA,10,1,1.00,1,0.1000,1.00\n", Files.readString(first));
        assertEquals(CsvReportWriter.HEADER + "\n", Files.readString(second));
        assertEquals(Set.of("first.csv", "second.csv"), fileNames(dir));
    }

    /**
     * On macOS and Linux the reports must get the same permissions as any new file (0666 minus the
     * umask), not the owner-only 0600 that Files.createTempFile would pass on through the rename.
     */
    @Test
    void reportsGetTheDefaultPermissionsForNewFiles(@TempDir Path dir) throws IOException {
        assumeTrue(dir.getFileSystem().supportedFileAttributeViews().contains("posix"), "POSIX file system only");
        Set<PosixFilePermission> expected = Files.getPosixFilePermissions(Files.createFile(dir.resolve("reference")));
        Path report = dir.resolve("report.csv");

        CsvReportWriter.writeAll(List.of(new CsvReportWriter.Report(report, List.of())));

        assertEquals(PosixFilePermissions.toString(expected), PosixFilePermissions.toString(Files.getPosixFilePermissions(report)));
    }

    @Test
    void writeAllLeavesExistingTargetsUntouchedWhenAWriteFails(@TempDir Path dir) throws IOException {
        Path first = Files.writeString(dir.resolve("first.csv"), "old first");
        Path unwritable = dir.resolve("missing-directory").resolve("second.csv");

        assertThrows(IOException.class, () -> CsvReportWriter.writeAll(List.of(
                new CsvReportWriter.Report(first, List.of(totals("A", 10, 1, 1_000_000, 1))),
                new CsvReportWriter.Report(unwritable, List.of()))));

        assertEquals("old first", Files.readString(first));
        assertEquals(Set.of("first.csv"), fileNames(dir));
    }

    @Test
    void writeAllRemovesTemporaryFilesWhenAMoveFails(@TempDir Path dir) throws IOException {
        Path blockedTarget = Files.createDirectories(dir.resolve("second.csv"));
        Files.writeString(blockedTarget.resolve("keep.txt"), "makes the directory non-empty");

        assertThrows(IOException.class, () -> CsvReportWriter.writeAll(List.of(
                new CsvReportWriter.Report(dir.resolve("first.csv"), List.of()),
                new CsvReportWriter.Report(blockedTarget, List.of()))));

        assertTrue(fileNames(dir).stream().noneMatch(name -> name.endsWith(".tmp")), fileNames(dir).toString());
    }

    private static Set<String> fileNames(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(path -> path.getFileName().toString()).collect(Collectors.toSet());
        }
    }

    @Test
    void writesHeaderAndRows(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("out.csv");

        CsvReportWriter.write(file, List.of(totals("A", 10, 1, 2_500_000, 2)));

        assertEquals(CsvReportWriter.HEADER + "\nA,10,1,2.50,2,0.1000,1.25\n", Files.readString(file));
    }
}
