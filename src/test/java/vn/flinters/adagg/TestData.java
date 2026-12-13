package vn.flinters.adagg;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class TestData {

    static final String HEADER = AdAggregator.EXPECTED_HEADER;

    /** The example rows from the challenge README. */
    static final String README_EXAMPLE = HEADER + "\n"
            + "CMP001,2025-01-01,12000,300,45.50,12\n"
            + "CMP002,2025-01-01,8000,120,28.00,4\n"
            + "CMP001,2025-01-02,14000,340,48.20,15\n"
            + "CMP003,2025-01-01,5000,60,15.00,3\n"
            + "CMP002,2025-01-02,8500,150,31.00,5\n";

    private TestData() {
    }

    /** A comparable view of an aggregation: every campaign sorted by id, plus the row count. */
    record Snapshot(List<CampaignTotals> campaigns, long rowCount) {
    }

    static Snapshot snapshot(AggregationResult result) {
        return new Snapshot(sorted(result.campaigns()), result.rowCount());
    }

    static List<CampaignTotals> sorted(AggregationResult result) {
        return sorted(result.campaigns());
    }

    static List<CampaignTotals> sorted(Iterable<CampaignTotals> campaigns) {
        List<CampaignTotals> list = new ArrayList<>();
        campaigns.forEach(list::add);
        list.sort(Comparator.comparing(CampaignTotals::campaignId));
        return list;
    }

    static Path writeCsv(Path dir, String content) throws IOException {
        Path file = dir.resolve("input.csv");
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    static CampaignTotals totals(String id, long impressions, long clicks, long spendMicros, long conversions) {
        return new CampaignTotals(id, impressions, clicks, spendMicros, conversions);
    }
}
