package rikka.shizuku.server;

import static android.Manifest.permission.WRITE_SECURE_SETTINGS;
import static rikka.shizuku.server.ServerConstants.PERMISSION;

import android.content.Context;
import android.content.IContentProvider;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.UserInfo;
import android.ddm.DdmHandleAppName;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.os.ServiceManager;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import kirizuku.kish.KishLibrary;
import kotlin.collections.ArraysKt;
import moe.shizuku.starter.util.IContentProviderCompat;
import rikka.hidden.compat.ActivityManagerApis;
import rikka.hidden.compat.DeviceIdleControllerApis;
import rikka.hidden.compat.PackageManagerApis;
import rikka.hidden.compat.UserManagerApis;
import rikka.parcelablelist.ParcelableListSlice;
import rikka.shizuku.protocol.Grant;
import rikka.shizuku.protocol.PermissionFlags;
import rikka.shizuku.protocol.Protocol;
import rikka.shizuku.server.util.Android17Compat;
import rikka.shizuku.server.util.InstalledPackagesCompat;
import rikka.shizuku.server.util.UsersCompat;

import static rikka.shizuku.protocol.BundlesKt.deliveryBundle;

/** The kirizuku side of [ShizukuServer]: who the manager is, where permissions live, the manager's transactions. */
public final class ShizukuService implements ServerHost {

    private static final Logger LOGGER = new Logger("ShizukuService");

    public static final String MANAGER_APPLICATION_ID;

    static {
        String packageName = null;
        try {
            String apk = System.getenv("CLASSPATH");

            int lastSlash = apk.lastIndexOf(File.separatorChar);
            String parentDir = apk.substring(0, lastSlash);

            int secondLastSlash = parentDir.lastIndexOf(File.separatorChar);
            String dirName = parentDir.substring(secondLastSlash + 1);

            int dash = dirName.indexOf('-');
            packageName = dash > 0 ? dirName.substring(0, dash) : dirName;

            LOGGER.i("Manager package name is " + packageName);
        } catch (Throwable tr) {
            LOGGER.w(tr, "Couldn't get manager package name from CLASSPATH");
        }
        MANAGER_APPLICATION_ID = packageName;
    }

    private static final long SYSTEM_SERVICE_POLL_MS = 1000;

    private static final long MANAGER_RECHECK_INTERVAL_MS = 2000;

    private static final long UNLOCK_SWEEP_INTERVAL_MS = 1000;

    private static final long UNLOCK_SWEEP_GIVE_UP_MS = 30 * 60 * 1000;

    private static final long MANAGER_APK_SETTLE_MS = 1500;

    private static final long MANAGER_RESTART_WAIT_MS = 1000;

    private static final long POWER_SAVE_WHITELIST_MS = 30 * 1000;

    /** PowerExemptionManager#REASON_SHELL. */
    private static final int REASON_SHELL = 316;

    // app_process starts no main looper, and prepareMainLooper is the only way to make one.
    @SuppressWarnings("deprecation")
    public static void main(@NonNull String[] args) {
        // First, so the manager can tell a server that failed from one that never ran.
        ServerLog.phase("main entered, uid=" + Process.myUid() + ", sdk=" + Build.VERSION.SDK_INT);

        try {
            DdmHandleAppName.setAppName("shizuku_server", 0);
            KishLibrary.load(System.getProperty("shizuku.library.path"));

            Looper.prepareMainLooper();
            new ShizukuService();
            ServerLog.phase("service created, entering the main looper");

            Looper.loop();
        } catch (Throwable tr) {
            ServerLog.mark("startup failed: " + Log.getStackTraceString(tr));
            throw tr;
        }
    }

    private static void waitSystemService(String name) {
        while (ServiceManager.getService(name) == null) {
            try {
                LOGGER.i("service " + name + " is not started, wait 1s.");
                Thread.sleep(SYSTEM_SERVICE_POLL_MS);
            } catch (InterruptedException e) {
                LOGGER.w(e, "interrupted waiting for %s", name);
            }
        }
    }

    @Nullable
    public static ApplicationInfo getManagerApplicationInfo() {
        return Android17Compat.getApplicationInfo(MANAGER_APPLICATION_ID, 0, 0);
    }

    private final Handler mainHandler = new Handler(Looper.myLooper());
    private final ShizukuConfigManager configManager = new ShizukuConfigManager();
    private final ShizukuServer server;
    private final Clients clients;
    /** Re-read whenever the manager may have been reinstalled under a new uid. */
    private volatile int managerAppId;

    private final Map<Integer, Long> managerRecheckedAt = new ConcurrentHashMap<>();

    private final ApkChangedListener managerApkListener = () ->
            mainHandler.postDelayed(this::onManagerApkChanged, MANAGER_APK_SETTLE_MS);

    private final AtomicBoolean managerApkRetryPending = new AtomicBoolean();

    private ShizukuService() {
        server = new ShizukuServer(this, new UserServiceRegistry(new ShizukuUserServiceManager(), mainHandler));
        clients = server.getClients();

        LOGGER.i("starting server...");
        ServerLog.phase("starting server");

        waitSystemService("package");
        waitSystemService(Context.ACTIVITY_SERVICE);
        waitSystemService(Context.USER_SERVICE);
        waitSystemService(Context.APP_OPS_SERVICE);
        ServerLog.phase("system services are up");

        ApplicationInfo ai = getManagerApplicationInfo();
        if (ai == null) {
            System.exit(ServerConstants.MANAGER_APP_NOT_FOUND);
            return;
        }

        managerAppId = Uids.appId(ai.uid);

        watchManagerApk(ai.sourceDir);

        BinderSender.register(server);

        // Before the hand-over: a hung looper is invisible to the manager's watchdog unless it becomes a binder death.
        ServerWatchdog.start(mainHandler);

        // The manager first: it is waiting on the start screen, and the clients' pass is the slow one.
        mainHandler.post(() -> {
            ServerLog.phase("handing the binder to the manager");
            sendBinderToManager();
            ServerLog.phase("handed the binder to the manager");
            ServerLog.phase("handing the binder to the clients");
            sendBinderToClient();
            ServerLog.phase("handed the binder to the clients");
            scheduleBinderSweepAfterUnlock();
        });
    }

    /**
     * Before the unlock only direct-boot aware apps are listed, and [BinderSender] will not resend to a uid it has seen,
     * so apps already running at the unlock get the binder again here. Polled: no context, so no unlock broadcast.
     */
    private void scheduleBinderSweepAfterUnlock() {
        // Asked of the listing, not of now: the unlock may have come during the passes above.
        if (!configManager.wasListedWhileLocked()) {
            return;
        }
        ServerLog.mark("user 0 had not unlocked at start-up: the clients get the binder again when it does");
        long giveUpAt = SystemClock.uptimeMillis() + UNLOCK_SWEEP_GIVE_UP_MS;
        mainHandler.postDelayed(() -> sweepAfterUnlock(giveUpAt), UNLOCK_SWEEP_INTERVAL_MS);
    }

    private void sweepAfterUnlock(long giveUpAt) {
        if (Boolean.FALSE.equals(UsersCompat.isUserUnlocked(0))) {
            if (SystemClock.uptimeMillis() < giveUpAt) {
                mainHandler.postDelayed(() -> sweepAfterUnlock(giveUpAt), UNLOCK_SWEEP_INTERVAL_MS);
            } else {
                ServerLog.mark("user 0 has not unlocked; no longer waiting to hand out binders");
            }
            return;
        }
        ServerLog.phase("user 0 unlocked: handing the binder to the clients again");
        for (int userId : UsersCompat.getUserIdsNoThrow()) {
            sendBinderToClient(server, userId, null);
        }
        ServerLog.phase("handed the binder to the clients again");
    }

    /**
     * The observer is one-shot and an update moves the APK, so it is re-armed on the current path. Delayed: the old APK
     * goes before the package manager has recorded the new one.
     */
    private void watchManagerApk(String sourceDir) {
        linkStarter();
        if (!startManagerApkWatch(sourceDir)) {
            retryManagerApkWatch();
            return;
        }
        mainHandler.postDelayed(() -> {
            ApplicationInfo now = getManagerApplicationInfo();
            if (now == null) {
                exitManagerMissing();
                return;
            }
            updateManagerAppId(now);
            if (!sourceDir.equals(now.sourceDir) || !new File(sourceDir).exists()) {
                watchManagerApk(now.sourceDir);
            }
        }, MANAGER_APK_SETTLE_MS);
    }

    private boolean startManagerApkWatch(String sourceDir) {
        ApkChangedObservers.stop(managerApkListener);
        return ApkChangedObservers.start(sourceDir, managerApkListener);
    }

    private void retryManagerApkWatch() {
        if (!managerApkRetryPending.compareAndSet(false, true)) {
            return;
        }
        LOGGER.w("manager APK is not ready to watch, retrying...");
        mainHandler.postDelayed(() -> {
            managerApkRetryPending.set(false);
            onManagerApkChanged();
        }, MANAGER_APK_SETTLE_MS);
    }

    private void onManagerApkChanged() {
        ApplicationInfo now = getManagerApplicationInfo();
        if (now == null) {
            exitManagerMissing();
            return;
        }
        updateManagerAppId(now);
        watchManagerApk(now.sourceDir);
    }

    private static void exitManagerMissing() {
        LOGGER.w("manager app is uninstalled in user 0, exiting...");
        System.exit(ServerConstants.MANAGER_APP_NOT_FOUND);
    }

    /** A short path for the USB start command instead of the APK's randomised folder; one rename, never missing. */
    private static synchronized void linkStarter() {
        ApplicationInfo ai = getManagerApplicationInfo();
        if (ai == null) {
            return;
        }
        File starter = new File(ai.nativeLibraryDir, "libshizuku.so");
        File link = new File(ServerConstants.STARTER_LINK);
        File staged = new File(link.getPath() + ".new");
        try {
            staged.delete();
            Os.symlink(starter.getPath(), staged.getPath());
            Os.rename(staged.getPath(), link.getPath());
        } catch (ErrnoException e) {
            LOGGER.w(e, "could not link %s to %s", link, starter);
        }
    }

    private boolean updateManagerAppId(ApplicationInfo ai) {
        int appId = Uids.appId(ai.uid);
        if (appId == managerAppId) {
            return false;
        }
        LOGGER.i("manager app id changed from %d to %d", managerAppId, appId);
        managerAppId = appId;
        managerRecheckedAt.clear();
        return true;
    }

    /** A mismatch is rechecked (rate-limited: every client call passes here) in case the APK watch missed a reinstall. */
    private boolean isManagerAppId(int callingUid) {
        int appId = Uids.appId(callingUid);
        if (appId == managerAppId) {
            return true;
        }
        long now = SystemClock.uptimeMillis();
        Long recheckedAt = managerRecheckedAt.get(appId);
        if (recheckedAt != null && now - recheckedAt < MANAGER_RECHECK_INTERVAL_MS) {
            return false;
        }
        managerRecheckedAt.put(appId, now);
        ApplicationInfo ai = getManagerApplicationInfo();
        if (ai == null) {
            return false;
        }
        if (updateManagerAppId(ai)) {
            watchManagerApk(ai.sourceDir);
        }
        return appId == managerAppId;
    }

    private static boolean requestsPermission(@Nullable PackageInfo pi) {
        return pi != null && pi.requestedPermissions != null
                && ArraysKt.contains(pi.requestedPermissions, PERMISSION);
    }

    private static List<String> packagesRequestingPermission(int uid) {
        int userId = Uids.userId(uid);
        return PackageManagerApis.getPackagesForUidNoThrow(uid).stream()
                .filter(packageName -> requestsPermission(
                        Android17Compat.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS, userId)))
                .collect(Collectors.toList());
    }

    @NonNull
    @Override
    public String getManagerPackageName() {
        return MANAGER_APPLICATION_ID;
    }

    @Override
    public boolean isManager(int uid) {
        return isManagerAppId(uid);
    }

    @Override
    public boolean hasRuntimePermission(int uid, int pid) {
        try {
            return ActivityManagerApis.checkPermission(ServerConstants.PERMISSION, pid, uid)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable tr) {
            LOGGER.w(tr, "checkCallingPermission");
            return false;
        }
    }

    @Nullable
    @Override
    public Grant storedGrant(int uid) {
        ShizukuConfig.PackageEntry entry = configManager.find(uid);
        return entry == null ? null : PermissionFlags.grantOf(entry.flags);
    }

    @Override
    public void exit() {
        LOGGER.i("exit");
        ServerWatchdog.stop();
        System.exit(0);
    }

    @Override
    public void onAttached(@NonNull Client client) {
        ServerLog.mark("attached: " + client.getPackageName());
        if (!client.getPackageName().equals(MANAGER_APPLICATION_ID)) {
            return;
        }
        // So a fresh install can switch wireless debugging on without a computer.
        grantOrWarn(MANAGER_APPLICATION_ID, WRITE_SECURE_SETTINGS, Uids.userId(client.getId().getUid()));
    }

    private static void grantOrWarn(String packageName, String permission, int userId) {
        if (!Android17Compat.grantRuntimePermission(packageName, permission, userId)) {
            LOGGER.w("could not grant %s to %s", permission, packageName);
        }
    }

    @Override
    public void showPermissionConfirmation(@NonNull Client client, int requestCode) {
        int callingUid = client.getId().getUid();
        int callingPid = client.getId().getPid();
        int userId = Uids.userId(callingUid);
        ApplicationInfo ai = Android17Compat.getApplicationInfo(client.getPackageName(), 0, userId);
        if (ai == null) {
            return;
        }

        PackageInfo pi = Android17Compat.getPackageInfo(MANAGER_APPLICATION_ID, 0, userId);
        UserInfo userInfo = UserManagerApis.getUserInfo(userId);
        boolean isWorkProfileUser = "android.os.usertype.profile.MANAGED".equals(userInfo.userType);
        if (pi == null && !isWorkProfileUser) {
            LOGGER.w("Manager not found in non work profile user %d. Revoke permission", userId);
            client.dispatchPermissionResult(requestCode, Grant.Denied);
            return;
        }

        // A hidden copy renames both the package and the action.
        Intent intent = new Intent(ServerConstants.requestPermissionAction(MANAGER_APPLICATION_ID))
                .setPackage(MANAGER_APPLICATION_ID)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
                .putExtra("uid", callingUid)
                .putExtra("pid", callingPid)
                .putExtra("requestCode", requestCode)
                .putExtra("applicationInfo", ai);
        ActivityManagerApis.startActivityNoThrow(intent, null, isWorkProfileUser ? 0 : userId);
    }

    @Override
    public void onPermanentDecision(int uid, @NonNull List<String> packages, @NonNull Grant grant) {
        configManager.update(uid, packages, PermissionFlags.MASK_PERMISSION, PermissionFlags.flagsOf(grant));
        if (grant != Grant.Allowed) {
            return;
        }
        int userId = Uids.userId(uid);
        for (String packageName : packagesRequestingPermission(uid)) {
            grantOrWarn(packageName, PERMISSION, userId);
        }
    }

    @Override
    public int getFlagsForUid(int uid, int mask) {
        ShizukuConfig.PackageEntry entry = configManager.find(uid);
        if (entry != null) {
            return entry.flags & mask;
        }

        if ((mask & PermissionFlags.MASK_PERMISSION) != 0 && !packagesRequestingPermission(uid).isEmpty()) {
            try {
                if (Android17Compat.checkPermission(PERMISSION, uid) == PackageManager.PERMISSION_GRANTED) {
                    return PermissionFlags.ALLOWED;
                }
            } catch (Throwable tr) {
                LOGGER.w(tr, "getFlagsForUid");
            }
        }
        return 0;
    }

    @Override
    public void updateFlagsForUid(int uid, int mask, int value) {
        List<String> packages = Collections.emptyList();

        if ((mask & PermissionFlags.MASK_PERMISSION) != 0) {
            boolean allowed = PermissionFlags.grantOf(value) == Grant.Allowed;
            int userId = Uids.userId(uid);

            for (Client client : clients.ofUid(uid)) {
                clients.setAllowed(client.getId(), allowed);
                if (!allowed) {
                    ActivityManagerApis.forceStopPackageNoThrow(client.getPackageName(), userId);
                    onPermissionRevoked(client.getPackageName());
                }
            }

            // The app list and start-up clean-up read the record's packages; an empty one hides granted apps.
            packages = packagesRequestingPermission(uid);
            for (String packageName : packages) {
                if (allowed) {
                    grantOrWarn(packageName, PERMISSION, userId);
                } else if (!Android17Compat.revokeRuntimePermission(packageName, PERMISSION, userId)) {
                    LOGGER.w("could not revoke %s from %s", PERMISSION, packageName);
                }
            }
        }

        configManager.update(uid, packages, mask, value);
    }

    private void onPermissionRevoked(String packageName) {
        server.getUserServices().removeForPackage(packageName);
    }

    private ParcelableListSlice<PackageInfo> getApplications(int userId) {
        Collection<Integer> users = userId == -1
                ? UsersCompat.getUserIdsNoThrow()
                : Collections.singletonList(userId);

        List<PackageInfo> list = new ArrayList<>();
        for (int user : users) {
            for (PackageInfo pi : InstalledPackagesCompat.getInstalledPackagesNoThrow(PackageManager.GET_META_DATA | PackageManager.GET_PERMISSIONS, user)) {
                if (isListedApplication(pi)) {
                    list.add(pi);
                }
            }
        }
        return new ParcelableListSlice<>(list);
    }

    /** Records are keyed by uid, so one that does not name [pi] says nothing about it; then being a client decides. */
    private boolean isListedApplication(PackageInfo pi) {
        if (Objects.equals(MANAGER_APPLICATION_ID, pi.packageName) || pi.applicationInfo == null) {
            return false;
        }

        ShizukuConfig.PackageEntry entry = configManager.find(pi.applicationInfo.uid);
        boolean recorded = entry != null
                && (entry.packages == null || entry.packages.contains(pi.packageName))
                && (entry.flags & PermissionFlags.MASK_PERMISSION) != 0;

        boolean client = pi.applicationInfo.metaData != null
                && pi.applicationInfo.metaData.getBoolean("moe.shizuku.client.V3_SUPPORT", false)
                && requestsPermission(pi);

        return recorded || client;
    }

    private ParcelableListSlice<Bundle> getClientProcesses(int[] uids) {
        List<Bundle> list = new ArrayList<>();
        for (int uid : uids) {
            for (Client client : clients.ofUid(uid)) {
                Bundle process = new Bundle();
                process.putInt(ServerConstants.KEY_CLIENT_PROCESS_UID, client.getId().getUid());
                process.putInt(ServerConstants.KEY_CLIENT_PROCESS_PID, client.getId().getPid());
                process.putString(ServerConstants.KEY_CLIENT_PROCESS_PACKAGE, client.getPackageName());
                process.putBoolean(ServerConstants.KEY_CLIENT_PROCESS_ALLOWED, client.getAllowed());
                list.add(process);
            }
        }
        return new ParcelableListSlice<>(list);
    }

    private boolean stopClientProcess(int uid, int pid) {
        Client client = clients.find(uid, pid);
        if (client == null || pid == Process.myPid()) return false;

        try {
            Process.killProcess(pid);
            return true;
        } catch (Throwable tr) {
            LOGGER.w(tr, "Could not stop client process %d for uid %d", pid, uid);
            return false;
        }
    }

    @Override
    public boolean onTransact(int code, @NonNull Parcel data, @Nullable Parcel reply, int flags) {
        if (code == ServerConstants.BINDER_TRANSACTION_getApplications) {
            data.enforceInterface(Protocol.DESCRIPTOR);
            int userId = data.readInt();
            writeList(reply, isManagerAppId(Binder.getCallingUid()) ? getApplications(userId) : null);
            return true;
        }
        if (code == ServerConstants.BINDER_TRANSACTION_getClientProcesses) {
            data.enforceInterface(Protocol.DESCRIPTOR);
            int count = data.readInt();
            int[] uids = new int[count];
            data.readIntArray(uids);
            writeList(reply, isManagerAppId(Binder.getCallingUid()) ? getClientProcesses(uids) : null);
            return true;
        }
        if (code == ServerConstants.BINDER_TRANSACTION_stopClientProcess) {
            data.enforceInterface(Protocol.DESCRIPTOR);
            int uid = data.readInt();
            int pid = data.readInt();
            boolean stopped = isManagerAppId(Binder.getCallingUid())
                    && stopClientProcess(uid, pid);
            reply.writeNoException();
            reply.writeInt(stopped ? 1 : 0);
            return true;
        }
        return false;
    }

    /** Null writes an empty list: only the manager may see these. */
    private static void writeList(Parcel reply, @Nullable ParcelableListSlice<?> result) {
        reply.writeNoException();
        (result != null ? result : new ParcelableListSlice<>(new ArrayList<>()))
                .writeToParcel(reply, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
    }

    private void sendBinderToClient() {
        // Reuses the config manager's listing from moments ago, the slow part.
        Map<Integer, List<PackageInfo>> snapshot = configManager.takeInstalledSnapshot();
        Collection<Integer> users = snapshot != null && !snapshot.isEmpty()
                ? snapshot.keySet()
                : UsersCompat.getUserIdsNoThrow();
        for (int userId : users) {
            sendBinderToClient(server, userId, snapshot != null ? snapshot.get(userId) : null);
        }
    }

    /** @param listed null or empty lists again: empty is as likely unreadable as an empty phone. */
    private static void sendBinderToClient(Binder binder, int userId, @Nullable List<PackageInfo> listed) {
        try {
            List<PackageInfo> all = listed != null && !listed.isEmpty()
                    ? listed
                    : InstalledPackagesCompat.getInstalledPackagesNoThrow(
                            PackageManager.GET_PERMISSIONS, userId);

            LOGGER.i("sending binders");
            all.stream()
                    .filter(ShizukuService::requestsPermission)
                    .parallel()
                    .forEach(pi -> sendBinderToUserApp(binder, pi.packageName, userId));
            LOGGER.i("sent binders");
        } catch (Throwable tr) {
            LOGGER.e(tr, "exception when call getInstalledPackages");
        }
    }

    private void sendBinderToManager() {
        for (int userId : UsersCompat.getUserIdsNoThrow()) {
            sendBinderToManager(server, userId);
        }
    }

    static void sendBinderToManager(Binder binder, int userId) {
        ServerLog.mark("handing the binder to " + MANAGER_APPLICATION_ID + " in user " + userId);
        boolean success = sendBinderToUserApp(binder, MANAGER_APPLICATION_ID, userId);
        ServerLog.mark(success
                ? "the manager took the binder"
                : "the manager did not take the binder: retrying, which force stops it first");
        if (success) {
            return;
        }
        // The retry force stops the manager: pointless, and costly, in a work profile it is not installed in.
        if (!managerMayBeInstalled(userId)) {
            ServerLog.mark("not retrying in user " + userId + ": the manager is not installed there");
            return;
        }

        // Sometimes fails for unknown reasons; a force stop and retry works.
        try {
            LOGGER.e("kill %s in user %d and try again", MANAGER_APPLICATION_ID, userId);
            ActivityManagerApis.forceStopPackageNoThrow(MANAGER_APPLICATION_ID, userId);
            try {
                Thread.sleep(MANAGER_RESTART_WAIT_MS);
            } catch (InterruptedException ignored) {
                // Only a shorter wait before the retry.
            }
            LOGGER.e(sendBinderToUserApp(binder, MANAGER_APPLICATION_ID, userId)
                    ? "retry succeeded"
                    : "retry failed");
        } catch (Throwable tr) {
            LOGGER.e(tr, "retry failed");
        }
    }

    private static boolean managerMayBeInstalled(int userId) {
        try {
            return Android17Compat.getApplicationInfo(MANAGER_APPLICATION_ID, 0, userId) != null;
        } catch (Throwable tr) {
            return true;
        }
    }

    static boolean sendBinderToUserApp(Binder binder, String packageName, int userId) {
        try {
            DeviceIdleControllerApis.addPowerSaveTempWhitelistApp(packageName, POWER_SAVE_WHITELIST_MS, userId,
                    REASON_SHELL, "shell");
        } catch (Throwable tr) {
            LOGGER.e(tr, "Failed to add %d:%s to power save temp whitelist", userId, packageName);
        }

        String name = packageName + ".shizuku";
        IContentProvider provider = null;

        // system_server keys external providers by token in a HashMap, and BinderProxy has no hashCode, so removal
        // would never match; a null token makes it use a count instead.
        IBinder token = null;

        try {
            provider = ActivityManagerApis.getContentProviderExternal(name, userId, token, name);
            if (provider == null) {
                LOGGER.e("provider is null %s %d", name, userId);
                return false;
            }
            if (!provider.asBinder().pingBinder()) {
                LOGGER.e("provider is dead %s %d", name, userId);
                return false;
            }

            Bundle extra = deliveryBundle(binder);

            Bundle reply = IContentProviderCompat.call(provider, null, name, "sendBinder", null, extra);
            if (reply == null) {
                LOGGER.w("failed to send binder to user app %s in user %d", packageName, userId);
                return false;
            }
            LOGGER.i("send binder to user app %s in user %d", packageName, userId);
            return true;
        } catch (Throwable tr) {
            LOGGER.e(tr, "failed to send binder to user app %s in user %d", packageName, userId);
            return false;
        } finally {
            if (provider != null) {
                try {
                    ActivityManagerApis.removeContentProviderExternal(name, token);
                } catch (Throwable tr) {
                    LOGGER.w(tr, "removeContentProviderExternal");
                }
            }
        }
    }
}
