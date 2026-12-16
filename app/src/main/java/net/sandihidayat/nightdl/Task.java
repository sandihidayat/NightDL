package net.sandihidayat.nightdl;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One download task. Persisted as JSON so pause/resume survives app restarts. */
public final class Task {
    public static final String QUEUED = "QUEUED";
    public static final String RUNNING = "RUNNING";
    public static final String PAUSED = "PAUSED";
    public static final String COMPLETED = "COMPLETED";
    public static final String FAILED = "FAILED";
    public static final String CANCELLED = "CANCELLED";

    public String id;
    public String url;
    public String fileName;
    public String referer;
    public String userAgent;
    public String cookie;
    public boolean hls;
    public String status = QUEUED;
    public String error;
    public long createdAt;
    public String finalUri;          // SAF uri after completion
    public boolean downloadComplete; // temp file holds the full download, copy pending/done

    // Info gathered when the video was detected (all optional)
    public String resolution;        // e.g. "1280x720"
    public double durationSec;       // 0 = unknown
    public long estBytes = -1;       // expected total size (estimate for HLS), -1 = unknown

    // Direct-file state
    public long totalBytes = -1;
    public int chunkCount = 0;
    public long[] chunkDone;

    // HLS state
    public int doneSegments = 0;
    public int totalSegments = 0;
    public long mergedBytes = 0;
    public boolean initWritten = false;
    public boolean fmp4 = false;
    public boolean live = false;

    // Transient
    public transient long speedBps = 0;
    public transient volatile boolean stopRequested = false;
    public transient volatile boolean workerActive = false;
    public transient volatile boolean resumePending = false;

    public long downloadedBytes() {
        if (hls) return mergedBytes;
        if (chunkDone == null) return 0;
        long sum = 0;
        for (long v : chunkDone) sum += v;
        return sum;
    }

    /** 0..100, or -1 when unknown (HLS before segment count is known). */
    public int percent() {
        if (COMPLETED.equals(status)) return 100;
        if (hls) {
            if (totalSegments <= 0) return -1;
            return (int) (doneSegments * 100L / totalSegments);
        }
        if (totalBytes <= 0) return -1;
        return (int) Math.min(100, downloadedBytes() * 100 / totalBytes);
    }

    /** Best known total size: real for direct files, estimate for HLS, -1 if unknown. */
    public long expectedBytes() {
        if (!hls && totalBytes > 0) return totalBytes;
        return estBytes;
    }

    /** Seconds left at the current speed, or -1 when it can't be told. */
    public long etaSeconds() {
        if (!RUNNING.equals(status) || speedBps <= 0) return -1;
        if (hls && totalSegments > 0 && doneSegments > 0 && downloadedBytes() > 0) {
            long projected = downloadedBytes() * totalSegments / doneSegments;
            long left = projected - downloadedBytes();
            return left <= 0 ? 0 : left / speedBps;
        }
        long total = expectedBytes();
        if (total <= 0) return -1;
        long left = total - downloadedBytes();
        return left <= 0 ? 0 : left / speedBps;
    }

    public boolean isActive() {
        return RUNNING.equals(status) || QUEUED.equals(status);
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("url", url);
        o.put("fileName", fileName);
        o.put("referer", referer == null ? JSONObject.NULL : referer);
        o.put("userAgent", userAgent == null ? JSONObject.NULL : userAgent);
        o.put("cookie", cookie == null ? JSONObject.NULL : cookie);
        o.put("hls", hls);
        o.put("status", status);
        o.put("error", error == null ? JSONObject.NULL : error);
        o.put("createdAt", createdAt);
        o.put("finalUri", finalUri == null ? JSONObject.NULL : finalUri);
        o.put("downloadComplete", downloadComplete);
        o.put("resolution", resolution == null ? JSONObject.NULL : resolution);
        o.put("durationSec", durationSec);
        o.put("estBytes", estBytes);
        o.put("totalBytes", totalBytes);
        o.put("chunkCount", chunkCount);
        JSONArray chunks = new JSONArray();
        if (chunkDone != null) for (long v : chunkDone) chunks.put(v);
        o.put("chunkDone", chunks);
        o.put("doneSegments", doneSegments);
        o.put("totalSegments", totalSegments);
        o.put("mergedBytes", mergedBytes);
        o.put("initWritten", initWritten);
        o.put("fmp4", fmp4);
        o.put("live", live);
        return o;
    }

    public static Task fromJson(JSONObject o) throws JSONException {
        Task t = new Task();
        t.id = o.getString("id");
        t.url = o.getString("url");
        t.fileName = o.optString("fileName", "video");
        t.referer = o.isNull("referer") ? null : o.optString("referer", null);
        t.userAgent = o.isNull("userAgent") ? null : o.optString("userAgent", null);
        t.cookie = o.isNull("cookie") ? null : o.optString("cookie", null);
        t.hls = o.optBoolean("hls", false);
        t.status = o.optString("status", PAUSED);
        t.error = o.isNull("error") ? null : o.optString("error", null);
        t.createdAt = o.optLong("createdAt", 0);
        t.finalUri = o.isNull("finalUri") ? null : o.optString("finalUri", null);
        t.downloadComplete = o.optBoolean("downloadComplete", false);
        t.resolution = o.isNull("resolution") ? null : o.optString("resolution", null);
        t.durationSec = o.optDouble("durationSec", 0);
        t.estBytes = o.optLong("estBytes", -1);
        t.totalBytes = o.optLong("totalBytes", -1);
        t.chunkCount = o.optInt("chunkCount", 0);
        JSONArray chunks = o.optJSONArray("chunkDone");
        if (chunks != null && chunks.length() > 0) {
            t.chunkDone = new long[chunks.length()];
            for (int i = 0; i < chunks.length(); i++) t.chunkDone[i] = chunks.optLong(i, 0);
        }
        t.doneSegments = o.optInt("doneSegments", 0);
        t.totalSegments = o.optInt("totalSegments", 0);
        t.mergedBytes = o.optLong("mergedBytes", 0);
        t.initWritten = o.optBoolean("initWritten", false);
        t.fmp4 = o.optBoolean("fmp4", false);
        t.live = o.optBoolean("live", false);
        return t;
    }
}
