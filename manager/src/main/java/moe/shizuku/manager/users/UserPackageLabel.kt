package moe.shizuku.manager.users

import android.content.Context
import moe.shizuku.manager.users.ui.userName
import moe.shizuku.manager.users.ui.withUserOf

/** Another user's copy carries its user's name, so the main copy and the work copy read apart. */
internal fun Context.labelOf(app: UserPackage): String {
    val name =
        runCatching { packageManager.getApplicationInfo(app.packageName, 0).loadLabel(packageManager).toString() }
            .getOrNull()
            ?.takeIf { it.isNotBlank() } ?: app.packageName
    val known = Users.known.value
    return withUserOf(app, name, UserId.self()) { userName(resources, it, known[it]?.name) }
}
