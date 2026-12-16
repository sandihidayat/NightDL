package net.sandihidayat.nightdl;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Persistence: tasks as JSON in internal storage, settings in SharedPreferences. */
public final class Store {
    private Store() {}

    private static final String PREFS = "nightdl";
    private static final String KEY_FOLDER = "folderUri";
    private static final String KEY_DESKTOP_UA = "desktopUa";

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String folderUri(Context ctx) {
        return prefs(ctx).getString(KEY_FOLDER, null);
    }

    public static void setFolderUri(Context ctx, String uri) {
        prefs(ctx).edit().putString(KEY_FOLDER, uri).apply();
    }

    public static boolean desktopUa(Context ctx) {
        return prefs(ctx).getBoolean(KEY_DESKTOP_UA, false);
    }

    public static void setDesktopUa(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean(KEY_DESKTOP_UA, v).apply();
    }

    private static File tasksFile(Context ctx) {
        return new File(ctx.getFilesDir(), "tasks.json");
    }

    public static synchronized List<Task> loadTasks(Context ctx) {
        List<Task> tasks = new ArrayList<>();
        File f = tasksFile(ctx);
        if (!f.exists()) return tasks;
        try {
            byte[] data = new byte[(int) f.length()];
            FileInputStream in = new FileInputStream(f);
            int off = 0, n;
            while (off < data.length && (n = in.read(data, off, data.length - off)) > 0) {
                off += n;
            }
            in.close();
            JSONArray arr = new JSONArray(new String(data, 0, off, StandardCharsets.UTF_8));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Task t = Task.fromJson(o);
                // Anything that was mid-flight when the process died is paused.
                if (Task.RUNNING.equals(t.status) || Task.QUEUED.equals(t.status)) {
                    t.status = Task.PAUSED;
                    if (t.error == null) t.error = "Interrupted — tap Resume";
                }
                tasks.add(t);
            }
        } catch (Exception ignored) {
            // Corrupt state file: start clean rather than crash-loop.
        }
        return tasks;
    }

    public static synchronized void saveTasks(Context ctx, List<Task> tasks) {
        try {
            JSONArray arr = new JSONArray();
            for (Task t : tasks) arr.put(t.toJson());
            File tmp = new File(ctx.getFilesDir(), "tasks.json.tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            out.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.getFD().sync();
            out.close();
            if (!tmp.renameTo(tasksFile(ctx))) {
                // Fallback: direct write.
                FileOutputStream direct = new FileOutputStream(tasksFile(ctx));
                direct.write(arr.toString().getBytes(StandardCharsets.UTF_8));
                direct.close();
            }
        } catch (Exception ignored) {
        }
    }
}
