package net.sandihidayat.nightdl;

import android.app.Application;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;

/** Crash catcher: saves the stack trace so the next launch can show it. */
public final class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        final File crashFile = new File(getFilesDir(), "last_crash.txt");
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread thread, Throwable ex) {
                try {
                    StringWriter sw = new StringWriter();
                    ex.printStackTrace(new PrintWriter(sw));
                    FileOutputStream out = new FileOutputStream(crashFile);
                    out.write(sw.toString().getBytes(StandardCharsets.UTF_8));
                    out.close();
                } catch (Exception ignored) {
                }
                if (previous != null) previous.uncaughtException(thread, ex);
            }
        });
    }
}
