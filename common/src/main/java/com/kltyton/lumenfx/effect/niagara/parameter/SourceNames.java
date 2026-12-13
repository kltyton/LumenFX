package com.kltyton.lumenfx.effect.niagara.parameter;

import java.util.Comparator;

/** Native name identity folds ASCII letters and preserves every non-ASCII UTF-16 code unit. */
public final class SourceNames {
    public static final Comparator<String> ASCII_CASE_INSENSITIVE = SourceNames::compare;
    private SourceNames() { }

    public static boolean equal(String left, String right) { return compare(left, right) == 0; }

    /** Editor FName lexical ordering compares the base text before the internal numeric suffix. */
    public static int lexicalCompare(String left, String right) {
        int a = numberStart(left), b = numberStart(right);
        int aEnd = a < 0 ? left.length() : a - 1;
        int bEnd = b < 0 ? right.length() : b - 1;
        int names = compareRange(left, aEnd, right, bEnd);
        if (names != 0) return names;
        long aNumber = a < 0 ? 0L : parseUnsignedDecimal(left, a) + 1L;
        long bNumber = b < 0 ? 0L : parseUnsignedDecimal(right, b) + 1L;
        return Long.compare(aNumber, bNumber);
    }

    private static int numberStart(String name) {
        int length = name.length();
        int start = length;
        while (start > 0) {
            char c = name.charAt(start - 1);
            if (c < '0' || c > '9') break;
            start--;
        }
        int digits = length - start;
        if (digits == 0 || start == 0 || name.charAt(start - 1) != '_' || digits > 10
                || digits > 1 && name.charAt(start) == '0') return -1;
        return parseUnsignedDecimal(name, start) < Integer.MAX_VALUE ? start : -1;
    }

    private static long parseUnsignedDecimal(String text, int start) {
        long value = 0L;
        for (int index = start, length = text.length(); index < length; index++) {
            value = value * 10L + (text.charAt(index) - '0');
        }
        return value;
    }

    private record CanonicalEntry(String raw, String canonical) { }
    private static final int CANONICAL_CACHE_MASK = 4095;
    private static final int CANONICAL_CACHE_MAX_LEN = 128;
    private static final CanonicalEntry[] CANONICAL_CACHE = new CanonicalEntry[CANONICAL_CACHE_MASK + 1];

    public static String canonical(String name) {
        int length = name.length();
        if (length == 0) return name;
        int slot = 0;
        boolean cacheable = length <= CANONICAL_CACHE_MAX_LEN;
        if (cacheable) {
            slot = name.hashCode() & CANONICAL_CACHE_MASK;
            CanonicalEntry entry = CANONICAL_CACHE[slot];
            if (entry != null && (entry.raw == name || entry.raw.equals(name))) {
                return entry.canonical;
            }
        }
        char[] folded = null;
        for (int index = 0; index < length; index++) {
            char value = name.charAt(index);
            if (value < 'A' || value > 'Z') continue;
            if (folded == null) folded = name.toCharArray();
            folded[index] = (char)(value + ('a' - 'A'));
        }
        String result = folded == null ? name : new String(folded);
        if (cacheable) {
            CANONICAL_CACHE[slot] = new CanonicalEntry(name, result);
        }
        return result;
    }

    private static int compare(String left, String right) {
        return compareRange(left, left.length(), right, right.length());
    }

    private static int compareRange(String left, int leftEnd, String right, int rightEnd) {
        int count = Math.min(leftEnd, rightEnd);
        for (int index = 0; index < count; index++) {
            char a = left.charAt(index), b = right.charAt(index);
            if (a == b) continue;
            if ((a | b) < 128) {
                if (a >= 'A' && a <= 'Z') a += 'a' - 'A';
                if (b >= 'A' && b <= 'Z') b += 'a' - 'A';
            }
            if (a != b) return a - b;
        }
        return leftEnd - rightEnd;
    }
}

