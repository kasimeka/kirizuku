package rikka.shizuku.server.util;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.IPackageManager;
import android.content.pm.PackageManager;
import android.os.ServiceManager;
import android.permission.IPermissionManager;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.reflect.Method;

import rikka.hidden.compat.PackageManagerApis;
import rikka.hidden.compat.PermissionManagerApis;
import rikka.shizuku.server.ServerLog;

/**
 * Android 17 put a device id into the permission manager's methods, as an int on some builds and a string on others,
 * so every known shape is tried; when none fits, the manager's log says so instead of a grant going missing silently.
 */
public final class Android17Compat {

    private static final String TAG = "ShizukuAndroid17Compat";
    private static final int DEVICE_ID_DEFAULT = 0;

    /** The device id the platform understands as "this device", as a string, and as a name. */
    private static final String DEVICE_ID_DEFAULT_STRING = "default";
    /** What the platform records as the caller of a permission change made from here. */
    private static final String CALLER = "shizuku";

    private static volatile IPackageManager sPackageManager;
    private static volatile boolean sPackageManagerFailed;

    private static volatile IPermissionManager sPermissionManager;
    private static volatile boolean sPermissionManagerFailed;

    private Android17Compat() {
    }

    @Nullable
    private static IPackageManager packageManager() {
        if (sPackageManager == null && !sPackageManagerFailed) {
            synchronized (Android17Compat.class) {
                if (sPackageManager == null && !sPackageManagerFailed) {
                    try {
                        sPackageManager = IPackageManager.Stub.asInterface(ServiceManager.getService("package"));
                    } catch (Throwable tr) {
                        sPackageManagerFailed = true;
                        Log.w(TAG, "no package manager to fall back on", tr);
                    }
                }
            }
        }
        return sPackageManager;
    }

    @Nullable
    private static IPermissionManager permissionManager() {
        if (sPermissionManager == null && !sPermissionManagerFailed) {
            synchronized (Android17Compat.class) {
                if (sPermissionManager == null && !sPermissionManagerFailed) {
                    try {
                        sPermissionManager = IPermissionManager.Stub.asInterface(
                                ServiceManager.getService("permissionmgr"));
                    } catch (Throwable tr) {
                        sPermissionManagerFailed = true;
                        Log.w(TAG, "no permission manager to fall back on", tr);
                    }
                }
            }
        }
        return sPermissionManager;
    }

    @Nullable
    public static PackageInfo getPackageInfo(@NonNull String packageName, long flags, int userId) {
        try {
            return PackageManagerApis.getPackageInfoNoThrow(packageName, flags, userId);
        } catch (NoSuchMethodError e) {
            IPackageManager pm = packageManager();
            if (pm != null) {
                for (Method method : ShapedCalls.overloads(IPackageManager.class, "getPackageInfo")) {
                    ShapedCalls.Invocation outcome = ShapedCalls.invokeFirst(TAG, method, pm,
                            new Object[]{packageName, flags, userId},
                            new Object[]{packageName, flags, DEVICE_ID_DEFAULT, userId});
                    if (outcome.ran) {
                        return outcome.result instanceof PackageInfo ? (PackageInfo) outcome.result : null;
                    }
                }
                ServerLog.mark("could not read the package info of " + packageName
                        + ": no getPackageInfo signature on this platform accepted it");
            }
            return null;
        }
    }

    @Nullable
    public static ApplicationInfo getApplicationInfo(@NonNull String packageName, long flags, int userId) {
        try {
            return PackageManagerApis.getApplicationInfoNoThrow(packageName, flags, userId);
        } catch (NoSuchMethodError e) {
            IPackageManager pm = packageManager();
            if (pm != null) {
                for (Method method : ShapedCalls.overloads(IPackageManager.class, "getApplicationInfo")) {
                    ShapedCalls.Invocation outcome = ShapedCalls.invokeFirst(TAG, method, pm,
                            new Object[]{packageName, flags, userId},
                            new Object[]{packageName, flags, DEVICE_ID_DEFAULT, userId});
                    if (outcome.ran) {
                        return outcome.result instanceof ApplicationInfo ? (ApplicationInfo) outcome.result : null;
                    }
                }
                ServerLog.mark("could not read the application info of " + packageName
                        + ": no getApplicationInfo signature on this platform accepted it");
            }
            return null;
        }
    }

    /** Whether the process with [uid] holds [permissionName]. */
    public static int checkPermission(@NonNull String permissionName, int uid) {
        try {
            return PermissionManagerApis.checkPermission(permissionName, uid);
        } catch (NoSuchMethodError e) {
            IPermissionManager pm = permissionManager();
            if (pm == null) return PackageManager.PERMISSION_DENIED;

            for (Method method : ShapedCalls.overloads(IPermissionManager.class, "checkPermission")) {
                ShapedCalls.Invocation outcome = ShapedCalls.invokeFirst(TAG, method, pm,
                        new Object[]{permissionName, DEVICE_ID_DEFAULT, uid},
                        new Object[]{permissionName, uid});
                if (outcome.ran && outcome.result instanceof Integer) {
                    return (Integer) outcome.result;
                }
            }

            IPackageManager npm = packageManager();
            if (npm != null) {
                for (Method method : ShapedCalls.overloads(IPackageManager.class, "checkUidPermission")) {
                    ShapedCalls.Invocation outcome = ShapedCalls.invokeFirst(TAG, method, npm,
                            new Object[]{uid, permissionName},
                            new Object[]{permissionName, uid});
                    if (outcome.ran && outcome.result instanceof Integer) {
                        return (Integer) outcome.result;
                    }
                }
            }
            return PackageManager.PERMISSION_DENIED;
        } catch (Throwable tr) {
            Log.w(TAG, "checkPermission for a uid failed", tr);
            return PackageManager.PERMISSION_DENIED;
        }
    }

    /** Grants a runtime permission, and says whether the platform was reached. */
    public static boolean grantRuntimePermission(@NonNull String packageName, @NonNull String permissionName,
                                                 int userId) {
        try {
            PermissionManagerApis.grantRuntimePermission(packageName, permissionName, userId);
            return true;
        } catch (NoSuchMethodError e) {
            IPermissionManager pm = permissionManager();
            if (pm == null) return false;

            for (Method method : ShapedCalls.overloads(IPermissionManager.class, "grantRuntimePermission")) {
                if (ShapedCalls.invokeFirst(TAG, method, pm,
                        new Object[]{packageName, permissionName, DEVICE_ID_DEFAULT, userId},
                        new Object[]{packageName, permissionName, userId},
                        new Object[]{packageName, permissionName, DEVICE_ID_DEFAULT, userId, CALLER},
                        new Object[]{packageName, permissionName, DEVICE_ID_DEFAULT_STRING, userId, CALLER}
                ).ran) {
                    return true;
                }
            }

            ServerLog.mark("could not grant " + permissionName + " to " + packageName
                    + ": no grantRuntimePermission signature on this platform accepted it");
            return false;
        } catch (Throwable tr) {
            Log.w(TAG, "grantRuntimePermission failed", tr);
            return false;
        }
    }

    /** Revokes a runtime permission, and says whether the platform was reached. */
    public static boolean revokeRuntimePermission(@NonNull String packageName, @NonNull String permissionName,
                                                  int userId) {
        try {
            PermissionManagerApis.revokeRuntimePermission(packageName, permissionName, userId);
            return true;
        } catch (NoSuchMethodError e) {
            IPermissionManager pm = permissionManager();
            if (pm == null) return false;

            for (Method method : ShapedCalls.overloads(IPermissionManager.class, "revokeRuntimePermission")) {
                if (ShapedCalls.invokeFirst(TAG, method, pm,
                        new Object[]{packageName, permissionName, DEVICE_ID_DEFAULT, userId, CALLER},
                        new Object[]{packageName, permissionName, DEVICE_ID_DEFAULT_STRING, userId, CALLER},
                        new Object[]{packageName, permissionName, DEVICE_ID_DEFAULT, userId},
                        new Object[]{packageName, permissionName, userId}
                ).ran) {
                    return true;
                }
            }

            ServerLog.mark("could not revoke " + permissionName + " from " + packageName
                    + ": no revokeRuntimePermission signature on this platform accepted it");
            return false;
        } catch (Throwable tr) {
            Log.w(TAG, "revokeRuntimePermission failed", tr);
            return false;
        }
    }
}
