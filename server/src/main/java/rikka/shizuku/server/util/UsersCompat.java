package rikka.shizuku.server.util;

import android.content.pm.UserInfo;
import android.os.IUserManager;
import android.os.ServiceManager;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import rikka.shizuku.server.ServerLog;

/**
 * {@code IUserManager#getUsers} in both shapes (one boolean to Android 10, three since): the compat library tries only
 * one per release, and its {@code getUserIdsNoThrow} silently answers {@code {0}} on a mismatch, hiding work profiles.
 */
public final class UsersCompat {

    private static final String TAG = "ShizukuUsersCompat";

    private static final Object[] THREE_BOOLEANS = {true, true, true};
    private static final Object[] ONE_BOOLEAN = {true};

    private static volatile IUserManager sUserManager;
    private static volatile boolean sUserManagerFailed;

    private UsersCompat() {
    }

    @Nullable
    private static IUserManager userManager() {
        if (sUserManager == null && !sUserManagerFailed) {
            synchronized (UsersCompat.class) {
                if (sUserManager == null && !sUserManagerFailed) {
                    try {
                        sUserManager = IUserManager.Stub.asInterface(ServiceManager.getService("user"));
                    } catch (Throwable tr) {
                        sUserManagerFailed = true;
                        Log.w(TAG, "no user manager to ask", tr);
                    }
                }
            }
        }
        return sUserManager;
    }

    /** As the library's {@code getUserIdsNoThrow}: never throws, never empty (user 0 when nothing is read). */
    @NonNull
    public static Collection<Integer> getUserIdsNoThrow() {
        IUserManager um = userManager();
        if (um == null) {
            return Collections.singletonList(0);
        }

        for (Method method : ShapedCalls.overloads(IUserManager.class, "getUsers")) {
            ShapedCalls.Invocation outcome = ShapedCalls.invokeFirst(TAG, method, um, THREE_BOOLEANS, ONE_BOOLEAN);
            if (!outcome.ran) {
                continue;
            }

            List<?> users = outcome.result instanceof List
                    ? (List<?>) outcome.result
                    : Collections.emptyList();

            Set<Integer> ids = new LinkedHashSet<>();
            for (Object user : users) {
                if (user instanceof UserInfo) {
                    ids.add(((UserInfo) user).id);
                }
            }

            if (!ids.isEmpty()) {
                Log.i(TAG, "users on this device: " + ids);
                return ids;
            }
        }

        ServerLog.mark("could not read the users of this device: no getUsers signature accepted "
                + "the call, so apps belonging to any user other than the primary are not listed");
        return Collections.singletonList(0);
    }

    /** Null when unknown. Before the unlock the package manager lists only direct-boot aware apps. */
    @Nullable
    public static Boolean isUserUnlocked(int userId) {
        IUserManager um = userManager();
        if (um == null) {
            return null;
        }
        try {
            return um.isUserUnlocked(userId);
        } catch (Throwable tr) {
            Log.w(TAG, "could not ask whether user " + userId + " is unlocked", tr);
            return null;
        }
    }
}
