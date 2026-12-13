package vn.flinters.adagg;

import java.io.BufferedWriter;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes ranked campaigns as CSV. Spend and CPA use 2 decimals, CTR 4 decimals, rounded HALF_UP;
 * an undefined CPA or CTR is written as an empty cell.
 */
public final class CsvReportWriter {

    public static final String HEADER =
            "campaign_id,total_impressions,total_clicks,total_spend,total_conversions,CTR,CPA";

    static final int MONEY_SCALE = 2;
    static final int CTR_SCALE = 4;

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
                Path directory = report.target().toAbsolutePath().getParent();
                Path temporary = Files.createTempFile(directory, report.target().getFileName() + ".", ".tmp");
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
