package moe.shizuku.starter.util

import android.content.AttributionSource
import android.content.IContentProvider
import android.os.Build
import android.os.Bundle
import android.system.Os

object IContentProviderCompat {

    /**
     * `IContentProvider#call` with an attribution source, as Android 12 on takes it, or without, as earlier ones do.
     */
    @Suppress("LongParameterList") // IContentProvider#call's own parameters.
    fun call(
        provider: IContentProvider,
        callingPkg: String?,
        authority: String?,
        method: String?,
        arg: String?,
        extras: Bundle?,
    ): Bundle? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val source = AttributionSource.Builder(Os.getuid()).setPackageName(callingPkg).build()
                return provider.call(source, authority, method, arg, extras)
            } catch (_: LinkageError) {
                // A build whose provider still takes the calling package: asked the old way below.
            }
        }
        return provider.call(callingPkg, null, authority, method, arg, extras)
    }
}
