package net.sandihidayat.nightdl;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;

import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pure-Java download engines (direct files + HLS). No Android imports, so the
 * exact code that ships in the APK can be exercised on the JVM against a
 * local test server.
 */
public final class Core {
    private Core() {}

    /** Return true to stop (pause/cancel). Checked between buffers. */
    public interface Control {
        boolean shouldStop();
    }

    public interface Progress {
        /** downloaded/total bytes; total may be -1 (HLS). segment info for HLS. */
        void onProgress(long downloaded, long total, int doneSegments, int totalSegments);
    }

    public static class StoppedException extends IOException {
        public StoppedException() { super("stopped"); }
    }

    /**
     * Connection seam. Production uses real HttpURLConnection; the JVM test
     * harness swaps in a fake transport because this build VM resets all
     * JVM socket I/O (even to localhost), which would otherwise make the
     * download engines untestable here. Everything above the socket —
     * redirects, ranges, chunking, HLS, AES — is the shipped code either way.
     */
    public interface ConnectionFactory {
        HttpURLConnection open(URL url) throws IOException;
    }

    private static final ConnectionFactory REAL_FACTORY = new ConnectionFactory() {
        @Override public HttpURLConnection open(URL url) throws IOException {
            return (HttpURLConnection) url.openConnection();
        }
    };

    private static ConnectionFactory connectionFactory = REAL_FACTORY;

    public static void setConnectionFactory(ConnectionFactory factory) {
        connectionFactory = factory == null ? REAL_FACTORY : factory;
    }

    // ---------------------------------------------------------------- HTTP

    public static final class Response {
        public HttpURLConnection conn;
        public int code;
        public InputStream in;
        public long contentLength = -1;
        public String contentRange; // raw header, may be null

        public void close() {
            try { if (in != null) in.close(); } catch (Exception ignored) {}
            try { if (conn != null) conn.disconnect(); } catch (Exception ignored) {}
        }
    }

    /**
     * GET with manual redirect following (so Referer/Cookie/UA survive
     * cross-host redirects). rangeStart/rangeEnd inclusive; -1 = no Range.
     */
    public static Response get(String url, Map<String, String> headers,
                               long rangeStart, long rangeEnd) throws IOException {
        String current = url;
        for (int hop = 0; hop <= 6; hop++) {
            HttpURLConnection conn = connectionFactory.open(new URL(current));
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getValue() != null && !e.getValue().isEmpty()) {
                        conn.setRequestProperty(e.getKey(), e.getValue());
                    }
                }
            }
            if (rangeStart >= 0) {
                conn.setRequestProperty("Range", "bytes=" + rangeStart + "-"
                        + (rangeEnd >= 0 ? String.valueOf(rangeEnd) : ""));
            }
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null) throw new IOException("Redirect without Location");
                current = Hls.resolve(current, location);
                continue;
            }
            Response r = new Response();
            r.conn = conn;
            r.code = code;
            r.contentLength = conn.getContentLengthLong();
            r.contentRange = conn.getHeaderField("Content-Range");
            if (code >= 200 && code < 300) {
                InputStream in = conn.getInputStream();
                String enc = conn.getContentEncoding();
                if (enc != null && enc.toLowerCase().contains("gzip")) {
                    in = new GZIPInputStream(in);
                }
                r.in = in;
            }
            return r;
        }
        throw new IOException("Too many redirects");
    }

    public static String fetchText(String url, Map<String, String> headers) throws IOException {
        Response r = get(url, headers, -1, -1);
        try {
            if (r.code < 200 || r.code >= 300) throw new IOException("HTTP " + r.code);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = r.in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 8 * 1024 * 1024) throw new IOException("Playlist too large");
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            r.close();
        }
    }

    public static byte[] fetchBytes(String url, Map<String, String> headers) throws IOException {
        Response r = get(url, headers, -1, -1);
        try {
            if (r.code < 200 || r.code >= 300) throw new IOException("HTTP " + r.code);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = r.in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            r.close();
        }
    }

    /** Total size from a "bytes start-end/total" Content-Range header, or -1. */
    static long totalFromContentRange(String cr) {
        if (cr == null) return -1;
        int slash = cr.lastIndexOf('/');
        if (slash < 0) return -1;
        try {
            return Long.parseLong(cr.substring(slash + 1).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // ------------------------------------------------------------- Direct

    /** Mutable, persistable state for a direct-file download. */
    public static final class DirectState {
        public long total = -1;
        public int chunkCount = 0;      // 0 = not probed yet, 1 = single stream
        public long[] chunkDone;        // bytes completed per chunk

        public long downloaded() {
            if (chunkDone == null) return 0;
            long sum = 0;
            for (long v : chunkDone) sum += v;
            return sum;
        }

        public long chunkStart(int i) {
            return total * i / chunkCount;
        }

        public long chunkEnd(int i) { // exclusive
            return total * (i + 1) / chunkCount;
        }
    }

    private static final int MAX_CHUNKS = 4;
    private static final long MIN_CHUNKED_SIZE = 4L * 1024 * 1024;

    /**
     * Download (or resume) a direct file into {@code temp}. Multi-connection
     * when the server honours Range and the file is big enough, otherwise a
     * single resumable stream. Throws StoppedException on pause/cancel.
     */
    public static void downloadDirect(String url, Map<String, String> headers, File temp,
                                      DirectState state, Control control,
                                      Progress progress) throws IOException {
        if (state.chunkCount == 0) {
            probe(url, headers, state);
            if (progress != null) {
                progress.onProgress(state.downloaded(), state.total, -1, -1);
            }
        }
        if (state.chunkCount <= 1) {
            downloadSingle(url, headers, temp, state, control, progress);
        } else {
            downloadChunked(url, headers, temp, state, control, progress);
        }
    }

    private static void probe(String url, Map<String, String> headers,
                              DirectState state) throws IOException {
        Response r = get(url, headers, 0, 0);
        try {
            if (r.code == 206) {
                long total = totalFromContentRange(r.contentRange);
                if (total > 0) {
                    state.total = total;
                    state.chunkCount = total >= MIN_CHUNKED_SIZE ? MAX_CHUNKS : 1;
                } else {
                    state.chunkCount = 1;
                }
            } else if (r.code >= 200 && r.code < 300) {
                // Server ignored Range.
                state.total = r.contentLength;
                state.chunkCount = 1;
            } else if (r.code == 400 || r.code == 403 || r.code == 405 || r.code == 416) {
                // Some servers reject the 1-byte range probe but serve a
                // plain GET fine. Fall back to single-stream and let that
                // attempt surface the real error if it also fails.
                state.chunkCount = 1;
            } else {
                throw new IOException("HTTP " + r.code);
            }
        } finally {
            r.close();
        }
        if (state.chunkDone == null || state.chunkDone.length != state.chunkCount) {
            state.chunkDone = new long[state.chunkCount];
        }
    }

    private static void downloadSingle(String url, Map<String, String> headers, File temp,
                                       DirectState state, Control control,
                                       Progress progress) throws IOException {
        if (state.chunkDone == null || state.chunkDone.length != 1) {
            state.chunkDone = new long[1];
        }
        IOException lastError = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            if (control.shouldStop()) throw new StoppedException();
            long done = state.chunkDone[0];
            if (!temp.exists() && done > 0) {
                done = 0;
                state.chunkDone[0] = 0;
            }
            Response r = null;
            RandomAccessFile raf = null;
            try {
                r = get(url, headers, done > 0 ? done : -1, -1);
                if (done > 0 && r.code == 200) {
                    // Server ignored our resume offset: start over with this stream.
                    done = 0;
                    state.chunkDone[0] = 0;
                    if (r.contentLength > 0) state.total = r.contentLength;
                } else if (r.code == 416 && state.total > 0 && done >= state.total) {
                    return; // already complete
                } else if (r.code < 200 || r.code >= 300) {
                    throw new IOException("HTTP " + r.code);
                } else if (done == 0 && r.contentLength > 0 && state.total <= 0) {
                    state.total = r.contentLength;
                }
                raf = new RandomAccessFile(temp, "rw");
                raf.setLength(done);
                raf.seek(done);
                byte[] buf = new byte[65536];
                int n;
                long lastReport = 0;
                while ((n = r.in.read(buf)) > 0) {
                    if (control.shouldStop()) throw new StoppedException();
                    raf.write(buf, 0, n);
                    done += n;
                    state.chunkDone[0] = done;
                    long now = System.currentTimeMillis();
                    if (progress != null && now - lastReport > 250) {
                        lastReport = now;
                        progress.onProgress(done, state.total, -1, -1);
                    }
                }
                if (progress != null) progress.onProgress(done, state.total, -1, -1);
                if (state.total > 0 && done < state.total) {
                    throw new IOException("Connection closed early (" + done + "/" + state.total + ")");
                }
                return;
            } catch (StoppedException e) {
                throw e;
            } catch (IOException e) {
                lastError = e;
                sleepQuietly(1000L * (attempt + 1));
            } finally {
                if (raf != null) try { raf.close(); } catch (Exception ignored) {}
                if (r != null) r.close();
            }
        }
        throw lastError != null ? lastError : new IOException("Download failed");
    }

    private static void downloadChunked(final String url, final Map<String, String> headers,
                                        final File temp, final DirectState state,
                                        final Control control,
                                        final Progress progress) throws IOException {
        // Pre-size the file so each chunk can write at its own offset.
        RandomAccessFile raf = new RandomAccessFile(temp, "rw");
        try {
            if (raf.length() != state.total) raf.setLength(state.total);
        } finally {
            raf.close();
        }
        final IOException[] failure = new IOException[1];
        final Object lock = new Object();
        Thread[] threads = new Thread[state.chunkCount];
        for (int i = 0; i < state.chunkCount; i++) {
            final int idx = i;
            threads[i] = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        downloadChunk(url, headers, temp, state, idx, control, progress, lock);
                    } catch (StoppedException e) {
                        // pause/cancel: not a failure
                    } catch (IOException e) {
                        synchronized (lock) {
                            if (failure[0] == null) failure[0] = e;
                        }
                    }
                }
            }, "nightdl-chunk-" + i);
            threads[i].start();
        }
        for (Thread t : threads) {
            try {
                t.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new StoppedException();
            }
        }
        if (control.shouldStop()) throw new StoppedException();
        if (failure[0] != null) throw failure[0];
        if (state.downloaded() < state.total) {
            throw new IOException("Incomplete: " + state.downloaded() + "/" + state.total);
        }
    }

    private static void downloadChunk(String url, Map<String, String> headers, File temp,
                                      DirectState state, int idx, Control control,
                                      Progress progress, Object lock) throws IOException {
        long start = state.chunkStart(idx);
        long endExclusive = state.chunkEnd(idx);
        IOException lastError = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            if (control.shouldStop()) throw new StoppedException();
            long done = state.chunkDone[idx];
            if (start + done >= endExclusive) return;
            Response r = null;
            RandomAccessFile raf = null;
            try {
                r = get(url, headers, start + done, endExclusive - 1);
                if (r.code != 206) throw new IOException("HTTP " + r.code + " (range not honoured)");
                raf = new RandomAccessFile(temp, "rw");
                raf.seek(start + done);
                byte[] buf = new byte[65536];
                int n;
                long lastReport = 0;
                while ((n = r.in.read(buf)) > 0) {
                    if (control.shouldStop()) throw new StoppedException();
                    // Never write past this chunk's boundary.
                    long remaining = endExclusive - (start + done);
                    int write = (int) Math.min(n, remaining);
                    if (write > 0) {
                        raf.write(buf, 0, write);
                        done += write;
                        state.chunkDone[idx] = done;
                    }
                    long now = System.currentTimeMillis();
                    if (progress != null && now - lastReport > 250) {
                        lastReport = now;
                        long totalDone;
                        synchronized (lock) { totalDone = state.downloaded(); }
                        progress.onProgress(totalDone, state.total, -1, -1);
                    }
                    if (start + done >= endExclusive) break;
                }
                if (start + done >= endExclusive) {
                    if (progress != null) {
                        long totalDone;
                        synchronized (lock) { totalDone = state.downloaded(); }
                        progress.onProgress(totalDone, state.total, -1, -1);
                    }
                    return;
                }
                throw new IOException("Chunk connection closed early");
            } catch (StoppedException e) {
                throw e;
            } catch (IOException e) {
                lastError = e;
                sleepQuietly(1000L * (attempt + 1));
            } finally {
                if (raf != null) try { raf.close(); } catch (Exception ignored) {}
                if (r != null) r.close();
            }
        }
        throw lastError != null ? lastError : new IOException("Chunk download failed");
    }

    // ---------------------------------------------------------------- HLS

    /** Mutable, persistable state for an HLS download. */
    public static final class HlsState {
        public int doneSegments = 0;
        public int totalSegments = 0;
        public long mergedBytes = 0;    // bytes of finished segments (+init) in temp
        public boolean initWritten = false;
        public boolean fmp4 = false;
        public boolean live = false;    // no EXT-X-ENDLIST: snapshot of listed segments
    }

    /**
     * Download (or resume) an HLS media playlist, merging segments into
     * {@code temp}. If handed a master playlist, the highest-bandwidth
     * variant is used. Segments are fetched sequentially (order is then
     * trivially preserved); resume granularity is one segment.
     */
    public static void downloadHls(String playlistUrl, Map<String, String> headers, File temp,
                                   HlsState state, Control control,
                                   Progress progress) throws IOException {
        String text = fetchText(playlistUrl, headers);
        Hls.Playlist pl = Hls.parse(text, playlistUrl);
        if (pl.isMaster) {
            if (pl.variants.isEmpty()) throw new IOException("Empty master playlist");
            Hls.Variant best = pl.variants.get(0);
            for (Hls.Variant v : pl.variants) {
                if (v.bandwidth > best.bandwidth) best = v;
            }
            text = fetchText(best.url, headers);
            pl = Hls.parse(text, best.url);
            playlistUrl = best.url;
        }
        if (pl.segments.isEmpty()) throw new IOException("No segments in playlist");
        state.totalSegments = pl.segments.size();
        state.fmp4 = pl.isFmp4();
        state.live = !pl.hasEndList;

        Map<String, byte[]> keyCache = new HashMap<>();
        RandomAccessFile raf = new RandomAccessFile(temp, "rw");
        try {
            // Drop any partial segment left by a pause/crash mid-segment.
            raf.setLength(state.mergedBytes);
            raf.seek(state.mergedBytes);

            if (pl.mapUri != null && !state.initWritten) {
                if (control.shouldStop()) throw new StoppedException();
                long written = copySegment(pl.mapUri, headers,
                        pl.mapByteRangeOffset, pl.mapByteRangeLength,
                        null, null, raf, control);
                state.mergedBytes += written;
                state.initWritten = true;
                reportHls(progress, state);
            }

            for (int i = state.doneSegments; i < pl.segments.size(); i++) {
                if (control.shouldStop()) throw new StoppedException();
                Hls.Segment seg = pl.segments.get(i);
                byte[] keyBytes = null;
                byte[] iv = null;
                if (seg.key != null && seg.key.method != null
                        && !"NONE".equalsIgnoreCase(seg.key.method)) {
                    if (!"AES-128".equalsIgnoreCase(seg.key.method)) {
                        throw new IOException("Unsupported HLS encryption: " + seg.key.method);
                    }
                    keyBytes = keyCache.get(seg.key.uri);
                    if (keyBytes == null) {
                        keyBytes = fetchBytes(seg.key.uri, headers);
                        if (keyBytes.length != 16) {
                            throw new IOException("Bad AES-128 key length: " + keyBytes.length);
                        }
                        keyCache.put(seg.key.uri, keyBytes);
                    }
                    iv = seg.key.iv != null ? seg.key.iv : Hls.ivFromSequence(seg.sequence);
                }
                long segmentStart = state.mergedBytes;
                IOException lastError = null;
                boolean ok = false;
                for (int attempt = 0; attempt < 4 && !ok; attempt++) {
                    try {
                        raf.setLength(segmentStart);
                        raf.seek(segmentStart);
                        long written = copySegment(seg.url, headers,
                                seg.byteRangeOffset, seg.byteRangeLength,
                                keyBytes, iv, raf, control);
                        state.mergedBytes = segmentStart + written;
                        ok = true;
                    } catch (StoppedException e) {
                        raf.setLength(segmentStart);
                        throw e;
                    } catch (IOException e) {
                        lastError = e;
                        sleepQuietly(1000L * (attempt + 1));
                    }
                }
                if (!ok) throw lastError != null ? lastError : new IOException("Segment failed");
                state.doneSegments = i + 1;
                reportHls(progress, state);
            }
        } finally {
            try { raf.close(); } catch (Exception ignored) {}
        }
    }

    private static void reportHls(Progress progress, HlsState state) {
        if (progress != null) {
            progress.onProgress(state.mergedBytes, -1,
                    state.doneSegments, state.totalSegments);
        }
    }

    /** Stream one segment (optionally AES-128 decrypted) into raf at its position. */
    private static long copySegment(String url, Map<String, String> headers,
                                    long byteRangeOffset, long byteRangeLength,
                                    byte[] keyBytes, byte[] iv,
                                    RandomAccessFile raf, Control control) throws IOException {
        long rangeStart = byteRangeLength > 0 && byteRangeOffset >= 0 ? byteRangeOffset : -1;
        long rangeEnd = rangeStart >= 0 ? byteRangeOffset + byteRangeLength - 1 : -1;
        Response r = get(url, headers, rangeStart, rangeEnd);
        try {
            if (r.code < 200 || r.code >= 300) throw new IOException("HTTP " + r.code);
            InputStream in = r.in;
            if (keyBytes != null) {
                try {
                    Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
                    cipher.init(Cipher.DECRYPT_MODE,
                            new SecretKeySpec(keyBytes, "AES"), new IvParameterSpec(iv));
                    in = new CipherInputStream(in, cipher);
                } catch (Exception e) {
                    throw new IOException("AES init failed: " + e.getMessage());
                }
            }
            byte[] buf = new byte[65536];
            long written = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                if (control.shouldStop()) throw new StoppedException();
                raf.write(buf, 0, n);
                written += n;
            }
            return written;
        } finally {
            r.close();
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Read a text resource line-wise (helper kept for tests/tools). */
    public static String readAll(InputStream in) throws IOException {
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) sb.append(line).append('\n');
        return sb.toString();
    }
}
