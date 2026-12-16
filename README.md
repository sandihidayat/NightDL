# NightDL

A lightweight, minimalist Android browser + video download manager (1DM-style).
Paste a page URL, it visits the page, detects the videos on it, and lets you
download the one you want. Night mode everywhere: the app UI is always dark and
visited pages are forced dark. No built-in player — finished downloads open in
whatever player you already use.

- Package `net.sandihidayat.nightdl`, version 0.1.0 (versionCode 1)
- Pure Java, zero dependencies (no AndroidX/Kotlin), minSdk 26 / targetSdk 34
- Debug APK is ~58 KB

## Daily use

1. Open NightDL, paste a URL into the address bar, tap **Go**
   (bare domains work; plain words become a DuckDuckGo search).
2. The **Videos (n)** button shows how many videos were detected on the page.
   If it says 0, press play on the video first, then tap Videos again.
3. Tap **Videos (n)**, pick a video. For HLS streams with multiple qualities,
   pick a quality next. Confirm/edit the filename, tap **Download**.
4. The download runs in the background with a progress notification; you can
   leave the app. Manage it (pause/resume/cancel/retry/delete/open) from the
   **Downloads** screen.

Nothing else needs to stay running — no companion app, terminal, or service.
The foreground download service only exists while a download is active.

## One-time setup

1. Install the APK (allow "install unknown apps" for your file manager if asked).
2. Pick a save folder when prompted (or menu ⋮ → Choose save folder).
   It's remembered; change it anytime. This uses Android's folder picker
   (SAF), so the app needs no broad storage permission.
3. Allow notifications if you want download progress in the shade
   (downloads work without it).

Permissions used: `INTERNET`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`,
`FOREGROUND_SERVICE_DATA_SYNC`. Nothing else.

## What it detects and downloads

- **Detection:** network sniffing (`.mp4/.webm/.mkv/.mov/.m4v/.m3u8/.avi/.flv/.3gp`,
  query strings OK; HLS `.ts/.m4s` segments excluded) plus a DOM scan
  (`<video>`, `<source>`, links, and the page's resource-timing entries),
  re-run on page load, every 3 s, and when you tap Videos. Deduped; reset on
  navigation to a new page (⋮ → Clear detected videos for SPA pages).
- **Headers:** downloads send the page's cookies, `Referer`, and the WebView
  user-agent, so hotlink-protected files work. A Desktop-site UA toggle is in
  the ⋮ menu. Links shared/opened into NightDL (VIEW/SEND intents) load directly.
- **Direct files:** 4-connection chunked download when the server honours
  `Range` and the file is ≥ 4 MB, otherwise a single resumable stream.
  Pause/resume survives app restarts (state + partial file are persisted).
- **HLS (.m3u8):** master playlists offer a quality picker
  (resolution/bandwidth). Media playlists support relative URLs,
  `EXT-X-MAP` init segments (fMP4 → merged `.mp4`, otherwise `.ts`),
  `EXT-X-BYTERANGE`, and AES-128 keys (explicit IV or media-sequence IV).
  Segments download sequentially; pause/resume works at segment granularity.
  Live playlists (no `EXT-X-ENDLIST`) download the currently listed segments
  as a snapshot, labelled "(live snapshot)" in the Downloads list.
- **Save flow:** downloads land in an internal temp file first (enables
  chunking/resume), then are copied into your chosen folder on completion.
  If the folder becomes unavailable, the task fails but keeps the finished
  temp file — fix the folder and tap Retry to just re-copy.
- Max 2 downloads run at once; the rest queue. Each chunk/segment retries
  automatically on connection drops.
- A crash catcher saves `last_crash.txt` and shows it on next launch.

## Known limits

- **DRM** video (Netflix etc.) and **blob/MSE-only** streams with no
  underlying file or playlist cannot be downloaded this way.
- **SAMPLE-AES** HLS encryption is not supported (AES-128 is); it fails with
  a clear error.
- Detection needs a recognisable video URL: extensionless CDN URLs that only
  reveal themselves via `Content-Type` won't be listed unless the page's
  `<video>`/`<source>` or a download prompt exposes them.
- HLS segments are fetched sequentially, not in parallel.
- If the save folder already contains the same filename, Android may rename
  the new file (e.g. `name (1).mp4`); the Downloads entry still opens the
  right file.
- Cookies for in-progress tasks are stored in the app's private storage so
  resume works after a restart.

## Rebuild

Toolchain (as used here): JDK 17, Gradle 8.7, Android SDK platform 34 +
build-tools 34.0.0, AGP 8.5.2, no dependencies.

In this workspace/VM (Java networking is disrupted here, so Gradle resolves
from the curl-populated local Maven repo in `settings.gradle.kts`, and the
build must run in-process — no `org.gradle.jvmargs`, matching `GRADLE_OPTS`):

```sh
cd ~/workspace/nightdl-android
export JAVA_HOME=~/workspace/android-dev/jdk
export GRADLE_OPTS="-Xmx3g -Dfile.encoding=UTF-8"
export GRADLE_USER_HOME=/root/.gradle
~/workspace/android-dev/gradle/gradle-8.7/bin/gradle assembleDebug --offline --no-daemon
# APK: app/build/outputs/apk/debug/app-debug.apk
```

On a normal machine, plain `./gradlew assembleDebug` (or any Gradle 8.7 +
AGP 8.5.2 setup) works; the local-repo line in `settings.gradle.kts` can be
removed. `local.properties` points at this VM's SDK path — adjust as needed.

## Tests

`tests/` holds a JVM harness for the pure-Java core (`Util`, `Hls`, `Core` —
no Android imports). It covers URL detection, filename sanitising, playlist
parsing (master/variants, AES-128 explicit + sequence IV, `EXT-X-MAP`,
byte-ranges), chunked + single-stream downloads, pause/resume, cookie/referer
hotlink protection, and HLS merging (plain, AES-128, fMP4, byte-range, live
snapshot) — 48 checks.

Because this VM resets all JVM socket I/O (even localhost), the harness runs
the shipped download code against `tests/FakeTransport.java`, an in-JVM fake
HTTP transport with the same fixtures. `tests/server.py` serves the identical
fixtures over real HTTP for use on a normal machine.

```sh
export JAVA_HOME=~/workspace/android-dev/jdk PATH=$JAVA_HOME/bin:$PATH
mkdir -p /tmp/nightdl-test/classes
javac -encoding UTF-8 -d /tmp/nightdl-test/classes \
  app/src/main/java/net/sandihidayat/nightdl/{Util,Hls,Core}.java \
  tests/FakeTransport.java tests/TestMain.java
java -cp /tmp/nightdl-test/classes TestMain http://test.local
```
