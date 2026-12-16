package net.sandihidayat.nightdl;

import java.util.Locale;

/** Pure-Java display helpers for durations, resolutions and file-name suffixes. */
public final class Fmt {
    private Fmt() {}

    /** 9061 -> "2h31m01s", 125 -> "2m05s", 45 -> "45s"; "" when unknown. */
    public static String formatDuration(double seconds) {
        if (seconds <= 0) return "";
        long total = Math.round(seconds);
        long h = total / 3600, m = (total % 3600) / 60, sec = total % 60;
        if (h > 0) return String.format(Locale.US, "%dh%02dm%02ds", h, m, sec);
        if (m > 0) return String.format(Locale.US, "%dm%02ds", m, sec);
        return sec + "s";
    }

    /** Height from "1280x720" -> 720, or -1. */
    public static int heightOf(String resolution) {
        if (resolution == null) return -1;
        int x = resolution.toLowerCase(Locale.US).indexOf('x');
        if (x < 0) return -1;
        try {
            return Integer.parseInt(resolution.substring(x + 1).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Insert " suffix" before the extension: ("a.ts","720p") -> "a 720p.ts". */
    public static String withSuffix(String name, String suffix) {
        if (suffix == null || suffix.isEmpty()) return name;
        int dot = name.lastIndexOf('.');
        if (dot > 0 && name.length() - dot <= 6) {
            return name.substring(0, dot) + " " + suffix + name.substring(dot);
        }
        return name + " " + suffix;
    }
}
