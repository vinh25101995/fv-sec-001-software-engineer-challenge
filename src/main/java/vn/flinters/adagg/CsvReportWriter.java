package vn.flinters.adagg;

import java.io.BufferedWriter;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Writes ranked campaigns as CSV. Spend and CPA use 2 decimals, CTR 4 decimals, rounded HALF_UP;
 * an undefined CPA or CTR is written as an empty cell.
 */
public final class CsvReportWriter {

    public static final String HEADER =
            "campaign_id,total_impressions,total_clicks,total_spend,total_conversions,CTR,CPA";

    static final int MONEY_SCALE = 2;
    static final int CTR_SCALE = 4;

    private static final int MAX_TEMPORARY_ATTEMPTS = 100;

    private CsvReportWriter() {
    }

    /** One output file and the campaigns to put in it. */
    public record Report(Path target, List<CampaignTotals> campaigns) {
    }

    /**
     * Writes every report to a temporary file next to its target, then renames each into place only
     * after all writes succeeded. A failure while writing therefore leaves every existing target
     * untouched, and temporary files are removed.
     */
    public static void writeAll(List<Report> reports) throws IOException {
        List<Path> temporaries = new ArrayList<>(reports.size());
        try {
            for (Report report : reports) {
                Path temporary = createTemporaryNextTo(report.target());
                temporaries.add(temporary);
                write(temporary, report.campaigns());
            }
            for (int i = 0; i < reports.size(); i++) {
                Files.move(temporaries.get(i), reports.get(i).target(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            for (Path temporary : temporaries) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException cleanupFailure) {
                    e.addSuppressed(cleanupFailure);
                }
            }
            throw e;
        }
    }

    /**
     * Creates an empty, uniquely named file in the target's directory. Unlike
     * {@link Files#createTempFile}, which always makes files readable by the owner only (0600 on
     * macOS and Linux) and so would hand that mode to the renamed report, the file gets the default
     * permissions for new files (0666 minus the umask, usually 0644), like any other output. Creation
     * fails if the name exists, even as a symbolic link, so a random name that is taken is just retried.
     */
    private static Path createTemporaryNextTo(Path target) throws IOException {
        Path directory = target.toAbsolutePath().getParent();
        String prefix = target.getFileName() + ".";
        for (int attempt = 1; ; attempt++) {
            Path candidate = directory.resolve(
                    prefix + Long.toUnsignedString(ThreadLocalRandom.current().nextLong(), 36) + ".tmp");
            try {
                return Files.createFile(candidate);
            } catch (FileAlreadyExistsException e) {
                if (attempt == MAX_TEMPORARY_ATTEMPTS) {
                    throw e;
                }
            }
        }
    }

    public static void write(Path file, List<CampaignTotals> campaigns) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            writer.write(HEADER);
            writer.write('\n');
            for (CampaignTotals campaign : campaigns) {
                writer.write(formatRow(campaign));
                writer.write('\n');
            }
        }
    }

    static String formatRow(CampaignTotals campaign) {
        return String.join(",",
                campaign.campaignId(),
                Long.toString(campaign.impressions()),
                Long.toString(campaign.clicks()),
                campaign.spend().setScale(MONEY_SCALE, RoundingMode.HALF_UP).toPlainString(),
                Long.toString(campaign.conversions()),
                campaign.ctr(CTR_SCALE).map(BigDecimal::toPlainString).orElse(""),
                campaign.cpa(MONEY_SCALE).map(BigDecimal::toPlainString).orElse(""));
    }
}
