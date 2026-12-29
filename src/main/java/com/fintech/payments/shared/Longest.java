package com.fintech.payments.shared;

import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/** Keeps the first {@code limit} of a stream in the given order, whatever its length. */
public final class Longest<T> {
    private final int limit;
    private final Comparator<T> order;
    private final PriorityQueue<T> kept;

    public Longest(int limit, Comparator<T> order) {
        this.limit = limit;
        this.order = order;
        this.kept = new PriorityQueue<>(order.reversed());
    }

    public void add(T candidate) {
        kept.add(candidate);
        if (kept.size() > limit) {
            kept.remove();
        }
    }

    public List<T> sorted() {
        return kept.stream().sorted(order).toList();
    }
}
