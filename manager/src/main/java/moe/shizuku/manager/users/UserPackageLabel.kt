package moe.shizuku.manager.users

import android.content.Context
import moe.shizuku.manager.users.ui.userName
import moe.shizuku.manager.users.ui.withUserOf

/** The app's own name, the same for every user's copy. */
internal fun Context.nameOf(app: UserPackage): String =
    runCatching { packageManager.getApplicationInfo(app.packageName, 0).loadLabel(packageManager).toString() }
        .getOrNull()
        ?.takeIf { it.isNotBlank() } ?: app.packageName

/** The user whose copy [app] is; null when that is this one. */
internal fun Context.otherUserOf(app: UserPackage): String? =
    if (app.user == UserId.self()) null else userName(resources, app.user, Users.known.value[app.user]?.name)

/** Another user's copy carries its user's name, so the main copy and the work copy read apart. */
internal fun Context.labelOf(app: UserPackage): String =
    withUserOf(app, nameOf(app), UserId.self()) { otherUserOf(app).orEmpty() }
