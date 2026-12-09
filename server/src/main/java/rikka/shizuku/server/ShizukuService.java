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
import kirizuku.log.AppVersion;
import kirizuku.log.BinderTrigger;
import kirizuku.log.Environment;
import kirizuku.log.Handover;
import kirizuku.log.Log;
import kirizuku.log.Recipient;
import kirizuku.log.ServerBinder;
import kirizuku.log.ServerEvent;
import kirizuku.log.ServerExit;
import kirizuku.log.ServerOutcome;
import kirizuku.log.ServerStart;
import kirizuku.log.ServerWhat;
import kirizuku.log.Spool;
import kotlin.collections.ArraysKt;
import moe.shizuku.server.BuildConfig;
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

    /** Null when the server's path names no package: the start then ends as the manager missing. */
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
        } catch (RuntimeException ignored) {
            // No CLASSPATH, or one that is not an installed APK's path: the start record says no manager.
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
        Log.init(
                Environment.current(new AppVersion(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)),
                () -> UsersCompat.isUserUnlocked(0),
                new File(Spool.SERVER_PATH));
        ServerStart start = new ServerStart();
        start.setManager(MANAGER_APPLICATION_ID);

        try {
            DdmHandleAppName.setAppName("shizuku_server", 0);
            KishLibrary.load(System.getProperty("shizuku.library.path"));

            Looper.prepareMainLooper();
            new ShizukuService(start);

            Looper.loop();
        } catch (Throwable tr) {
            Log.crashed(start, tr);
            throw tr;
        }
    }

    private static void waitSystemService(String name) {
        while (ServiceManager.getService(name) == null) {
            try {
                Thread.sleep(SYSTEM_SERVICE_POLL_MS);
            } catch (InterruptedException ignored) {
                // Only a shorter wait before asking again.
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

    private ShizukuService(ServerStart start) {
        server = new ShizukuServer(this, new UserServiceRegistry(new ShizukuUserServiceManager(), mainHandler));
        clients = server.getClients();
        start.setUsers(configManager.usersListed());
        start.setPackages(configManager.packagesListed());
        start.setListedWhileLocked(configManager.wasListedWhileLocked());

        long waitStarted = SystemClock.uptimeMillis();
        waitSystemService("package");
        waitSystemService(Context.ACTIVITY_SERVICE);
        waitSystemService(Context.USER_SERVICE);
        waitSystemService(Context.APP_OPS_SERVICE);
        start.setServicesWaitMs(SystemClock.uptimeMillis() - waitStarted);

        ApplicationInfo ai = getManagerApplicationInfo();
        if (ai == null) {
            start.setOutcome(ServerOutcome.MANAGER_MISSING);
            Log.started(start);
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
            sendBinderToManager();
            List<Handover> handed = sendBinderToClient();
            int taken = (int) handed.stream().filter(result -> result == Handover.TAKEN).count();
            start.setClientsHanded(taken);
            start.setClientsNotHanded(handed.size() - taken);
            start.setOutcome(ServerOutcome.RUNNING);
            Log.started(start);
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
        Log.event(ServerEvent.of(ServerWhat.UNLOCK_WAIT));
        long giveUpAt = SystemClock.uptimeMillis() + UNLOCK_SWEEP_GIVE_UP_MS;
        mainHandler.postDelayed(() -> sweepAfterUnlock(giveUpAt), UNLOCK_SWEEP_INTERVAL_MS);
    }

    private void sweepAfterUnlock(long giveUpAt) {
        if (Boolean.FALSE.equals(UsersCompat.isUserUnlocked(0))) {
            if (SystemClock.uptimeMillis() < giveUpAt) {
                mainHandler.postDelayed(() -> sweepAfterUnlock(giveUpAt), UNLOCK_SWEEP_INTERVAL_MS);
            } else {
                Log.event(ServerEvent.of(ServerWhat.UNLOCK_WAIT_GAVE_UP));
            }
            return;
        }
        for (int userId : UsersCompat.getUserIdsNoThrow()) {
            sendBinderToClient(server, userId, null, BinderTrigger.UNLOCKED);
        }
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
        Log.event(ServerEvent.of(ServerWhat.MANAGER_APK_WATCH_RETRY));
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
        Log.ended(ServerExit.managerUninstalled());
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
            Log.event(ServerEvent.of(ServerWhat.STARTER_LINK_FAILED).withError(e));
        }
    }

    private boolean updateManagerAppId(ApplicationInfo ai) {
        int appId = Uids.appId(ai.uid);
        if (appId == managerAppId) {
            return false;
        }
        Log.event(ServerEvent.of(ServerWhat.MANAGER_REINSTALLED).withUid(ai.uid));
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
            Log.event(ServerEvent.of(ServerWhat.PERMISSION_CHECK_FAILED).withUid(uid).withError(tr));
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
        Log.ended(ServerExit.managerAsked());
        ServerWatchdog.stop();
        System.exit(0);
    }

    @Override
    public void onAttached(@NonNull Client client) {
        if (!client.getPackageName().equals(MANAGER_APPLICATION_ID)) {
            return;
        }
        // So a fresh install can switch wireless debugging on without a computer.
        Android17Compat.grantRuntimePermission(MANAGER_APPLICATION_ID, WRITE_SECURE_SETTINGS,
                Uids.userId(client.getId().getUid()));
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
            Log.event(ServerEvent.of(ServerWhat.PERMISSION_PROMPT_NO_MANAGER).withUid(callingUid).withUser(userId));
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
            Android17Compat.grantRuntimePermission(packageName, PERMISSION, userId);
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
                Log.event(ServerEvent.of(ServerWhat.PERMISSION_CHECK_FAILED).withUid(uid).withError(tr));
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
                    Android17Compat.grantRuntimePermission(packageName, PERMISSION, userId);
                } else {
                    Android17Compat.revokeRuntimePermission(packageName, PERMISSION, userId);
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
            Log.event(ServerEvent.of(ServerWhat.CLIENT_STOP_FAILED).withUid(uid).withError(tr));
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

    /** What each app the binder was handed to at the start answered. */
    private List<Handover> sendBinderToClient() {
        // Reuses the config manager's listing from moments ago, the slow part.
        Map<Integer, List<PackageInfo>> snapshot = configManager.takeInstalledSnapshot();
        Collection<Integer> users = snapshot != null && !snapshot.isEmpty()
                ? snapshot.keySet()
                : UsersCompat.getUserIdsNoThrow();
        List<Handover> results = new ArrayList<>();
        for (int userId : users) {
            results.addAll(sendBinderToClient(server, userId, snapshot != null ? snapshot.get(userId) : null,
                    BinderTrigger.START));
        }
        return results;
    }

    /** @param listed null or empty lists again: empty is as likely unreadable as an empty phone. */
    private static List<Handover> sendBinderToClient(Binder binder, int userId, @Nullable List<PackageInfo> listed,
                                                     BinderTrigger trigger) {
        try {
            List<PackageInfo> all = listed != null && !listed.isEmpty()
                    ? listed
                    : InstalledPackagesCompat.getInstalledPackagesNoThrow(
                            PackageManager.GET_PERMISSIONS, userId);

            return all.stream()
                    .filter(ShizukuService::requestsPermission)
                    .parallel()
                    .map(pi -> sendBinderToUserApp(binder, pi.packageName, userId, Recipient.APP, trigger, 1))
                    .collect(Collectors.toList());
        } catch (Throwable tr) {
            Log.event(ServerEvent.of(ServerWhat.CLIENTS_UNLISTED).withUser(userId).withError(tr));
            return Collections.emptyList();
        }
    }

    private void sendBinderToManager() {
        for (int userId : UsersCompat.getUserIdsNoThrow()) {
            sendBinderToManager(server, userId, BinderTrigger.START);
        }
    }

    static void sendBinderToManager(Binder binder, int userId, BinderTrigger trigger) {
        if (sendBinderToUserApp(binder, MANAGER_APPLICATION_ID, userId, Recipient.MANAGER, trigger, 1)
                == Handover.TAKEN) {
            return;
        }
        // The retry force stops the manager: pointless, and costly, in a work profile it is not installed in.
        if (!managerMayBeInstalled(userId)) {
            Log.event(ServerEvent.of(ServerWhat.MANAGER_RETRY_SKIPPED).withUser(userId));
            return;
        }

        // Sometimes fails for unknown reasons; a force stop and retry works.
        ActivityManagerApis.forceStopPackageNoThrow(MANAGER_APPLICATION_ID, userId);
        try {
            Thread.sleep(MANAGER_RESTART_WAIT_MS);
        } catch (InterruptedException ignored) {
            // Only a shorter wait before the retry.
        }
        sendBinderToUserApp(binder, MANAGER_APPLICATION_ID, userId, Recipient.MANAGER, trigger, 2);
    }

    private static boolean managerMayBeInstalled(int userId) {
        try {
            return Android17Compat.getApplicationInfo(MANAGER_APPLICATION_ID, 0, userId) != null;
        } catch (Throwable tr) {
            return true;
        }
    }

    /** One hand-over, written as one record. */
    static Handover sendBinderToUserApp(Binder binder, String packageName, int userId, Recipient to,
                                        BinderTrigger trigger, int attempt) {
        try {
            DeviceIdleControllerApis.addPowerSaveTempWhitelistApp(packageName, POWER_SAVE_WHITELIST_MS, userId,
                    REASON_SHELL, "shell");
        } catch (Throwable tr) {
            Log.event(ServerEvent.of(ServerWhat.IDLE_EXEMPTION_FAILED).withApp(packageName).withUser(userId)
                    .withError(tr));
        }

        String name = packageName + ".shizuku";
        IContentProvider provider = null;

        // system_server keys external providers by token in a HashMap, and BinderProxy has no hashCode, so removal
        // would never match; a null token makes it use a count instead.
        IBinder token = null;

        Handover result;
        Throwable failure = null;
        try {
            provider = ActivityManagerApis.getContentProviderExternal(name, userId, token, name);
            if (provider == null) {
                result = Handover.NO_PROVIDER;
            } else if (!provider.asBinder().pingBinder()) {
                result = Handover.PROVIDER_DEAD;
            } else {
                Bundle reply = IContentProviderCompat.call(provider, null, name, "sendBinder", null,
                        deliveryBundle(binder));
                result = reply == null ? Handover.NOT_TAKEN : Handover.TAKEN;
            }
        } catch (Throwable tr) {
            result = Handover.FAILED;
            failure = tr;
        } finally {
            if (provider != null) {
                try {
                    ActivityManagerApis.removeContentProviderExternal(name, token);
                } catch (Throwable tr) {
                    Log.event(ServerEvent.of(ServerWhat.PROVIDER_RELEASE_FAILED).withApp(packageName)
                            .withUser(userId).withError(tr));
                }
            }
        }

        ServerBinder record = ServerBinder.of(packageName, userId, to, trigger, attempt, result);
        Log.event(failure == null ? record : record.withError(failure));
        return result;
    }
}
