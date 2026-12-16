package net.sandihidayat.nightdl;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Foreground service shell: keeps downloads alive + shows progress. */
public final class DownloadService extends Service {
    private static final String CHANNEL = "downloads";
    private static final int NOTIF_ID = 42;
    private static volatile DownloadService instance;
    private long lastNotifyAt = 0;

    /** Ask the running service (if any) to refresh/stop its notification. */
    public static void refresh(Context ctx) {
        DownloadService s = instance;
        if (s != null) s.update();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Video download progress");
            nm.createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        update(true);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private synchronized void update() {
        update(false);
    }

    private synchronized void update(boolean force) {
        DownloadManager dm = DownloadManager.get(this);
        if (!dm.hasActive()) {
            stopForeground(true);
            stopSelf();
            return;
        }
        long now = System.currentTimeMillis();
        if (!force && now - lastNotifyAt < 1000) return;
        lastNotifyAt = now;

        Task current = null;
        int active = 0;
        for (Task t : dm.tasks()) {
            if (t.isActive()) {
                active++;
                if (current == null && Task.RUNNING.equals(t.status)) current = t;
            }
        }
        if (current == null) {
            for (Task t : dm.tasks()) if (t.isActive()) { current = t; break; }
        }

        Intent open = new Intent(this, DownloadsActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String title = current != null ? current.fileName : "Downloading";
        String text;
        int percent = current != null ? current.percent() : -1;
        if (current != null && percent >= 0) {
            text = percent + "%";
            if (current.speedBps > 0) text += "  ·  " + Util.formatSpeed(current.speedBps);
            if (active > 1) text += "  ·  +" + (active - 1) + " more";
        } else {
            text = active + " download" + (active == 1 ? "" : "s") + " in progress";
        }

        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        if (percent >= 0) {
            b.setProgress(100, percent, false);
        } else {
            b.setProgress(0, 0, true);
        }
        Notification notif = b.build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, notif);
        }
    }
}
