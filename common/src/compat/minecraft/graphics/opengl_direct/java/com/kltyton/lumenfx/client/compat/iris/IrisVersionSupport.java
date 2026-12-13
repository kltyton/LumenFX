package com.kltyton.lumenfx.client.compat.iris;

/** Parses the numeric prefix used by Iris and Oculus mod versions. */
final class IrisVersionSupport {
    private IrisVersionSupport() { }

    static boolean isAtLeast(String value, int major, int minor, int patch) {
        if (value == null || value.isBlank()) return false;
        int end = value.length();
        int plus = value.indexOf('+');
        if (plus >= 0) end = Math.min(end, plus);
        int dash = value.indexOf('-');
        if (dash >= 0) end = Math.min(end, dash);
        String[] parts = value.substring(0, end).split("\\.");
        int[] version = new int[3];
        for (int i = 0; i < Math.min(parts.length, version.length); i++) {
            try { version[i] = Integer.parseInt(parts[i]); }
            catch (NumberFormatException ex) { return false; }
        }
        if (version[0] != major) return version[0] > major;
        if (version[1] != minor) return version[1] > minor;
        return version[2] >= patch;
    }
}
