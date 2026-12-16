package net.sandihidayat.nightdl;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.util.Locale;

/** Pure-Java helpers (no Android imports) so they can be unit-tested on the JVM. */
public final class Util {
    private Util() {}

    private static final String[] VIDEO_EXTS = {
            ".mp4", ".webm", ".mkv", ".mov", ".m4v", ".m3u8", ".avi", ".flv", ".3gp"
    };

    /** Path portion of a URL, lower-cased, without query/fragment. */
    public static String pathOf(String url) {
        if (url == null) return "";
        String u = url;
        int hash = u.indexOf('#');
        if (hash >= 0) u = u.substring(0, hash);
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        return u.toLowerCase(Locale.US);
    }

    public static String stripFragment(String url) {
        if (url == null) return null;
        int hash = url.indexOf('#');
        return hash >= 0 ? url.substring(0, hash) : url;
    }

    public static boolean isHlsUrl(String url) {
        return pathOf(url).endsWith(".m3u8");
    }

    /**
     * True for URLs that look like a downloadable video or HLS playlist.
     * HLS segments (.ts/.m4s) are deliberately excluded: the playlist is the
     * downloadable unit, not its segments.
     */
    public static boolean isVideoUrl(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase(Locale.US);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false;
        String path = pathOf(url);
        if (path.endsWith(".ts") || path.endsWith(".m4s") || path.endsWith(".aac")
                || path.endsWith(".mp3") || path.endsWith(".jpg") || path.endsWith(".png")
                || path.endsWith(".gif") || path.endsWith(".webp") || path.endsWith(".svg")
                || path.endsWith(".css") || path.endsWith(".js") || path.endsWith(".json")
                || path.endsWith(".woff") || path.endsWith(".woff2")) {
            return false;
        }
        for (String ext : VIDEO_EXTS) {
            if (path.endsWith(ext)) return true;
        }
        return false;
    }

    /** Extension (with dot, lower-case) of a URL path, or "" if none. */
    public static String extensionOf(String url) {
        String path = pathOf(url);
        int slash = path.lastIndexOf('/');
        int dot = path.lastIndexOf('.');
        if (dot > slash && dot >= 0 && path.length() - dot <= 6) {
            return path.substring(dot);
        }
        return "";
    }

    public static String hostOf(String url) {
        try {
            String host = new URI(url).getHost();
            return host == null ? "" : host;
        } catch (Exception e) {
            return "";
        }
    }

    /** Last path segment, URL-decoded, or "" if none. */
    public static String fileNameFromUrl(String url) {
        if (url == null) return "";
        String u = stripFragment(url);
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        int slash = u.lastIndexOf('/');
        String name = slash >= 0 ? u.substring(slash + 1) : u;
        try {
            name = URLDecoder.decode(name, "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException ignored) {
        }
        return name;
    }

    /** Make a string safe to use as a file name on Android/shared storage. */
    public static String sanitizeFileName(String name) {
        if (name == null) return "video";
        String s = name.trim();
        // Characters illegal or troublesome in file names.
        s = s.replaceAll("[\\\\/:*?\"<>|\\u0000-\\u001F\\u007F]", "_");
        s = s.replaceAll("\\s+", " ");
        // Leading dots/spaces make hidden or invalid names.
        s = s.replaceAll("^[.\\s]+", "");
        s = s.replaceAll("[.\\s]+$", "");
        if (s.isEmpty()) s = "video";
        // Keep well under the 255-byte filesystem limit, preserving extension.
        if (s.length() > 120) {
            int dot = s.lastIndexOf('.');
            String ext = (dot > 0 && s.length() - dot <= 6) ? s.substring(dot) : "";
            s = s.substring(0, 120 - ext.length()).trim() + ext;
        }
        return s;
    }

    /** Ensure {@code name} ends with {@code ext} (with dot), replacing a wrong video ext. */
    public static String ensureExtension(String name, String ext) {
        if (ext == null || ext.isEmpty()) return sanitizeFileName(name);
        String s = sanitizeFileName(name);
        String lower = s.toLowerCase(Locale.US);
        if (lower.endsWith(ext.toLowerCase(Locale.US))) return s;
        int dot = s.lastIndexOf('.');
        if (dot > 0 && s.length() - dot <= 6) {
            s = s.substring(0, dot);
        }
        return sanitizeFileName(s + ext);
    }

    /**
     * Suggested file name for a detected video: URL file name if it looks
     * meaningful, otherwise the page title, with the right extension.
     */
    public static String suggestedFileName(String url, String pageTitle, boolean hls) {
        String ext = hls ? ".ts" : extensionOf(url);
        if (ext.isEmpty() || ".m3u8".equals(ext)) ext = hls ? ".ts" : ".mp4";
        String fromUrl = fileNameFromUrl(url);
        String base = "";
        if (!fromUrl.isEmpty()) {
            int dot = fromUrl.lastIndexOf('.');
            base = dot > 0 ? fromUrl.substring(0, dot) : fromUrl;
        }
        // Hash-like or tiny names (e.g. "index", "master", "playlist") are useless;
        // prefer the page title then.
        String b = base.toLowerCase(Locale.US);
        boolean useless = b.isEmpty() || b.length() < 3
                || b.equals("index") || b.equals("master") || b.equals("playlist")
                || b.equals("video") || b.equals("stream") || b.equals("chunklist")
                || b.matches("[0-9a-f]{16,}");
        if (useless && pageTitle != null && !pageTitle.trim().isEmpty()) {
            base = pageTitle.trim();
        } else if (base.isEmpty()) {
            base = "video";
        }
        return ensureExtension(base, ext);
    }

    /** Turn address-bar input into a URL: bare domain -> https, words -> search. */
    public static String normalizeInput(String input) {
        if (input == null) return null;
        String s = input.trim();
        if (s.isEmpty()) return null;
        String lower = s.toLowerCase(Locale.US);
        if (lower.startsWith("http://") || lower.startsWith("https://")) return s;
        boolean looksLikeDomain = !s.contains(" ")
                && s.contains(".")
                && !s.startsWith(".")
                && s.matches("[A-Za-z0-9.\\-_:/?#\\[\\]@!$&'()*+,;=%~]+");
        if (looksLikeDomain) return "https://" + s;
        try {
            return "https://duckduckgo.com/?q=" + java.net.URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return "https://duckduckgo.com/?q=" + s.replace(" ", "+");
        }
    }

    public static String formatBytes(long bytes) {
        if (bytes < 0) return "?";
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KB", "MB", "GB", "TB"};
        double v = bytes;
        int i = -1;
        while (v >= 1024 && i < units.length - 1) {
            v /= 1024;
            i++;
        }
        return String.format(Locale.US, v >= 100 ? "%.0f %s" : "%.1f %s", v, units[i]);
    }

    public static String formatSpeed(long bytesPerSec) {
        if (bytesPerSec <= 0) return "";
        return formatBytes(bytesPerSec) + "/s";
    }

    public static String mimeForExtension(String ext) {
        if (ext == null) return "video/mp4";
        switch (ext.toLowerCase(Locale.US)) {
            case ".mp4": case ".m4v": return "video/mp4";
            case ".webm": return "video/webm";
            case ".mkv": return "video/x-matroska";
            case ".mov": return "video/quicktime";
            case ".ts": return "video/mp2t";
            case ".avi": return "video/x-msvideo";
            case ".flv": return "video/x-flv";
            case ".3gp": return "video/3gpp";
            default: return "application/octet-stream";
        }
    }
}
