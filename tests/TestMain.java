import net.sandihidayat.nightdl.Core;
import net.sandihidayat.nightdl.Fmt;
import net.sandihidayat.nightdl.Hls;
import net.sandihidayat.nightdl.Probe;
import net.sandihidayat.nightdl.Util;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * JVM harness for NightDL's pure-Java core, run against FakeTransport
 * (the build VM resets JVM sockets; tests/server.py mirrors the same
 * fixtures for a normal machine).
 * Usage: java TestMain http://test.local
 */
public final class TestMain {
    private static int passed = 0, failed = 0;
    private static String base;

    private static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    private static void checkEq(String name, Object actual, Object expected) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (!ok) System.out.println("  expected=" + expected + " actual=" + actual);
        check(name, ok);
    }

    private static byte[] pattern(int n, int offset) {
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) b[i] = (byte) (((i + offset) * 31 + 7) % 251);
        return b;
    }

    private static boolean fileEquals(File f, byte[] expected) throws Exception {
        return Arrays.equals(Files.readAllBytes(f.toPath()), expected);
    }

    private static final Core.Control NEVER_STOP = new Core.Control() {
        @Override public boolean shouldStop() { return false; }
    };

    public static void main(String[] args) throws Exception {
        base = args[0];
        Core.setConnectionFactory(new FakeTransport());
        File dir = Files.createTempDirectory("nightdl-test").toFile();

        // ---------------------------------------------------------- Util
        check("video mp4+query", Util.isVideoUrl("https://x.com/a/b.mp4?token=1"));
        check("video m3u8", Util.isVideoUrl("http://x.com/live/index.m3u8"));
        check("video webm", Util.isVideoUrl("https://x.com/v.webm"));
        check("not ts segment", !Util.isVideoUrl("https://x.com/seg1.ts"));
        check("not m4s segment", !Util.isVideoUrl("https://x.com/seg1.m4s"));
        check("not jpg", !Util.isVideoUrl("https://x.com/thumb.jpg"));
        check("not blob", !Util.isVideoUrl("blob:https://x.com/1234"));
        check("not js", !Util.isVideoUrl("https://x.com/player.js"));
        checkEq("sanitize", Util.sanitizeFileName("a/b:c*d?e\"f<g>h|i.mp4"), "a_b_c_d_e_f_g_h_i.mp4");
        checkEq("sanitize dots", Util.sanitizeFileName("...hidden"), "hidden");
        checkEq("sanitize empty", Util.sanitizeFileName("  "), "video");
        checkEq("ensure ext replace", Util.ensureExtension("movie.mkv", ".mp4"), "movie.mp4");
        checkEq("ensure ext keep", Util.ensureExtension("movie.mp4", ".mp4"), "movie.mp4");
        checkEq("suggested from title", Util.suggestedFileName(
                "https://x.com/hls/master.m3u8", "My Great Video!", true), "My Great Video!.ts");
        checkEq("suggested from url", Util.suggestedFileName(
                "https://x.com/files/cool-clip.mp4?x=1", "Title", false), "cool-clip.mp4");
        checkEq("normalize domain", Util.normalizeInput("example.com/watch?v=1"),
                "https://example.com/watch?v=1");
        checkEq("normalize url", Util.normalizeInput("http://a.b/c"), "http://a.b/c");
        check("normalize search", Util.normalizeInput("hello world")
                .startsWith("https://duckduckgo.com/?q=hello+world"));

        // ----------------------------------------------------------- Hls
        String master = Core.fetchText(base + "/hls/master.m3u8", null);
        Hls.Playlist mp = Hls.parse(master, base + "/hls/master.m3u8");
        check("master detected", mp.isMaster && mp.variants.size() == 2);
        checkEq("variant resolution", mp.variants.get(1).resolution, "1280x720");
        checkEq("variant bandwidth", mp.variants.get(1).bandwidth, 2500000L);
        checkEq("variant url resolved", mp.variants.get(1).url, base + "/hls/high/index.m3u8");
        check("variant label", mp.variants.get(1).label().contains("1280x720"));

        String aesText = Core.fetchText(base + "/hls/aes/index.m3u8", null);
        Hls.Playlist ap = Hls.parse(aesText, base + "/hls/aes/index.m3u8");
        check("aes segments", ap.segments.size() == 2 && ap.hasEndList);
        checkEq("aes key uri", ap.segments.get(0).key.uri, base + "/hls/aes/key.bin");
        check("aes explicit iv", ap.segments.get(0).key.iv != null
                && ap.segments.get(0).key.iv[0] == 0x10);
        check("aes sequence iv deferred", ap.segments.get(1).key.iv == null
                && ap.segments.get(1).sequence == 43);
        check("iv from sequence", Hls.ivFromSequence(43)[15] == 43);
        check("parse iv short", Hls.parseIv("0x01")[15] == 1);

        String brText = Core.fetchText(base + "/hls/br/index.m3u8", null);
        Hls.Playlist bp = Hls.parse(brText, base + "/hls/br/index.m3u8");
        check("byterange map", bp.mapByteRangeLength == 800 && bp.mapByteRangeOffset == 0);
        check("byterange seg0", bp.segments.get(0).byteRangeLength == 2000
                && bp.segments.get(0).byteRangeOffset == 800);
        check("byterange seg1 implicit offset", bp.segments.get(1).byteRangeLength == 1500
                && bp.segments.get(1).byteRangeOffset == 2800);
        check("fmp4 detected", bp.isFmp4());

        // ------------------------------------------------- direct chunked
        File f1 = new File(dir, "file.mp4.part");
        Core.DirectState st1 = new Core.DirectState();
        Core.downloadDirect(base + "/file.mp4", null, f1, st1, NEVER_STOP, null);
        check("chunked used 4 chunks", st1.chunkCount == 4);
        check("chunked content", fileEquals(f1, pattern(6 * 1024 * 1024, 0)));

        // ------------------------------------------- direct pause + resume
        File f2 = new File(dir, "pause.mp4.part");
        Core.DirectState st2 = new Core.DirectState();
        final boolean[] stop = {false};
        Core.Progress stopEarly = new Core.Progress() {
            @Override public void onProgress(long d, long t, int ds, int ts) {
                if (d > 500_000) stop[0] = true;
            }
        };
        boolean stopped = false;
        try {
            Core.downloadDirect(base + "/file.mp4", null, f2, st2,
                    new Core.Control() {
                        @Override public boolean shouldStop() { return stop[0]; }
                    }, stopEarly);
        } catch (Core.StoppedException e) {
            stopped = true;
        }
        check("pause stops chunked download", stopped && st2.downloaded() < st2.total);
        Core.downloadDirect(base + "/file.mp4", null, f2, st2, NEVER_STOP, null);
        check("resume completes chunked", fileEquals(f2, pattern(6 * 1024 * 1024, 0)));

        // ------------------------------------------------- direct single
        File f3 = new File(dir, "small.mp4.part");
        Core.DirectState st3 = new Core.DirectState();
        Core.downloadDirect(base + "/small.mp4", null, f3, st3, NEVER_STOP, null);
        check("small file single stream", st3.chunkCount == 1
                && fileEquals(f3, pattern(100_000, 0)));

        File f4 = new File(dir, "norange.mp4.part");
        Core.DirectState st4 = new Core.DirectState();
        Core.downloadDirect(base + "/norange.mp4", null, f4, st4, NEVER_STOP, null);
        check("no-range server", fileEquals(f4, pattern(200_000, 0)));

        // --------------------------------------------- headers (hotlink)
        Map<String, String> headers = new HashMap<>();
        headers.put("Cookie", "session=abc");
        headers.put("Referer", base + "/watch");
        headers.put("User-Agent", "TestUA");
        File f5 = new File(dir, "protected.mp4.part");
        Core.downloadDirect(base + "/protected.mp4", headers, f5,
                new Core.DirectState(), NEVER_STOP, null);
        check("cookie+referer sent", fileEquals(f5, pattern(50_000, 0)));
        boolean rejected = false;
        try {
            Core.downloadDirect(base + "/protected.mp4", null,
                    new File(dir, "nope.part"), new Core.DirectState(), NEVER_STOP, null);
        } catch (Exception e) {
            rejected = e.getMessage() != null && e.getMessage().contains("403");
        }
        check("missing headers rejected with 403", rejected);

        // ------------------------------------------------------- HLS plain
        File h1 = new File(dir, "plain.ts.part");
        Core.HlsState hs1 = new Core.HlsState();
        Core.downloadHls(base + "/hls/master.m3u8", null, h1, hs1, NEVER_STOP, null);
        byte[] plainExpected = concat(pattern(5000, 0), pattern(3000, 5000));
        check("hls master picks best variant + merges", fileEquals(h1, plainExpected)
                && !hs1.live && !hs1.fmp4 && hs1.doneSegments == 2);

        // --------------------------------------------------------- HLS AES
        File h2 = new File(dir, "aes.ts.part");
        Core.HlsState hs2 = new Core.HlsState();
        Core.downloadHls(base + "/hls/aes/index.m3u8", null, h2, hs2, NEVER_STOP, null);
        check("hls AES-128 explicit+sequence IV",
                fileEquals(h2, concat(pattern(4000, 100), pattern(2500, 4100))));

        // ---------------------------------------------- HLS pause + resume
        File h3 = new File(dir, "aes-pause.ts.part");
        Core.HlsState hs3 = new Core.HlsState();
        final boolean[] stop3 = {false};
        try {
            Core.downloadHls(base + "/hls/aes/index.m3u8", null, h3, hs3,
                    new Core.Control() {
                        @Override public boolean shouldStop() { return stop3[0]; }
                    },
                    new Core.Progress() {
                        @Override public void onProgress(long d, long t, int ds, int ts) {
                            if (ds >= 1) stop3[0] = true;
                        }
                    });
        } catch (Core.StoppedException ignored) {
        }
        check("hls pause at segment boundary", hs3.doneSegments == 1);
        Core.downloadHls(base + "/hls/aes/index.m3u8", null, h3, hs3, NEVER_STOP, null);
        check("hls resume completes",
                fileEquals(h3, concat(pattern(4000, 100), pattern(2500, 4100))));

        // -------------------------------------------------------- HLS fMP4
        File h4 = new File(dir, "fmp4.mp4.part");
        Core.HlsState hs4 = new Core.HlsState();
        Core.downloadHls(base + "/hls/fmp4/index.m3u8", null, h4, hs4, NEVER_STOP, null);
        check("hls fMP4 init+segments", hs4.fmp4 && fileEquals(h4,
                concat(pattern(800, 7), pattern(2000, 807), pattern(1500, 2807))));

        // --------------------------------------------------- HLS byte-range
        File h5 = new File(dir, "br.mp4.part");
        Core.HlsState hs5 = new Core.HlsState();
        Core.downloadHls(base + "/hls/br/index.m3u8", null, h5, hs5, NEVER_STOP, null);
        check("hls byte-range", fileEquals(h5, pattern(4300, 7)));

        // --------------------------------------------------------- HLS live
        File h6 = new File(dir, "live.ts.part");
        Core.HlsState hs6 = new Core.HlsState();
        Core.downloadHls(base + "/hls/live/index.m3u8", null, h6, hs6, NEVER_STOP, null);
        check("hls live snapshot", hs6.live && fileEquals(h6, plainExpected));

        // ------------------------------------------- stream info (probe)
        java.util.List<Probe.HlsInfo> infos = Probe.probeHls(base + "/hls/master.m3u8", null);
        checkEq("probe master count", infos.size(), 2);
        checkEq("probe best first", infos.get(0).url, base + "/hls/high/index.m3u8");
        check("probe duration high", Math.abs(infos.get(0).durationSec - 10.0) < 0.01);
        check("probe duration low", Math.abs(infos.get(1).durationSec - 6.0) < 0.01);
        checkEq("probe segments", infos.get(0).segments, 2);
        check("probe master flag", infos.get(0).master && !infos.get(0).live);
        check("probe est size", infos.get(0).bytes > 0 && infos.get(0).estimated);
        java.util.List<Probe.HlsInfo> bri = Probe.probeHls(base + "/hls/br/index.m3u8", null);
        check("probe byte-range exact", bri.size() == 1 && bri.get(0).bytes == 3500
                && !bri.get(0).estimated && !bri.get(0).master);
        java.util.List<Probe.HlsInfo> li = Probe.probeHls(base + "/hls/live/index.m3u8", null);
        check("probe live", li.get(0).live);
        checkEq("duration fmt h", Fmt.formatDuration(9064), "2h31m04s");
        checkEq("duration fmt m", Fmt.formatDuration(125), "2m05s");
        checkEq("duration fmt s", Fmt.formatDuration(45), "45s");
        checkEq("duration fmt none", Fmt.formatDuration(0), "");
        checkEq("height of", Fmt.heightOf("1280x720"), 720);
        checkEq("suffix", Fmt.withSuffix("a b.ts", "720p"), "a b 720p.ts");
        Hls.Variant au = new Hls.Variant();
        au.codecs = "mp4a.40.2";
        check("audio only", au.audioOnly());

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static byte[] concat(byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) len += p.length;
        byte[] out = new byte[len];
        int off = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, off, p.length);
            off += p.length;
        }
        return out;
    }
}
