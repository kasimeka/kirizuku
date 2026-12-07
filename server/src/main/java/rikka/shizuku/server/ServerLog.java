package rikka.shizuku.server;

import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * The server's start-up account in the starter's log file, so the manager can tell a server that never ran from one
 * that failed to hand over the binder. Best effort.
 */
public final class ServerLog {

    private static final String TAG = "ShizukuServerLog";

    /** Media first, where another process may write; the data one includes `files`, as the starter writes. */
    private static final String[] DIRECTORIES = {
            "/storage/emulated/0/Android/media/%s",
            "/storage/emulated/0/Android/data/%s/files",
    };

    private static File file;

    private static boolean writeFailed;

    private static final long STARTED_AT = SystemClock.uptimeMillis();

    private ServerLog() {
    }

    /** Milliseconds since main. */
    public static void phase(@NonNull String what) {
        mark("+" + (SystemClock.uptimeMillis() - STARTED_AT) + " ms " + what);
    }

    /** Logcat always: before the first unlock the file cannot be written, and is retried at the next line. */
    public static void mark(@NonNull String message) {
        Log.i(TAG, message);

        try {
            File target = target();
            if (target == null) {
                return;
            }

            try (FileWriter writer = new FileWriter(target, true)) {
                writer.write(new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
                        .format(new Date()) + " server(" + Process.myPid() + "): " + message + "\n");
            }
            writeFailed = false;
        } catch (Throwable tr) {
            if (!writeFailed) {
                writeFailed = true;
                Log.w(TAG, "Couldn't append to the manager's log; will try again", tr);
            }
        }
    }

    /** Only a reached file is remembered: locked storage now may be unlocked later. */
    @Nullable
    private static synchronized File target() {
        if (file != null) {
            return file;
        }

        String pkg = ShizukuService.MANAGER_APPLICATION_ID;
        if (pkg == null || pkg.isEmpty()) {
            return null;
        }

        for (String directory : DIRECTORIES) {
            File existing = new File(String.format(Locale.US, directory, pkg), "starter.log");
            if (existing.isFile()) {
                file = existing;
                return file;
            }
        }

        File media = new File(String.format(Locale.US, DIRECTORIES[0], pkg), "starter.log");
        File parent = media.getParentFile();
        if (parent == null) {
            return null;
        }
        //noinspection ResultOfMethodCallIgnored
        parent.mkdirs();
        if (!parent.isDirectory()) {
            return null;
        }
        file = media;
        return file;
    }
}
