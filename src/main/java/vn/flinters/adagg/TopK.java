package vn.flinters.adagg;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Keeps the k best elements seen so far using a bounded heap whose root is the worst retained
 * element. Each offer costs O(log k), so selecting from n elements is O(n log k) with O(k) memory.
 *
 * @param <T> element type
 */
public final class TopK<T> {

    private final int k;
    private final Comparator<? super T> bestFirst;
    private final PriorityQueue<T> heap;

    /**
     * @param k         number of elements to keep, at least 1
     * @param bestFirst ordering in which "smaller" means ranked higher
     */
    public TopK(int k, Comparator<? super T> bestFirst) {
        if (k < 1) {
            throw new IllegalArgumentException("k must be >= 1, was " + k);
        }
        this.k = k;
        this.bestFirst = bestFirst;
        this.heap = new PriorityQueue<>(k, Collections.reverseOrder(bestFirst));
    }

    public void offer(T candidate) {
        if (heap.size() < k) {
            heap.add(candidate);
        } else if (bestFirst.compare(candidate, heap.peek()) < 0) {
            heap.poll();
            heap.add(candidate);
        }
    }

    /** Returns the retained elements, best first. Does not modify this instance. */
    public List<T> toSortedList() {
        List<T> result = new ArrayList<>(heap);
        result.sort(bestFirst);
        return result;
    }
}
