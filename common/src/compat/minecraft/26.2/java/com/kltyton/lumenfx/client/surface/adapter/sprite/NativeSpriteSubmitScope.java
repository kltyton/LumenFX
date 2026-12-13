package com.kltyton.lumenfx.client.surface.adapter.sprite;

import java.util.ArrayDeque;
import java.util.Deque;
import org.jspecify.annotations.Nullable;

/** Current deferred submit for vanilla paths whose quad callback omits its enclosing submit argument. */
public final class NativeSpriteSubmitScope {
    private static final ThreadLocal<Deque<Object>> SUBMITS = new ThreadLocal<>();

    private NativeSpriteSubmitScope() { }

    public static void push(Object submit) {
        Deque<Object> submits = SUBMITS.get();
        if (submits == null) {
            submits = new ArrayDeque<>();
            SUBMITS.set(submits);
        }
        submits.push(submit);
    }

    public static void pop() {
        Deque<Object> submits = SUBMITS.get();
        if (submits == null) return;
        if (!submits.isEmpty()) submits.pop();
        if (submits.isEmpty()) SUBMITS.remove();
    }

    public static @Nullable Object current() {
        Deque<Object> submits = SUBMITS.get();
        return submits == null ? null : submits.peek();
    }
}
