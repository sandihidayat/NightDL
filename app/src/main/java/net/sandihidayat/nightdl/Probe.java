package net.sandihidayat.nightdl;

import java.io.IOException;
import java.util.Map;

/** Pure-Java stream info probing (resolution, duration, size) for the picker. */
public final class Probe {
    private Probe() {}

    /** What a probe learned about one downloadable HLS stream. */
    public static final class HlsInfo {
        public String url;            // media or variant playlist to download
        public String resolution;     // "1280x720" or null
        public long bandwidth;        // bits/s, 0 if unknown
        public double durationSec;    // 0 if unknown
        public int segments;          // 0 if unknown
        public boolean live;
        public boolean audioOnly;
        public long bytes = -1;       // size or estimate, -1 if unknown
        public boolean estimated;     // true when bytes is an estimate
        public boolean master;        // came from a master playlist variant
    }

    /**
     * Read a playlist and describe every stream in it: one entry per variant
     * for a master playlist (highest bandwidth first), or a single entry for a
     * media playlist. Per-variant failures keep the entry with unknown fields.
     */
    public static java.util.List<HlsInfo> probeHls(String url, Map<String, String> headers)
            throws IOException {
        java.util.List<HlsInfo> out = new java.util.ArrayList<>();
        Hls.Playlist pl = Hls.parse(Core.fetchText(url, headers), url);
        if (pl.isMaster) {
            java.util.List<Hls.Variant> vs = new java.util.ArrayList<>(pl.variants);
            java.util.Collections.sort(vs, new java.util.Comparator<Hls.Variant>() {
                @Override public int compare(Hls.Variant a, Hls.Variant b) {
                    return Long.compare(b.bandwidth, a.bandwidth);
                }
            });
            for (Hls.Variant v : vs) {
                HlsInfo i = new HlsInfo();
                i.url = v.url;
                i.resolution = v.resolution;
                i.bandwidth = v.bandwidth;
                i.audioOnly = v.audioOnly();
                i.master = true;
                try {
                    Hls.Playlist mp = Hls.parse(Core.fetchText(v.url, headers), v.url);
                    i.durationSec = mp.durationSec();
                    i.segments = mp.segments.size();
                    i.live = !mp.hasEndList;
                    long exact = mp.exactBytes();
                    if (exact > 0) {
                        i.bytes = exact;
                    } else if (v.bandwidth > 0 && i.durationSec > 0) {
                        i.bytes = (long) (v.bandwidth / 8.0 * i.durationSec);
                        i.estimated = true;
                    }
                } catch (IOException ignored) {
                    // keep what the master told us
                }
                out.add(i);
            }
        } else {
            HlsInfo i = new HlsInfo();
            i.url = url;
            i.durationSec = pl.durationSec();
            i.segments = pl.segments.size();
            i.live = !pl.hasEndList;
            long exact = pl.exactBytes();
            if (exact > 0) {
                i.bytes = exact;
            } else if (!pl.segments.isEmpty()) {
                try {
                    Core.Response r = Core.get(pl.segments.get(0).url, headers, 0, 0);
                    try {
                        long total = Core.totalFromContentRange(r.contentRange);
                        if (total <= 0 && r.code >= 200 && r.code < 300) total = r.contentLength;
                        if (total > 0) {
                            i.bytes = total * pl.segments.size();
                            i.estimated = true;
                        }
                    } finally {
                        r.close();
                    }
                } catch (IOException ignored) {
                }
            }
            out.add(i);
        }
        return out;
    }
}
