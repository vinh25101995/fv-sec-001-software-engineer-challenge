package vn.flinters.adagg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Test;

class CampaignTableTest {

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void returnsNullForUnknownKey() {
        assertNull(new CampaignTable().get(bytes("CMP001"), 0, 6, 42));
    }

    @Test
    void distinguishesKeysThatShareAHash() {
        CampaignTable table = new CampaignTable();
        byte[] source = bytes("AAA|BBB|AAAA|AAB");

        CampaignStats aaa = table.insert(source, 0, 3, 7);
        CampaignStats bbb = table.insert(source, 4, 7, 7);

        assertSame(aaa, table.get(source, 0, 3, 7));
        assertSame(bbb, table.get(source, 4, 7, 7));
        assertNull(table.get(source, 8, 12, 7), "longer key with the same prefix and hash");
        assertNull(table.get(source, 13, 16, 7), "same length and hash, last byte differs");
    }

    @Test
    void copiesTheKeySoTheReadBufferCanBeReused() {
        CampaignTable table = new CampaignTable();
        byte[] buffer = bytes("CMP001");

        CampaignStats stats = table.insert(buffer, 0, 6, 1);
        buffer[5] = '2';

        assertNull(table.get(buffer, 0, 6, 1));
        assertSame(stats, table.get(bytes("CMP001"), 0, 6, 1));
    }

    @Test
    void keepsEveryEntryAcrossGrowthEvenWithManyCollisions() {
        CampaignTable table = new CampaignTable();
        List<CampaignStats> inserted = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            byte[] key = bytes("CMP" + i);
            inserted.add(table.insert(key, 0, key.length, i % 5));
        }

        for (int i = 0; i < 200; i++) {
            byte[] key = bytes("CMP" + i);
            assertSame(inserted.get(i), table.get(key, 0, key.length, i % 5), "CMP" + i);
        }
        assertEquals(200, table.size());
        assertEquals(200, TestData.sorted(table.totals()).size());
    }

    @Test
    void totalsDecodeUtf8KeysAndCanBeIteratedTwice() {
        CampaignTable table = new CampaignTable();
        byte[] key = bytes("CMPé01");
        table.insert(key, 0, key.length, 9).add(10, 2, 3_000_000, 1);

        List<CampaignTotals> expected = List.of(new CampaignTotals("CMPé01", 10, 2, 3_000_000, 1));
        assertEquals(expected, TestData.sorted(table.totals()));
        assertEquals(expected, TestData.sorted(table.totals()));
    }

    @Test
    void emptyTableHasNoTotals() {
        Iterator<CampaignTotals> totals = new CampaignTable().totals().iterator();

        assertFalse(totals.hasNext());
        assertThrows(NoSuchElementException.class, totals::next);
    }

    @Test
    void mergeAddsToExistingEntriesAndAdoptsNewOnes() {
        CampaignTable table = new CampaignTable();
        table.insert(bytes("A"), 0, 1, 5).add(1, 1, 1, 1);
        CampaignStats incomingA = new CampaignStats();
        incomingA.add(10, 10, 10, 10);
        CampaignStats incomingB = new CampaignStats();
        incomingB.add(2, 2, 2, 2);
        byte[] b = bytes("B");

        table.merge(bytes("A"), 5, incomingA);
        table.merge(b, 5, incomingB);

        assertEquals(2, table.size());
        assertSame(incomingB, table.get(b, 0, 1, 5), "a new key takes over the stats without copying");
        assertEquals(List.of(new CampaignTotals("A", 11, 11, 11, 11), new CampaignTotals("B", 2, 2, 2, 2)),
                TestData.sorted(table.totals()));
    }

    @Test
    void mergeThrowsOnOverflow() {
        CampaignTable table = new CampaignTable();
        table.insert(bytes("A"), 0, 1, 5).add(Long.MAX_VALUE, 0, 0, 0);
        CampaignStats incoming = new CampaignStats();
        incoming.add(1, 0, 0, 0);

        assertThrows(ArithmeticException.class, () -> table.merge(bytes("A"), 5, incoming));
    }

    @Test
    void forEachEntryVisitsEveryEntryWithItsHash() {
        CampaignTable table = new CampaignTable();
        for (int i = 0; i < 100; i++) {
            byte[] key = bytes("K" + i);
            table.insert(key, 0, key.length, i * 31);
        }
        Map<String, Integer> visited = new HashMap<>();

        table.forEachEntry((key, hash, stats) -> visited.put(new String(key, StandardCharsets.UTF_8), hash));

        assertEquals(100, visited.size());
        assertEquals(31 * 42, visited.get("K42"));
    }

    @Test
    void clearEmptiesTheTableAndKeepsItUsable() {
        CampaignTable table = new CampaignTable();
        for (int i = 0; i < 100; i++) {
            byte[] key = bytes("K" + i);
            table.insert(key, 0, key.length, i);
        }

        table.clear();

        assertEquals(0, table.size());
        assertFalse(table.totals().iterator().hasNext());
        assertNull(table.get(bytes("K1"), 0, 2, 1));
        table.insert(bytes("K1"), 0, 2, 1);
        assertEquals(1, table.size());
    }
}
