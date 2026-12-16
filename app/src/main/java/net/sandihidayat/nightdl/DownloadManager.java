package net.sandihidayat.nightdl;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Owns the task list and the worker pool (max 2 concurrent downloads).
 * Downloads land in an internal temp file first (enables chunking/resume),
 * then are copied into the user-chosen SAF folder on completion.
 */
public final class DownloadManager {
    private static DownloadManager instance;

    public static synchronized DownloadManager get(Context ctx) {
        if (instance == null) instance = new DownloadManager(ctx.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final List<Task> tasks = new ArrayList<>();
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final List<Runnable> listeners = new ArrayList<>();
    private long lastSaveAt = 0;

    private DownloadManager(Context app) {
        this.app = app;
        tasks.addAll(Store.loadTasks(app));
        // Clean orphan temp files (e.g. task deleted while running).
        try {
            File dir = new File(app.getFilesDir(), "tmp");
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) {
                    boolean known = false;
                    for (Task t : tasks) {
                        if (f.getName().equals(t.id + ".part")) { known = true; break; }
                    }
                    if (!known) f.delete();
                }
            }
        } catch (Exception ignored) {
        }
    }

    public synchronized List<Task> tasks() {
        return new ArrayList<>(tasks);
    }

    public void addListener(Runnable r) {
        synchronized (listeners) { listeners.add(r); }
    }

    public void removeListener(Runnable r) {
        synchronized (listeners) { listeners.remove(r); }
    }

    private void notifyListeners() {
        List<Runnable> copy;
        synchronized (listeners) { copy = new ArrayList<>(listeners); }
        for (Runnable r : copy) r.run();
    }

    public synchronized boolean hasActive() {
        for (Task t : tasks) if (t.isActive()) return true;
        return false;
    }

    public File tempFile(Task t) {
        File dir = new File(app.getFilesDir(), "tmp");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, t.id + ".part");
    }

    public Task enqueue(String url, String fileName, boolean hls,
                        String referer, String userAgent, String cookie) {
        Task t = new Task();
        t.id = UUID.randomUUID().toString();
        t.url = url;
        t.fileName = fileName;
        t.hls = hls;
        t.referer = referer;
        t.userAgent = userAgent;
        t.cookie = cookie;
        t.createdAt = System.currentTimeMillis();
        t.status = Task.QUEUED;
        synchronized (this) { tasks.add(0, t); }
        persist(true);
        startService();
        pool.execute(new Runnable() {
            @Override public void run() { runTask(t); }
        });
        notifyListeners();
        return t;
    }

    public void pause(Task t) {
        t.stopRequested = true;
        // Worker flips status to PAUSED when it notices; queued tasks flip now.
        synchronized (this) {
            if (Task.QUEUED.equals(t.status)) t.status = Task.PAUSED;
        }
        persist(true);
        notifyListeners();
    }

    public void resume(Task t) {
        // If a worker is still winding down from a pause, just un-stop it
        // instead of running two workers on the same task.
        if (t.workerActive) {
            // Let the current worker stop first, then it re-queues itself.
            t.resumePending = true;
            t.error = null;
            synchronized (this) { t.status = Task.QUEUED; }
            persist(true);
            notifyListeners();
            return;
        }
        t.stopRequested = false;
        t.error = null;
        synchronized (this) { t.status = Task.QUEUED; }
        persist(true);
        startService();
        pool.execute(new Runnable() {
            @Override public void run() { runTask(t); }
        });
        notifyListeners();
    }

    public void cancel(Task t) {
        t.stopRequested = true;
        synchronized (this) {
            if (!Task.RUNNING.equals(t.status)) {
                t.status = Task.CANCELLED;
                deleteTemp(t);
            }
            // If running, the worker sees stopRequested and we mark it below
            // via the cancelled flag check in runTask's finally path.
            t.error = "cancelled";
        }
        persist(true);
        notifyListeners();
    }

    public void delete(Task t) {
        t.stopRequested = true;
        synchronized (this) { tasks.remove(t); }
        deleteTemp(t);
        persist(true);
        notifyListeners();
    }

    private void deleteTemp(Task t) {
        try {
            File f = tempFile(t);
            if (f.exists()) f.delete();
        } catch (Exception ignored) {}
    }

    private void startService() {
        try {
            Intent i = new Intent(app, DownloadService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                app.startForegroundService(i);
            } else {
                app.startService(i);
            }
        } catch (Exception ignored) {
            // Foreground-service start can be refused from background on newer
            // Android; the download itself still runs in this process.
        }
    }

    private synchronized void persist(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastSaveAt < 2000) return;
        lastSaveAt = now;
        Store.saveTasks(app, new ArrayList<>(tasks));
    }

    // ------------------------------------------------------------ worker

    private void runTask(final Task t) {
        synchronized (this) {
            if (t.workerActive) return; // duplicate enqueue guard
            t.workerActive = true;
            if (t.stopRequested) { // paused/cancelled while queued
                t.workerActive = false;
                finishStopped(t);
                return;
            }
            t.status = Task.RUNNING;
        }
        persist(true);
        notifyListeners();
        DownloadService.refresh(app);

        Map<String, String> headers = new HashMap<>();
        if (t.userAgent != null) headers.put("User-Agent", t.userAgent);
        if (t.referer != null) headers.put("Referer", t.referer);
        if (t.cookie != null) headers.put("Cookie", t.cookie);

        final long[] lastBytes = {t.downloadedBytes()};
        final long[] lastTime = {System.currentTimeMillis()};
        Core.Progress progress = new Core.Progress() {
            @Override
            public void onProgress(long downloaded, long total,
                                   int doneSegments, int totalSegments) {
                long now = System.currentTimeMillis();
                if (now - lastTime[0] >= 500) {
                    long delta = downloaded - lastBytes[0];
                    if (delta >= 0) {
                        t.speedBps = delta * 1000 / Math.max(1, now - lastTime[0]);
                    }
                    lastBytes[0] = downloaded;
                    lastTime[0] = now;
                }
                persist(false);
                notifyListeners();
                DownloadService.refresh(app);
            }
        };
        Core.Control control = new Core.Control() {
            @Override public boolean shouldStop() { return t.stopRequested; }
        };

        try {
            File temp = tempFile(t);
            if (!t.downloadComplete) {
                if (t.hls) {
                    Core.HlsState state = new Core.HlsState();
                    state.doneSegments = t.doneSegments;
                    state.totalSegments = t.totalSegments;
                    state.mergedBytes = t.mergedBytes;
                    state.initWritten = t.initWritten;
                    state.fmp4 = t.fmp4;
                    state.live = t.live;
                    if (!temp.exists() && state.mergedBytes > 0) {
                        // Temp vanished (storage cleared): restart HLS cleanly.
                        state.doneSegments = 0;
                        state.mergedBytes = 0;
                        state.initWritten = false;
                    }
                    try {
                        Core.downloadHls(t.url, headers, temp, state, control, progress);
                    } finally {
                        t.doneSegments = state.doneSegments;
                        t.totalSegments = state.totalSegments;
                        t.mergedBytes = state.mergedBytes;
                        t.initWritten = state.initWritten;
                        t.fmp4 = state.fmp4;
                        t.live = state.live;
                    }
                    // fMP4 HLS merges to .mp4, TS HLS to .ts.
                    t.fileName = Util.ensureExtension(t.fileName, t.fmp4 ? ".mp4" : ".ts");
                } else {
                    Core.DirectState state = new Core.DirectState();
                    state.total = t.totalBytes;
                    state.chunkCount = t.chunkCount;
                    state.chunkDone = t.chunkDone;
                    if (!temp.exists() && state.downloaded() > 0) {
                        state.chunkDone = new long[Math.max(1, state.chunkCount)];
                        if (state.chunkCount == 0) state.chunkDone = null;
                    }
                    try {
                        Core.downloadDirect(t.url, headers, temp, state, control, progress);
                    } finally {
                        t.totalBytes = state.total;
                        t.chunkCount = state.chunkCount;
                        t.chunkDone = state.chunkDone;
                    }
                }
                t.downloadComplete = true;
                persist(true);
            }
            copyToFolder(t, temp);
            synchronized (this) {
                t.status = Task.COMPLETED;
                t.error = null;
                t.speedBps = 0;
            }
            deleteTemp(t);
        } catch (Core.StoppedException e) {
            finishStopped(t);
        } catch (Exception e) {
            synchronized (this) {
                if (t.stopRequested) {
                    finishStoppedLocked(t);
                } else {
                    t.status = Task.FAILED;
                    t.error = e.getMessage() != null ? e.getMessage() : e.toString();
                    t.speedBps = 0;
                }
            }
        }
        t.workerActive = false;
        persist(true);
        notifyListeners();
        DownloadService.refresh(app);
        if (t.resumePending) {
            t.resumePending = false;
            resume(t);
        }
    }

    private void finishStopped(Task t) {
        synchronized (this) { finishStoppedLocked(t); }
        persist(true);
        notifyListeners();
        DownloadService.refresh(app);
    }

    /** Caller must hold the lock. "cancelled" error marker distinguishes cancel from pause. */
    private void finishStoppedLocked(Task t) {
        t.speedBps = 0;
        if ("cancelled".equals(t.error)) {
            t.status = Task.CANCELLED;
            t.error = null;
            deleteTemp(t);
            // Reset partial state so Retry starts fresh.
            t.downloadComplete = false;
            t.chunkDone = null;
            t.chunkCount = 0;
            t.totalBytes = -1;
            t.doneSegments = 0;
            t.mergedBytes = 0;
            t.initWritten = false;
        } else {
            t.status = Task.PAUSED;
        }
    }

    /** Copy the finished temp file into the chosen SAF folder. */
    private void copyToFolder(Task t, File temp) throws Exception {
        String folder = Store.folderUri(app);
        if (folder == null) throw new Exception("No save folder chosen");
        Uri treeUri = Uri.parse(folder);
        String parentDocId = DocumentsContract.getTreeDocumentId(treeUri);
        Uri parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId);
        String mime = Util.mimeForExtension(Util.extensionOf(t.fileName));
        Uri docUri = DocumentsContract.createDocument(
                app.getContentResolver(), parentUri, mime, t.fileName);
        if (docUri == null) throw new Exception("Could not create file in save folder");
        OutputStream out = app.getContentResolver().openOutputStream(docUri);
        if (out == null) throw new Exception("Could not open save-folder file");
        FileInputStream in = new FileInputStream(temp);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } finally {
            in.close();
            out.close();
        }
        t.finalUri = docUri.toString();
    }
}
