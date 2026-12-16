#!/usr/bin/env python3
"""Local test server for NightDL core tests: Range files + HLS fixtures.

Usage: server.py <port>
Byte pattern everywhere: byte[i] = (i*31+7) % 251, so the Java harness can
verify content without sharing fixture files.
"""
import subprocess
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


def pattern(n, offset=0):
    return bytes(((i + offset) * 31 + 7) % 251 for i in range(n))


KEY = bytes(range(16))  # 00 01 02 ... 0f


def aes_encrypt(data, iv):
    p = subprocess.run(
        ["openssl", "enc", "-aes-128-cbc", "-K", KEY.hex(), "-iv", iv.hex()],
        input=data, capture_output=True, check=True)
    return p.stdout


# HLS plain segments
SEG0 = pattern(5000, 0)
SEG1 = pattern(3000, 5000)
# AES segments: seg A explicit IV, seg B sequence-derived IV (media seq 42 -> seg index 1 => 43)
AES_PLAIN0 = pattern(4000, 100)
AES_PLAIN1 = pattern(2500, 4100)
IV_EXPLICIT = bytes.fromhex("101112131415161718191a1b1c1d1e1f")
IV_SEQ43 = (43).to_bytes(16, "big")
AES_SEG0 = aes_encrypt(AES_PLAIN0, IV_EXPLICIT)
AES_SEG1 = aes_encrypt(AES_PLAIN1, IV_SEQ43)
# fMP4
INIT = pattern(800, 7)
FSEG0 = pattern(2000, 807)
FSEG1 = pattern(1500, 2807)
# byte-range single file: init = [0,800), seg0 = [800,2800), seg1 = [2800,4300)
BR_FILE = pattern(4300, 7)

FILES = {
    "/file.mp4": pattern(6 * 1024 * 1024),
    "/small.mp4": pattern(100_000),
    "/protected.mp4": pattern(50_000),
    "/hls/high/seg0.ts": SEG0,
    "/hls/high/seg1.ts": SEG1,
    "/hls/low/seg0.ts": pattern(1000),
    "/hls/aes/key.bin": KEY,
    "/hls/aes/a0.ts": AES_SEG0,
    "/hls/aes/a1.ts": AES_SEG1,
    "/hls/fmp4/init.mp4": INIT,
    "/hls/fmp4/s0.m4s": FSEG0,
    "/hls/fmp4/s1.m4s": FSEG1,
    "/hls/br/media.mp4": BR_FILE,
}

PLAYLISTS = {
    "/hls/master.m3u8": """#EXTM3U
#EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=640x360,CODECS="avc1.4d401f,mp4a.40.2"
low/index.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,CODECS="avc1.640028,mp4a.40.2"
high/index.m3u8
""",
    "/hls/high/index.m3u8": """#EXTM3U
#EXT-X-VERSION:3
#EXT-X-TARGETDURATION:6
#EXTINF:6.0,
seg0.ts
#EXTINF:4.0,
seg1.ts
#EXT-X-ENDLIST
""",
    "/hls/low/index.m3u8": """#EXTM3U
#EXT-X-TARGETDURATION:6
#EXTINF:6.0,
seg0.ts
#EXT-X-ENDLIST
""",
    # No ENDLIST here on purpose for the live-snapshot check is separate;
    # this AES playlist is VOD. Media sequence 42.
    "/hls/aes/index.m3u8": """#EXTM3U
#EXT-X-VERSION:3
#EXT-X-MEDIA-SEQUENCE:42
#EXT-X-TARGETDURATION:6
#EXT-X-KEY:METHOD=AES-128,URI="key.bin",IV=0x101112131415161718191a1b1c1d1e1f
#EXTINF:6.0,
a0.ts
#EXT-X-KEY:METHOD=AES-128,URI="key.bin"
#EXTINF:5.0,
a1.ts
#EXT-X-ENDLIST
""",
    "/hls/fmp4/index.m3u8": """#EXTM3U
#EXT-X-VERSION:7
#EXT-X-TARGETDURATION:6
#EXT-X-MAP:URI="init.mp4"
#EXTINF:6.0,
s0.m4s
#EXTINF:5.0,
s1.m4s
#EXT-X-ENDLIST
""",
    "/hls/br/index.m3u8": """#EXTM3U
#EXT-X-VERSION:7
#EXT-X-TARGETDURATION:6
#EXT-X-MAP:URI="media.mp4",BYTERANGE="800@0"
#EXT-X-BYTERANGE:2000@800
#EXTINF:6.0,
media.mp4
#EXT-X-BYTERANGE:1500
#EXTINF:5.0,
media.mp4
#EXT-X-ENDLIST
""",
    "/hls/live/index.m3u8": """#EXTM3U
#EXT-X-TARGETDURATION:6
#EXT-X-MEDIA-SEQUENCE:100
#EXTINF:6.0,
../high/seg0.ts
#EXTINF:4.0,
../high/seg1.ts
""",
}

NORANGE = {"/norange.mp4"}
FILES["/norange.mp4"] = pattern(200_000)


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def do_GET(self):
        path = self.path.split("?")[0]
        if path == "/protected.mp4":
            if "session=abc" not in (self.headers.get("Cookie") or "") \
                    or not self.headers.get("Referer"):
                self.send_response(403)
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
        if path in PLAYLISTS:
            body = PLAYLISTS[path].encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/vnd.apple.mpegurl")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        data = FILES.get(path)
        if data is None:
            self.send_response(404)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        range_header = self.headers.get("Range")
        if range_header and path not in NORANGE:
            spec = range_header.replace("bytes=", "")
            start_s, _, end_s = spec.partition("-")
            start = int(start_s) if start_s else 0
            end = int(end_s) if end_s else len(data) - 1
            end = min(end, len(data) - 1)
            if start > end:
                self.send_response(416)
                self.send_header("Content-Range", f"bytes */{len(data)}")
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            chunk = data[start:end + 1]
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {start}-{end}/{len(data)}")
            self.send_header("Content-Length", str(len(chunk)))
            self.end_headers()
            self.wfile.write(chunk)
            return
        self.send_response(200)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 18765
    ThreadingHTTPServer(("127.0.0.1", port), Handler).serve_forever()
