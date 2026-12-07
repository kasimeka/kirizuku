package moe.shizuku.stub;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Passes requests for the original package on to the hidden copy. The caller's binder travels in the request, so the
 * copy answers it directly.
 */
public final class StubForwarding {

    public static final String TAG = "ShizukuStub";

    public static final String TARGET_META_DATA = "moe.shizuku.stub.target";

    private StubForwarding() {
    }

    @Nullable
    public static String target(@NonNull Context context) {
        try {
            ApplicationInfo info = context.getPackageManager()
                    .getApplicationInfo(context.getPackageName(), PackageManager.GET_META_DATA);
            if (info == null || info.metaData == null) return null;

            String declared = info.metaData.getString(TARGET_META_DATA);

            // Forwarding to itself would loop.
            if (declared == null || declared.equals(context.getPackageName())) return null;

            return declared;
        } catch (Throwable tr) {
            Log.w(TAG, "Could not read the package this stub forwards to", tr);
            return null;
        }
    }

    /** The component is cleared: the platform fills it in for a cold receiver, and it outranks the package. */
    @NonNull
    public static Intent forwarded(@NonNull Intent intent, @NonNull String target) {
        return new Intent(intent)
                .setComponent(null)
                .setPackage(target)
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
    }

    /** The leading package name translated to the copy's, which it compares actions against. */
    @Nullable
    public static String translatedAction(@Nullable String action, @NonNull String ownPackage,
                                          @NonNull String target) {
        if (action == null || !action.startsWith(ownPackage + ".")) return null;

        return target + action.substring(ownPackage.length());
    }
}
