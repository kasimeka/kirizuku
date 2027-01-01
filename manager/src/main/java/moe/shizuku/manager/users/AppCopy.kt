package moe.shizuku.manager.users

import android.content.pm.PackageInfo

/**
 * One user's copy of an app, as a list row holds it: [app] says whose it is even where [info] has no application record
 * and so no uid to tell.
 */
data class AppCopy(val app: UserPackage, val info: PackageInfo)
