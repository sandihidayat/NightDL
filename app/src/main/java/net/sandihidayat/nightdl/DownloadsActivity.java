package net.sandihidayat.nightdl;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;

/** Download manager screen: progress, pause/resume/cancel/retry/delete/open. */
public final class DownloadsActivity extends Activity {
    private static final int REQ_FOLDER = 2001;

    private DownloadManager dm;
    private ListView list;
    private TextView empty;
    private TextView folderLabel;
    private Adapter adapter;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable listener;
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            refresh();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dm = DownloadManager.get(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        root.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));

        LinearLayout header = Ui.row(this);
        TextView title = Ui.text(this, "Downloads", 20, Ui.TEXT);
        header.addView(title, Ui.weight(1));
        Button folderBtn = Ui.button(this, "Save folder");
        folderBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickFolder(); }
        });
        header.addView(folderBtn, Ui.wrap());
        root.addView(header);

        folderLabel = Ui.text(this, "", 12, Ui.MUTED);
        folderLabel.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        root.addView(folderLabel);

        empty = Ui.text(this, "No downloads yet.\nBrowse a page and tap Videos (n).", 14, Ui.MUTED);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, Ui.dp(this, 48), 0, 0);
        root.addView(empty);

        list = new ListView(this);
        list.setDivider(null);
        adapter = new Adapter();
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
        updateFolderLabel();
    }

    @Override
    protected void onResume() {
        super.onResume();
        listener = new Runnable() {
            @Override public void run() {
                handler.post(new Runnable() {
                    @Override public void run() { refresh(); }
                });
            }
        };
        dm.addListener(listener);
        handler.post(ticker);
        refresh();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (listener != null) dm.removeListener(listener);
        handler.removeCallbacks(ticker);
    }

    private void refresh() {
        List<Task> tasks = dm.tasks();
        empty.setVisibility(tasks.isEmpty() ? View.VISIBLE : View.GONE);
        list.setVisibility(tasks.isEmpty() ? View.GONE : View.VISIBLE);
        adapter.setTasks(tasks);
    }

    private void updateFolderLabel() {
        String folder = Store.folderUri(this);
        folderLabel.setText(folder == null
                ? "Save folder: not chosen yet"
                : "Save folder: " + Uri.decode(folder));
    }

    void pickFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i, REQ_FOLDER);
    }

    // flags is masked to READ|WRITE below; lint can't prove that through the variable
    @SuppressLint("WrongConstant")
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FOLDER && resultCode == RESULT_OK && data != null
                && data.getData() != null) {
            Uri uri = data.getData();
            int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            try {
                getContentResolver().takePersistableUriPermission(uri, flags);
            } catch (SecurityException ignored) {
            }
            Store.setFolderUri(this, uri.toString());
            updateFolderLabel();
            Toast.makeText(this, "Save folder set", Toast.LENGTH_SHORT).show();
        }
    }

    private void openCompleted(Task t) {
        if (t.finalUri == null) return;
        Intent i = new Intent(Intent.ACTION_VIEW);
        String mime = Util.mimeForExtension(Util.extensionOf(t.fileName));
        i.setDataAndType(Uri.parse(t.finalUri), mime);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "No app found to open this file", Toast.LENGTH_LONG).show();
        }
    }

    private void confirmDelete(final Task t) {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Delete download?")
                .setMessage(t.fileName + "\n\nThe downloaded file in your save folder is kept.")
                .setNegativeButton("Keep", null)
                .setPositiveButton("Delete", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        dm.delete(t);
                        refresh();
                    }
                })
                .show();
    }

    private String statusLine(Task t) {
        StringBuilder sb = new StringBuilder();
        sb.append(t.status.toLowerCase(Locale.US));
        int pct = t.percent();
        if (pct >= 0 && !Task.COMPLETED.equals(t.status)) sb.append("  ·  ").append(pct).append('%');
        if (t.hls && t.totalSegments > 0) {
            sb.append("  ·  ").append(t.doneSegments).append('/').append(t.totalSegments)
                    .append(" segments");
            if (t.live) sb.append(" (live snapshot)");
        }
        sb.append("  ·  ").append(Util.formatBytes(t.downloadedBytes()));
        if (!Task.COMPLETED.equals(t.status)) {
            if (!t.hls && t.totalBytes > 0) {
                sb.append(" / ").append(Util.formatBytes(t.totalBytes));
            } else if (t.hls && t.estBytes > 0) {
                sb.append(" / ~").append(Util.formatBytes(t.estBytes));
            }
        }
        if (Task.RUNNING.equals(t.status) && t.speedBps > 0) {
            sb.append("  ·  ").append(Util.formatSpeed(t.speedBps));
            String eta = Fmt.formatDuration(t.etaSeconds());
            if (!eta.isEmpty()) sb.append("  ·  ").append(eta).append(" left");
        }
        if (t.error != null && !t.error.isEmpty()
                && (Task.FAILED.equals(t.status) || Task.PAUSED.equals(t.status))) {
            sb.append("\n").append(t.error);
        }
        return sb.toString();
    }

    /** Static facts about the video: type, resolution, duration, host. */
    private String infoLine(Task t) {
        StringBuilder sb = new StringBuilder();
        String kind = t.hls ? "HLS" : Util.extensionOf(t.url).replace(".", "").toUpperCase(Locale.US);
        if (!kind.isEmpty()) sb.append(kind);
        if (t.resolution != null && !t.resolution.isEmpty()) {
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(t.resolution);
        }
        String dur = Fmt.formatDuration(t.durationSec);
        if (!dur.isEmpty()) {
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(dur);
        }
        String host = Util.hostOf(t.url);
        if (!host.isEmpty()) {
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(host);
        }
        return sb.toString();
    }

    private final class Adapter extends BaseAdapter {
        private List<Task> tasks;

        void setTasks(List<Task> t) {
            tasks = t;
            notifyDataSetChanged();
        }

        @Override public int getCount() { return tasks == null ? 0 : tasks.size(); }
        @Override public Object getItem(int pos) { return tasks.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            final Task t = tasks.get(pos);
            LinearLayout card = new LinearLayout(DownloadsActivity.this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(Ui.rounded(Ui.SURFACE, Ui.dp(DownloadsActivity.this, 10)));
            card.setPadding(Ui.dp(DownloadsActivity.this, 12), Ui.dp(DownloadsActivity.this, 10),
                    Ui.dp(DownloadsActivity.this, 12), Ui.dp(DownloadsActivity.this, 10));
            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cardLp.bottomMargin = Ui.dp(DownloadsActivity.this, 8);
            card.setLayoutParams(cardLp);

            TextView name = Ui.text(DownloadsActivity.this, t.fileName, 15, Ui.TEXT);
            name.setMaxLines(2);
            card.addView(name);

            String info = infoLine(t);
            if (!info.isEmpty()) {
                TextView infoView = Ui.text(DownloadsActivity.this, info, 12, Ui.ACCENT);
                infoView.setPadding(0, Ui.dp(DownloadsActivity.this, 3), 0, 0);
                card.addView(infoView);
            }

            TextView status = Ui.text(DownloadsActivity.this, statusLine(t), 12, Ui.MUTED);
            status.setPadding(0, Ui.dp(DownloadsActivity.this, 4), 0, Ui.dp(DownloadsActivity.this, 6));
            card.addView(status);

            int pct = t.percent();
            if (t.isActive() || Task.PAUSED.equals(t.status)) {
                ProgressBar bar = new ProgressBar(DownloadsActivity.this, null,
                        android.R.attr.progressBarStyleHorizontal);
                bar.setMax(100);
                if (pct >= 0) {
                    bar.setIndeterminate(false);
                    bar.setProgress(pct);
                } else {
                    bar.setIndeterminate(true);
                }
                card.addView(bar, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(DownloadsActivity.this, 6)));
            }

            LinearLayout buttons = Ui.row(DownloadsActivity.this);
            buttons.setPadding(0, Ui.dp(DownloadsActivity.this, 8), 0, 0);

            if (Task.RUNNING.equals(t.status) || Task.QUEUED.equals(t.status)) {
                buttons.addView(actionButton("Pause", new View.OnClickListener() {
                    @Override public void onClick(View v) { dm.pause(t); refresh(); }
                }));
                buttons.addView(actionButton("Cancel", new View.OnClickListener() {
                    @Override public void onClick(View v) { dm.cancel(t); refresh(); }
                }));
            } else if (Task.PAUSED.equals(t.status) || Task.FAILED.equals(t.status)
                    || Task.CANCELLED.equals(t.status)) {
                String label = Task.PAUSED.equals(t.status) ? "Resume" : "Retry";
                buttons.addView(actionButton(label, new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (Store.folderUri(DownloadsActivity.this) == null) {
                            Toast.makeText(DownloadsActivity.this,
                                    "Choose a save folder first", Toast.LENGTH_LONG).show();
                            pickFolder();
                            return;
                        }
                        dm.resume(t);
                        refresh();
                    }
                }));
                if (Task.PAUSED.equals(t.status)) {
                    buttons.addView(actionButton("Cancel", new View.OnClickListener() {
                        @Override public void onClick(View v) { dm.cancel(t); refresh(); }
                    }));
                }
            }
            if (Task.COMPLETED.equals(t.status)) {
                buttons.addView(actionButton("Open", new View.OnClickListener() {
                    @Override public void onClick(View v) { openCompleted(t); }
                }));
            }
            buttons.addView(actionButton("Delete", new View.OnClickListener() {
                @Override public void onClick(View v) { confirmDelete(t); }
            }));

            card.addView(buttons);
            return card;
        }

        private Button actionButton(String label, View.OnClickListener listener) {
            Button b = Ui.button(DownloadsActivity.this, label);
            b.setOnClickListener(listener);
            LinearLayout.LayoutParams lp = Ui.wrap();
            lp.rightMargin = Ui.dp(DownloadsActivity.this, 8);
            b.setLayoutParams(lp);
            return b;
        }
    }
}
