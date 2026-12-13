package vn.flinters.adagg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
        Map<String, CampaignStats> map = table.toMap();
        assertEquals(200, map.size());
        assertSame(inserted.get(123), map.get("CMP123"));
    }

    @Test
    void toMapDecodesUtf8Keys() {
        CampaignTable table = new CampaignTable();
        byte[] key = bytes("CMPé01");

        CampaignStats stats = table.insert(key, 0, key.length, 9);

        assertEquals(Map.of("CMPé01", stats), table.toMap());
    }
}
