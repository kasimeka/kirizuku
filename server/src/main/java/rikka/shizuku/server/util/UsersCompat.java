package rikka.shizuku.server.util;

import android.content.pm.UserInfo;
import android.os.IUserManager;
import android.os.ServiceManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import kirizuku.log.Log;
import kirizuku.log.ServerEvent;
import kirizuku.log.ServerWhat;

/**
 * {@code IUserManager#getUsers} in both shapes (one boolean to Android 10, three since): the compat library tries only
 * one per release, and its {@code getUserIdsNoThrow} silently answers {@code {0}} on a mismatch, hiding work profiles.
 */
public final class UsersCompat {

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
                        // Before the record: writing it asks this class whether the user has unlocked.
                        sUserManagerFailed = true;
                        Log.event(ServerEvent.of(ServerWhat.USER_MANAGER_MISSING).withError(tr));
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
            ShapedCalls.Invocation outcome = ShapedCalls.invokeFirst(method, um, THREE_BOOLEANS, ONE_BOOLEAN);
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
                return ids;
            }
        }

        Log.event(ServerEvent.of(ServerWhat.USERS_UNREADABLE));
        return Collections.singletonList(0);
    }

    /**
     * Null when unknown. Before the unlock the package manager lists only direct-boot aware apps. Writes no record:
     * every record asks this.
     */
    @Nullable
    public static Boolean isUserUnlocked(int userId) {
        IUserManager um = userManager();
        if (um == null) {
            return null;
        }
        try {
            return um.isUserUnlocked(userId);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
