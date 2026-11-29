package com.kltyton.lumenfx.compat;

import java.util.AbstractList;
import java.util.Deque;
import java.util.LinkedList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.RandomAccess;

/** Zero-overhead Java 17+ list/deque helpers replacing JDK 21 SequencedCollection convenience methods. */
public final class LumenCollections {
    private LumenCollections() { }

    public static <T> T first(List<T> list) {
        if (list.isEmpty()) throw new NoSuchElementException();
        return list.get(0);
    }

    public static <T> T first(Deque<T> deque) {
        return deque.getFirst();
    }

    public static <T> T first(LinkedList<T> list) {
        return list.getFirst();
    }

    public static <T> T last(List<T> list) {
        int size = list.size();
        if (size == 0) throw new NoSuchElementException();
        return list.get(size - 1);
    }

    public static <T> T last(Deque<T> deque) {
        return deque.getLast();
    }

    public static <T> T last(LinkedList<T> list) {
        return list.getLast();
    }

    public static <T> T removeFirst(List<T> list) {
        if (list.isEmpty()) throw new NoSuchElementException();
        return list.remove(0);
    }

    public static <T> T removeFirst(Deque<T> deque) {
        return deque.removeFirst();
    }

    public static <T> T removeFirst(LinkedList<T> list) {
        return list.removeFirst();
    }

    public static <T> T removeLast(List<T> list) {
        int size = list.size();
        if (size == 0) throw new NoSuchElementException();
        return list.remove(size - 1);
    }

    public static <T> T removeLast(Deque<T> deque) {
        return deque.removeLast();
    }

    public static <T> T removeLast(LinkedList<T> list) {
        return list.removeLast();
    }

    public static <T> List<T> reversed(List<T> list) {
        if (list instanceof RandomAccess) {
            return new ReversedRandomAccessList<>(list);
        }
        return new ReversedList<>(list);
    }

    private static class ReversedList<T> extends AbstractList<T> {
        final List<T> backing;

        ReversedList(List<T> backing) {
            this.backing = backing;
        }

        @Override
        public T get(int index) {
            return backing.get(backing.size() - 1 - index);
        }

        @Override
        public int size() {
            return backing.size();
        }
    }

    private static final class ReversedRandomAccessList<T> extends ReversedList<T> implements RandomAccess {
        ReversedRandomAccessList(List<T> backing) {
            super(backing);
        }
    }
}
