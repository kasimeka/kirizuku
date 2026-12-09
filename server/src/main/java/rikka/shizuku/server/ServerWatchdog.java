package rikka.shizuku.server;

import android.os.Handler;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import android.os.ServiceManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import kirizuku.log.Log;
import kirizuku.log.ServerExit;

/**
 * Watches this process from the inside, and ends it when it has stopped being able to work.
 *
 * System service loss is detected via {@link IBinder#linkToDeath} (zero polling). Main-looper
 * deadlocks are detected by posting an on-demand probe every {@link #PROBE_INTERVAL_MS} and
 * waiting up to {@link #HANG_TIMEOUT_MS} for it to run.
 */
public final class ServerWatchdog {

    /** How long the main thread may fail to run a posted probe before it is considered deadlocked. */
    private static final long HANG_TIMEOUT_MS = 60_000;

    /** Interval between main-looper probes; matches the hang bound to avoid idle wakeup churn. */
    private static final long PROBE_INTERVAL_MS = 60_000;

    /** System services this process holds cached proxies to; if any dies, the server must exit. */
    private static final String[] REQUIRED_SERVICES = {"package", "activity", "user", "appops"};

    /** Grace window after startup before probing the main looper. */
    private static final long STARTUP_GRACE_MS = 30_000;

    private static final IBinder[] WATCHED_BINDERS = new IBinder[REQUIRED_SERVICES.length];
    private static final IBinder.DeathRecipient[] DEATH_RECIPIENTS =
            new IBinder.DeathRecipient[REQUIRED_SERVICES.length];

    private static volatile boolean stopped;
    private static volatile Handler handler;
    private static Thread thread;

    private ServerWatchdog() {
    }

    public static synchronized void start(@NonNull Handler mainHandler) {
        if (thread != null) {
            return;
        }

        handler = mainHandler;
        stopped = false;

        if (!linkRequiredServices()) {
            return;
        }

        thread = new Thread(ServerWatchdog::watch, "server-watchdog");
        thread.setDaemon(true);
        thread.start();
    }

    private static boolean linkRequiredServices() {
        for (int i = 0; i < REQUIRED_SERVICES.length; i++) {
            final String name = REQUIRED_SERVICES[i];
            IBinder binder = ServiceManager.getService(name);
            if (binder == null || !binder.isBinderAlive()) {
                onServiceGone(name, null);
                return false;
            }
            IBinder.DeathRecipient recipient = () -> {
                if (!stopped) {
                    onServiceGone(name, null);
                }
            };
            try {
                binder.linkToDeath(recipient, 0);
            } catch (RemoteException e) {
                onServiceGone(name, e);
                return false;
            }
            WATCHED_BINDERS[i] = binder;
            DEATH_RECIPIENTS[i] = recipient;
        }
        return true;
    }

    private static void watch() {
        try {
            Thread.sleep(STARTUP_GRACE_MS);
        } catch (InterruptedException e) {
            return;
        }

        while (!stopped) {
            try {
                Thread.sleep(PROBE_INTERVAL_MS);
            } catch (InterruptedException e) {
                return;
            }

            Handler current = handler;
            if (stopped || current == null) {
                return;
            }

            CountDownLatch pong = new CountDownLatch(1);
            if (!current.post(pong::countDown)) {
                if (!stopped) {
                    logHang();
                    die();
                }
                return;
            }

            try {
                if (!pong.await(HANG_TIMEOUT_MS, TimeUnit.MILLISECONDS) && !stopped) {
                    logHang();
                    die();
                    return;
                }
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    public static synchronized void stop() {
        stopped = true;
        handler = null;
        for (int i = 0; i < REQUIRED_SERVICES.length; i++) {
            IBinder binder = WATCHED_BINDERS[i];
            IBinder.DeathRecipient recipient = DEATH_RECIPIENTS[i];
            WATCHED_BINDERS[i] = null;
            DEATH_RECIPIENTS[i] = null;
            if (binder != null && recipient != null) {
                try {
                    binder.unlinkToDeath(recipient, 0);
                } catch (RuntimeException ignored) {
                    // Binder already dead or unlinked during shutdown.
                }
            }
        }
        Thread running = thread;
        thread = null;
        if (running != null) {
            running.interrupt();
        }
    }

    private static void onServiceGone(String name, @Nullable Throwable error) {
        Log.ended(ServerExit.serviceGone(name, error));
        die();
    }

    private static void logHang() {
        Log.ended(ServerExit.hung(android.os.Looper.getMainLooper().getThread().getStackTrace()));
    }

    /** So the manager can start a fresh server. */
    private static void die() {
        stopped = true;
        Process.killProcess(Process.myPid());
    }
}
