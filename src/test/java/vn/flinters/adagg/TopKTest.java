package vn.flinters.adagg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class TopKTest {

    @Test
    void emptyInputGivesEmptyResult() {
        assertTrue(new TopK<Integer>(10, Comparator.naturalOrder()).toSortedList().isEmpty());
    }

    @Test
    void returnsAllElementsSortedWhenFewerThanK() {
        TopK<Integer> top = new TopK<>(10, Comparator.naturalOrder());
        List.of(5, 1, 3).forEach(top::offer);

        assertEquals(List.of(1, 3, 5), top.toSortedList());
    }

    @Test
    void returnsAllElementsSortedWhenExactlyK() {
        TopK<Integer> top = new TopK<>(3, Comparator.reverseOrder());
        List.of(5, 1, 3).forEach(top::offer);

        assertEquals(List.of(5, 3, 1), top.toSortedList());
    }

    @Test
    void keepsDuplicates() {
        TopK<Integer> top = new TopK<>(3, Comparator.naturalOrder());
        List.of(2, 2, 9, 2, 1).forEach(top::offer);

        assertEquals(List.of(1, 2, 2), top.toSortedList());
    }

    @Test
    void matchesFullSortOnRandomData() {
        Random random = new Random(7);
        for (int round = 0; round < 50; round++) {
            List<Integer> values = new ArrayList<>();
            int n = 1 + random.nextInt(1_000);
            for (int i = 0; i < n; i++) {
                values.add(random.nextInt(200));
            }
            int k = 1 + random.nextInt(20);
            TopK<Integer> top = new TopK<>(k, Comparator.naturalOrder());
            values.forEach(top::offer);

            List<Integer> expected = values.stream().sorted().limit(k).toList();
            assertEquals(expected, top.toSortedList(), "n=" + n + ", k=" + k);
        }
    }

    @Test
    void toSortedListDoesNotConsumeState() {
        TopK<Integer> top = new TopK<>(2, Comparator.naturalOrder());
        List.of(4, 2, 8).forEach(top::offer);

        assertEquals(top.toSortedList(), top.toSortedList());
    }

    @Test
    void rejectsNonPositiveK() {
        assertThrows(IllegalArgumentException.class, () -> new TopK<Integer>(0, Comparator.naturalOrder()));
    }
}
