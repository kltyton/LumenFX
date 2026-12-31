package com.kltyton.lumenfx.client;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;

/** Retain the normal batch width. Only an interrupted batch needs isolated dry runs. */
final class ExecutionPrewarmQueue {
    private static final int WIDTH = 16;
    static final int LIMIT = 96;

    /** Keep feature coverage, then declared effects, ahead of complexity-only fill.
     * A JSON effect exercises a separate simulation and draw path from Niagara.
     * Aliased IDs may refer to the same definition, so count by instance. */
    static <T> void fill(List<T> selected, List<T> priorities, List<T> niagara, List<T> json) {
        var chosen = Collections.newSetFromMap(new IdentityHashMap<T, Boolean>());
        chosen.addAll(selected);
        for (T effect : priorities) {
            if (selected.size() >= LIMIT) return;
            if (chosen.add(effect)) selected.add(effect);
        }
        if (selected.size() < LIMIT && !json.isEmpty() && json.stream().noneMatch(chosen::contains)) {
            chosen.add(json.get(0));
            selected.add(json.get(0));
        }
        for (var group : List.of(niagara, json)) {
            for (T effect : group) {
                if (selected.size() >= LIMIT) return;
                if (chosen.add(effect)) selected.add(effect);
            }
        }
    }

    private final int size;
    private final long budgetNanos;
    private int cursor;
    private int isolateUntil;
    private int failed;

    ExecutionPrewarmQueue(int size, long budgetNanos) {
        this.size = size;
        this.budgetNanos = budgetNanos;
    }

    int start() { return cursor; }
    int end() { return Math.min(size, cursor + (cursor < isolateUntil ? 1 : WIDTH)); }
    int pending() { return size - cursor; }
    int failed() { return failed; }

    boolean hasTime(long elapsedNanos) {
        return pending() > 0 && elapsedNanos < budgetNanos;
    }

    void complete() { cursor = end(); }

    boolean retryIndividually() {
        if (end() - cursor > 1) {
            isolateUntil = end();
            return true;
        }
        failed++;
        cursor++;
        return false;
    }
}
