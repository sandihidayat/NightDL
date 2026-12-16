import net.sandihidayat.nightdl.Core;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * In-JVM fake HTTP transport with the same fixtures as tests/server.py
 * (Range files, HLS master/media/AES-128/fMP4/byte-range/live, hotlink
 * protection). Needed because the build VM resets JVM socket I/O.
 * Byte pattern: byte[i] = (i*31+7) % 251.
 */
public final class FakeTransport implements Core.ConnectionFactory {
    private final Map<String, byte[]> files = new HashMap<>();
    private final Map<String, String> playlists = new HashMap<>();

    private static byte[] pattern(int n, int offset) {
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) b[i] = (byte) (((i + offset) * 31 + 7) % 251);
        return b;
    }

    private static final byte[] KEY = new byte[16];
    static {
        for (int i = 0; i < 16; i++) KEY[i] = (byte) i;
    }

    private static byte[] aesEncrypt(byte[] data, byte[] iv) throws Exception {
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY, "AES"), new IvParameterSpec(iv));
        return c.doFinal(data);
    }

    public FakeTransport() throws Exception {
        files.put("/file.mp4", pattern(6 * 1024 * 1024, 0));
        files.put("/small.mp4", pattern(100_000, 0));
        files.put("/norange.mp4", pattern(200_000, 0));
        files.put("/protected.mp4", pattern(50_000, 0));
        files.put("/hls/high/seg0.ts", pattern(5000, 0));
        files.put("/hls/high/seg1.ts", pattern(3000, 5000));
        files.put("/hls/low/seg0.ts", pattern(1000, 0));
        files.put("/hls/aes/key.bin", KEY);
        byte[] ivExplicit = new byte[16];
        for (int i = 0; i < 16; i++) ivExplicit[i] = (byte) (0x10 + i);
        byte[] ivSeq43 = new byte[16];
        ivSeq43[15] = 43;
        files.put("/hls/aes/a0.ts", aesEncrypt(pattern(4000, 100), ivExplicit));
        files.put("/hls/aes/a1.ts", aesEncrypt(pattern(2500, 4100), ivSeq43));
        files.put("/hls/fmp4/init.mp4", pattern(800, 7));
        files.put("/hls/fmp4/s0.m4s", pattern(2000, 807));
        files.put("/hls/fmp4/s1.m4s", pattern(1500, 2807));
        files.put("/hls/br/media.mp4", pattern(4300, 7));

        playlists.put("/hls/master.m3u8",
                "#EXTM3U\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=640x360,CODECS=\"avc1.4d401f,mp4a.40.2\"\n"
                + "low/index.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,CODECS=\"avc1.640028,mp4a.40.2\"\n"
                + "high/index.m3u8\n");
        playlists.put("/hls/high/index.m3u8",
                "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n"
                + "#EXTINF:6.0,\nseg0.ts\n#EXTINF:4.0,\nseg1.ts\n#EXT-X-ENDLIST\n");
        playlists.put("/hls/low/index.m3u8",
                "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\nseg0.ts\n#EXT-X-ENDLIST\n");
        playlists.put("/hls/aes/index.m3u8",
                "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-MEDIA-SEQUENCE:42\n#EXT-X-TARGETDURATION:6\n"
                + "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=0x101112131415161718191a1b1c1d1e1f\n"
                + "#EXTINF:6.0,\na0.ts\n"
                + "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n"
                + "#EXTINF:5.0,\na1.ts\n#EXT-X-ENDLIST\n");
        playlists.put("/hls/fmp4/index.m3u8",
                "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:6\n"
                + "#EXT-X-MAP:URI=\"init.mp4\"\n"
                + "#EXTINF:6.0,\ns0.m4s\n#EXTINF:5.0,\ns1.m4s\n#EXT-X-ENDLIST\n");
        playlists.put("/hls/br/index.m3u8",
                "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:6\n"
                + "#EXT-X-MAP:URI=\"media.mp4\",BYTERANGE=\"800@0\"\n"
                + "#EXT-X-BYTERANGE:2000@800\n#EXTINF:6.0,\nmedia.mp4\n"
                + "#EXT-X-BYTERANGE:1500\n#EXTINF:5.0,\nmedia.mp4\n#EXT-X-ENDLIST\n");
        playlists.put("/hls/live/index.m3u8",
                "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:100\n"
                + "#EXTINF:6.0,\n../high/seg0.ts\n#EXTINF:4.0,\n../high/seg1.ts\n");
    }

    @Override
    public HttpURLConnection open(URL url) {
        return new FakeConnection(url);
    }

    private final class FakeConnection extends HttpURLConnection {
        private byte[] body = new byte[0];
        private final Map<String, String> responseHeaders = new HashMap<>();
        private boolean computed = false;

        FakeConnection(URL url) {
            super(url);
        }

        @Override public void connect() { compute(); }
        @Override public void disconnect() {}
        @Override public boolean usingProxy() { return false; }

        private void compute() {
            if (computed) return;
            computed = true;
            String path = url.getPath();
            if ("/protected.mp4".equals(path)) {
                String cookie = getRequestProperty("Cookie");
                String referer = getRequestProperty("Referer");
                if (cookie == null || !cookie.contains("session=abc") || referer == null) {
                    responseCode = 403;
                    responseHeaders.put("content-length", "0");
                    return;
                }
            }
            if (playlists.containsKey(path)) {
                body = playlists.get(path).getBytes(StandardCharsets.UTF_8);
                responseCode = 200;
                responseHeaders.put("content-length", String.valueOf(body.length));
                return;
            }
            byte[] data = files.get(path);
            if (data == null) {
                responseCode = 404;
                responseHeaders.put("content-length", "0");
                return;
            }
            String range = getRequestProperty("Range");
            if (range != null && !"/norange.mp4".equals(path)) {
                String spec = range.replace("bytes=", "");
                int dash = spec.indexOf('-');
                long start = dash > 0 ? Long.parseLong(spec.substring(0, dash)) : 0;
                long end = dash >= 0 && dash < spec.length() - 1
                        ? Long.parseLong(spec.substring(dash + 1)) : data.length - 1;
                end = Math.min(end, data.length - 1);
                if (start > end) {
                    responseCode = 416;
                    responseHeaders.put("content-range", "bytes */" + data.length);
                    responseHeaders.put("content-length", "0");
                    return;
                }
                body = new byte[(int) (end - start + 1)];
                System.arraycopy(data, (int) start, body, 0, body.length);
                responseCode = 206;
                responseHeaders.put("content-range",
                        "bytes " + start + "-" + end + "/" + data.length);
                responseHeaders.put("content-length", String.valueOf(body.length));
                return;
            }
            body = data;
            responseCode = 200;
            responseHeaders.put("content-length", String.valueOf(body.length));
        }

        @Override
        public int getResponseCode() {
            compute();
            return responseCode;
        }

        @Override
        public InputStream getInputStream() throws IOException {
            compute();
            return new ByteArrayInputStream(body);
        }

        @Override
        public String getHeaderField(String name) {
            compute();
            return responseHeaders.get(name.toLowerCase());
        }
    }
}
