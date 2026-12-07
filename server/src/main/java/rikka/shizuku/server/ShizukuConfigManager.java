package rikka.shizuku.server;

import static rikka.shizuku.server.ServerConstants.PERMISSION;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.util.AtomicFile;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import kotlin.collections.ArraysKt;
import rikka.hidden.compat.PackageManagerApis;
import rikka.shizuku.server.util.Android17Compat;
import rikka.shizuku.server.util.InstalledPackagesCompat;
import rikka.shizuku.protocol.PermissionFlags;
import rikka.shizuku.server.util.UsersCompat;
import rikka.shizuku.server.ktx.HandlerKt;

public final class ShizukuConfigManager {

    private static final Logger LOGGER = new Logger("ShizukuConfigManager");

    private static final Gson GSON_IN = new GsonBuilder()
            .create();
    private static final Gson GSON_OUT = new GsonBuilder()
            .setVersion(ShizukuConfig.LATEST_VERSION)
            .create();

    private static final long WRITE_DELAY = 10 * 1000;

    private static final File FILE = new File("/data/user_de/0/com.android.shell/shizuku.json");
    private static final AtomicFile ATOMIC_FILE = new AtomicFile(FILE);

    @NonNull
    private static ShizukuConfig load() {
        FileInputStream stream;
        try {
            stream = ATOMIC_FILE.openRead();
        } catch (FileNotFoundException e) {
            LOGGER.i("no existing config file " + ATOMIC_FILE.getBaseFile() + "; starting empty");
            return new ShizukuConfig();
        }

        ShizukuConfig config = null;
        try {
            config = GSON_IN.fromJson(new InputStreamReader(stream), ShizukuConfig.class);
        } catch (Throwable tr) {
            LOGGER.w(tr, "load config");
        } finally {
            try {
                stream.close();
            } catch (IOException e) {
                LOGGER.w("failed to close: " + e);
            }
        }
        return config != null ? config : new ShizukuConfig();
    }

    private static void write(@NonNull ShizukuConfig config) {
        synchronized (ATOMIC_FILE) {
            FileOutputStream stream;
            try {
                stream = ATOMIC_FILE.startWrite();
            } catch (IOException e) {
                LOGGER.w("failed to write state: " + e);
                return;
            }

            try {
                String json = GSON_OUT.toJson(config);
                stream.write(json.getBytes());

                ATOMIC_FILE.finishWrite(stream);
                LOGGER.v("config saved");
            } catch (Throwable tr) {
                LOGGER.w(tr, "can't save %s, restoring backup.", ATOMIC_FILE.getBaseFile());
                ATOMIC_FILE.failWrite(stream);
            }
        }
    }

    private final Runnable mWriteRunner = this::writeConfig;

    private final ShizukuConfig config;

    private void writeConfig() {
        write(config);
    }

    /** Handed on once ([takeInstalledSnapshot]), so start-up lists packages only once. */
    private Map<Integer, List<PackageInfo>> installedSnapshot;

    private boolean listedWhileLocked;

    public ShizukuConfigManager() {
        ServerLog.phase("ShizukuConfigManager: start");
        this.config = load();

        boolean changed = false;

        if (config.packages == null) {
            config.packages = new ArrayList<>();
            changed = true;
        }

        // Only a non-empty list counts as read: an unreadable one also comes back empty.
        Map<Integer, List<PackageInfo>> installed = new LinkedHashMap<>();
        // Sampled just before each listing: an unlock in between would make a partial list look complete.
        Boolean user0Unlocked = UsersCompat.isUserUnlocked(0);
        listedWhileLocked = Boolean.FALSE.equals(user0Unlocked);
        Map<Integer, Boolean> unlockedAtListing = new LinkedHashMap<>();
        unlockedAtListing.put(0, user0Unlocked);
        for (int userId : UsersCompat.getUserIdsNoThrow()) {
            if (userId != 0) {
                unlockedAtListing.put(userId, UsersCompat.isUserUnlocked(userId));
            }
            ServerLog.phase("listing packages of user " + userId);
            List<PackageInfo> forUser = InstalledPackagesCompat.getInstalledPackagesNoThrow(PackageManager.GET_PERMISSIONS, userId);
            ServerLog.phase("listed " + forUser.size() + " packages of user " + userId);
            installed.put(userId, forUser);
        }
        installedSnapshot = installed;

        // Before a user's first unlock only direct-boot aware apps are listed, so removing records (grants) then
        // would revoke every other app. Those users are cleaned up by the next start.
        Map<Integer, Boolean> believable = new LinkedHashMap<>();

        for (ShizukuConfig.PackageEntry entry : new ArrayList<>(config.packages)) {
            if (entry.packages == null) {
                entry.packages = new ArrayList<>();
            }

            int entryUser = Uids.userId(entry.uid);
            Boolean believed = believable.get(entryUser);
            if (believed == null) {
                Boolean unlocked = unlockedAtListing.get(entryUser);
                believed = Boolean.TRUE.equals(unlocked);
                believable.put(entryUser, believed);
                if (!believed) {
                    ServerLog.mark("user " + entryUser + " is "
                            + (unlocked == null ? "not known to be unlocked" : "locked")
                            + ": its permission records are kept as they are, and the clean-up is put off to a later start");
                }
            }
            if (!believed) {
                continue;
            }

            Set<String> packages = packagesStillThere(entry.uid, installed);
            if (packages == null) {
                LOGGER.w("cannot tell whether uid %d still has packages; keeping its config", entry.uid);
                continue;
            }

            if (packages.isEmpty()) {
                LOGGER.i("remove config for uid %d since it has gone", entry.uid);
                config.packages.remove(entry);
                changed = true;
                continue;
            }

            boolean packagesChanged = true;

            for (String packageName : entry.packages) {
                if (packages.contains(packageName)) {
                    packagesChanged = false;
                    break;
                }
            }

            final int rawSize = entry.packages.size();
            Set<String> s = new LinkedHashSet<>(entry.packages);
            entry.packages.clear();
            entry.packages.addAll(s);
            final int shrunkSize = entry.packages.size();
            if (shrunkSize < rawSize) {
                LOGGER.w("entry.packages has duplicate! Shrunk. (%d -> %d)", rawSize, shrunkSize);
            }

            if (packagesChanged) {
                LOGGER.i("remove config for uid %d since the packages for it changed", entry.uid);
                config.packages.remove(entry);
                changed = true;
            }
        }

        for (List<PackageInfo> forUser : installed.values()) {
            for (PackageInfo pi : forUser) {
                if (pi == null
                        || pi.applicationInfo == null
                        || pi.requestedPermissions == null
                        || !ArraysKt.contains(pi.requestedPermissions, PERMISSION)) {
                    continue;
                }

                int uid = pi.applicationInfo.uid;
                boolean allowed;
                try {
                    allowed = Android17Compat.checkPermission(PERMISSION, uid) == PackageManager.PERMISSION_GRANTED;
                } catch (Throwable tr) {
                    LOGGER.w(tr, "checkPermission");
                    continue;
                }

                if (!allowed) {
                    // A record is a decision and outranks the platform's state, which can lose grants (#145).
                    ShizukuConfig.PackageEntry recorded = find(uid);
                    if (recorded == null || !recorded.isAllowed()) {
                        continue;
                    }

                    if (!Android17Compat.grantRuntimePermission(pi.packageName, PERMISSION,
                            Uids.userId(uid))) {
                        LOGGER.w("could not restore %s for %s", PERMISSION, pi.packageName);
                    }
                    continue;
                }

                updateLocked(uid, Collections.singletonList(pi.packageName),
                        PermissionFlags.MASK_PERMISSION, PermissionFlags.ALLOWED);
                changed = true;
            }
        }

        if (changed) {
            scheduleWriteLocked();
        }
        ServerLog.phase("ShizukuConfigManager: done");
    }

    public boolean wasListedWhileLocked() {
        return listedWhileLocked;
    }

    /** Once; null afterwards. An empty list for a user means it could not be read. */
    @Nullable
    public synchronized Map<Integer, List<PackageInfo>> takeInstalledSnapshot() {
        Map<Integer, List<PackageInfo>> snapshot = installedSnapshot;
        installedSnapshot = null;
        return snapshot;
    }

    /** Null when nothing could be read: the no-throw lookup answers a failure with an empty list, which revokes. */
    @Nullable
    private static Set<String> packagesStillThere(int uid, Map<Integer, List<PackageInfo>> installed) {
        String[] lookup = null;
        try {
            lookup = PackageManagerApis.getPackagesForUid(uid);
        } catch (Throwable tr) {
            LOGGER.w(tr, "getPackagesForUid for uid %d", uid);
        }

        List<PackageInfo> forUser = installed.get(Uids.userId(uid));

        List<String> named = null;
        if (forUser != null && !forUser.isEmpty()) {
            named = new ArrayList<>();
            for (PackageInfo pi : forUser) {
                if (pi != null && pi.applicationInfo != null && pi.packageName != null
                        && pi.applicationInfo.uid == uid) {
                    named.add(pi.packageName);
                }
            }
        }

        return UidPackages.of(lookup, named);
    }

    private void scheduleWriteLocked() {
        if (HandlerKt.getWorkerHandler().hasCallbacks(mWriteRunner)) {
            return;
        }
        HandlerKt.getWorkerHandler().postDelayed(mWriteRunner, WRITE_DELAY);
    }

    @Nullable
    private ShizukuConfig.PackageEntry findLocked(int uid) {
        for (ShizukuConfig.PackageEntry entry : config.packages) {
            if (uid == entry.uid) {
                return entry;
            }
        }
        return null;
    }

    @Nullable
    public ShizukuConfig.PackageEntry find(int uid) {
        synchronized (this) {
            return findLocked(uid);
        }
    }

    private void updateLocked(int uid, @NonNull List<String> packages, int mask, int values) {
        ShizukuConfig.PackageEntry entry = findLocked(uid);
        boolean changed = false;
        if (entry == null) {
            entry = new ShizukuConfig.PackageEntry(uid, mask & values);
            config.packages.add(entry);
            changed = true;
        } else {
            int newValue = (entry.flags & ~mask) | (mask & values);
            if (newValue != entry.flags) {
                entry.flags = newValue;
                changed = true;
            }
        }
        for (String packageName : packages) {
            if (!entry.packages.contains(packageName)) {
                entry.packages.add(packageName);
                changed = true;
            }
        }
        if (changed) {
            scheduleWriteLocked();
        }
    }

    public void update(int uid, @NonNull List<String> packages, int mask, int values) {
        synchronized (this) {
            updateLocked(uid, packages, mask, values);
        }
    }

}
