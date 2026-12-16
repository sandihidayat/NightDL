package net.sandihidayat.nightdl;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Pure-Java HLS (m3u8) playlist parsing. No Android imports: JVM-testable. */
public final class Hls {
    private Hls() {}

    public static final class Variant {
        public String url;
        public long bandwidth;      // bits/s, 0 if unknown
        public String resolution;   // e.g. "1280x720", may be null
        public String codecs;

        /** True when CODECS lists audio but no video codec. */
        public boolean audioOnly() {
            if (resolution != null && !resolution.isEmpty()) return false;
            if (codecs == null) return false;
            String c = codecs.toLowerCase(Locale.US);
            boolean video = c.contains("avc") || c.contains("hvc") || c.contains("hev")
                    || c.contains("vp9") || c.contains("vp09") || c.contains("av01");
            return !video && c.contains("mp4a");
        }

        public String label() {
            StringBuilder sb = new StringBuilder();
            if (resolution != null && !resolution.isEmpty()) sb.append(resolution);
            if (audioOnly()) sb.append("audio only");
            if (bandwidth > 0) {
                if (sb.length() > 0) sb.append("  ·  ");
                sb.append(String.format(Locale.US, "%.1f Mbps", bandwidth / 1000000.0));
            }
            if (sb.length() == 0) sb.append(Util.fileNameFromUrl(url));
            return sb.toString();
        }
    }

    public static final class Key {
        public String method;   // NONE, AES-128, SAMPLE-AES, ...
        public String uri;      // resolved, null for NONE
        public byte[] iv;       // explicit IV, or null (derive from media sequence)
    }

    public static final class Segment {
        public String url;          // resolved
        public Key key;             // key in effect for this segment (may be null)
        public long sequence;       // media sequence number of this segment
        public long byteRangeLength = -1;  // EXT-X-BYTERANGE, -1 = whole resource
        public long byteRangeOffset = -1;
        public double duration;     // EXTINF seconds, 0 if unknown
    }

    public static final class Playlist {
        public boolean isMaster;
        public final List<Variant> variants = new ArrayList<>();
        public final List<Segment> segments = new ArrayList<>();
        public String mapUri;               // EXT-X-MAP init segment (fMP4), resolved
        public long mapByteRangeLength = -1;
        public long mapByteRangeOffset = -1;
        public boolean hasEndList;
        public long mediaSequence;

        /** Sum of EXTINF durations in seconds (0 if none listed). */
        public double durationSec() {
            double sum = 0;
            for (Segment sg : segments) sum += sg.duration;
            return sum;
        }

        /** Total bytes if every segment has a byte range, else -1. */
        public long exactBytes() {
            if (segments.isEmpty()) return -1;
            long sum = 0;
            for (Segment sg : segments) {
                if (sg.byteRangeLength <= 0) return -1;
                sum += sg.byteRangeLength;
            }
            return sum;
        }

        /** True when segments look like fragmented MP4 rather than MPEG-TS. */
        public boolean isFmp4() {
            if (mapUri != null) return true;
            if (!segments.isEmpty()) {
                String p = Util.pathOf(segments.get(0).url);
                return p.endsWith(".m4s") || p.endsWith(".mp4") || p.endsWith(".cmfv");
            }
            return false;
        }
    }

    /** Resolve a possibly-relative playlist entry against the playlist URL. */
    public static String resolve(String baseUrl, String ref) {
        if (ref == null) return null;
        String r = ref.trim();
        if (r.toLowerCase(Locale.US).startsWith("http://")
                || r.toLowerCase(Locale.US).startsWith("https://")) {
            return r;
        }
        try {
            return new URI(baseUrl).resolve(r).toString();
        } catch (Exception e) {
            return r;
        }
    }

    /** Parse an attribute list like BANDWIDTH=123,RESOLUTION=1280x720,CODECS="a,b". */
    public static Map<String, String> parseAttrs(String s) {
        Map<String, String> map = new HashMap<>();
        int i = 0;
        while (i < s.length()) {
            int eq = s.indexOf('=', i);
            if (eq < 0) break;
            String name = s.substring(i, eq).trim();
            String value;
            if (eq + 1 < s.length() && s.charAt(eq + 1) == '"') {
                int end = s.indexOf('"', eq + 2);
                if (end < 0) end = s.length();
                value = s.substring(eq + 2, end);
                i = end + 1;
                if (i < s.length() && s.charAt(i) == ',') i++;
            } else {
                int end = s.indexOf(',', eq + 1);
                if (end < 0) end = s.length();
                value = s.substring(eq + 1, end).trim();
                i = end + 1;
            }
            map.put(name, value);
        }
        return map;
    }

    /** Parse a hex IV ("0x...") into 16 bytes. Returns null if absent/invalid. */
    public static byte[] parseIv(String hex) {
        if (hex == null) return null;
        String h = hex.trim();
        if (h.startsWith("0x") || h.startsWith("0X")) h = h.substring(2);
        if (h.isEmpty() || h.length() > 32) return null;
        if (h.length() % 2 == 1) h = "0" + h;
        byte[] out = new byte[16];
        try {
            int byteLen = h.length() / 2;
            for (int i = 0; i < byteLen; i++) {
                out[16 - byteLen + i] = (byte) Integer.parseInt(
                        h.substring(i * 2, i * 2 + 2), 16);
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return out;
    }

    /** IV derived from a media sequence number (RFC 8216 §5.2). */
    public static byte[] ivFromSequence(long sequence) {
        byte[] iv = new byte[16];
        for (int i = 15; i >= 8; i--) {
            iv[i] = (byte) (sequence & 0xFF);
            sequence >>>= 8;
        }
        return iv;
    }

    public static Playlist parse(String text, String playlistUrl) {
        Playlist pl = new Playlist();
        if (text == null) return pl;
        String[] lines = text.split("\\r?\\n");
        Variant pendingVariant = null;
        Key currentKey = null;
        long nextByteRangeLength = -1;
        long nextByteRangeOffset = -1;
        long lastByteRangeEnd = 0; // for implicit BYTERANGE offsets
        double nextDuration = 0;

        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                pl.isMaster = true;
                Map<String, String> attrs = parseAttrs(line.substring("#EXT-X-STREAM-INF:".length()));
                pendingVariant = new Variant();
                try {
                    pendingVariant.bandwidth = Long.parseLong(attrs.getOrDefault("BANDWIDTH", "0"));
                } catch (NumberFormatException ignored) {
                }
                pendingVariant.resolution = attrs.get("RESOLUTION");
                pendingVariant.codecs = attrs.get("CODECS");
            } else if (line.startsWith("#EXT-X-I-FRAME-STREAM-INF:")) {
                // I-frame-only variants are not useful for download; skip.
            } else if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                try {
                    pl.mediaSequence = Long.parseLong(
                            line.substring("#EXT-X-MEDIA-SEQUENCE:".length()).trim());
                } catch (NumberFormatException ignored) {
                }
            } else if (line.startsWith("#EXT-X-KEY:")) {
                Map<String, String> attrs = parseAttrs(line.substring("#EXT-X-KEY:".length()));
                String method = attrs.getOrDefault("METHOD", "NONE");
                if ("NONE".equalsIgnoreCase(method)) {
                    currentKey = null;
                } else {
                    currentKey = new Key();
                    currentKey.method = method;
                    String uri = attrs.get("URI");
                    currentKey.uri = uri == null ? null : resolve(playlistUrl, uri);
                    currentKey.iv = parseIv(attrs.get("IV"));
                }
            } else if (line.startsWith("#EXT-X-MAP:")) {
                Map<String, String> attrs = parseAttrs(line.substring("#EXT-X-MAP:".length()));
                String uri = attrs.get("URI");
                if (uri != null) pl.mapUri = resolve(playlistUrl, uri);
                String br = attrs.get("BYTERANGE");
                if (br != null) {
                    long[] range = parseByteRange(br);
                    pl.mapByteRangeLength = range[0];
                    pl.mapByteRangeOffset = range[1];
                }
            } else if (line.startsWith("#EXT-X-BYTERANGE:")) {
                long[] range = parseByteRange(line.substring("#EXT-X-BYTERANGE:".length()).trim());
                nextByteRangeLength = range[0];
                nextByteRangeOffset = range[1] >= 0 ? range[1] : lastByteRangeEnd;
            } else if (line.startsWith("#EXTINF:")) {
                String v = line.substring("#EXTINF:".length());
                int comma = v.indexOf(',');
                if (comma >= 0) v = v.substring(0, comma);
                try {
                    nextDuration = Double.parseDouble(v.trim());
                } catch (NumberFormatException e) {
                    nextDuration = 0;
                }
            } else if (line.equals("#EXT-X-ENDLIST")) {
                pl.hasEndList = true;
            } else if (line.startsWith("#")) {
                // Other tags (TARGETDURATION, VERSION, ...) need no state.
            } else {
                // A URI line.
                if (pendingVariant != null) {
                    pendingVariant.url = resolve(playlistUrl, line);
                    pl.variants.add(pendingVariant);
                    pendingVariant = null;
                } else {
                    Segment seg = new Segment();
                    seg.url = resolve(playlistUrl, line);
                    seg.key = currentKey;
                    seg.sequence = pl.mediaSequence + pl.segments.size();
                    seg.byteRangeLength = nextByteRangeLength;
                    seg.byteRangeOffset = nextByteRangeOffset;
                    seg.duration = nextDuration;
                    nextDuration = 0;
                    if (nextByteRangeLength > 0 && nextByteRangeOffset >= 0) {
                        lastByteRangeEnd = nextByteRangeOffset + nextByteRangeLength;
                    }
                    nextByteRangeLength = -1;
                    nextByteRangeOffset = -1;
                    pl.segments.add(seg);
                }
            }
        }
        if (!pl.variants.isEmpty()) pl.isMaster = true;
        return pl;
    }

    /** "length[@offset]" -> {length, offset or -1}. */
    static long[] parseByteRange(String s) {
        long length = -1, offset = -1;
        try {
            int at = s.indexOf('@');
            if (at >= 0) {
                length = Long.parseLong(s.substring(0, at).trim());
                offset = Long.parseLong(s.substring(at + 1).trim());
            } else {
                length = Long.parseLong(s.trim());
            }
        } catch (NumberFormatException ignored) {
        }
        return new long[]{length, offset};
    }
}
