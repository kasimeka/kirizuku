package moe.shizuku.manager.ext.api

import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.ShizukuStateMachine

internal const val LIST_ROWS_MAX = 1_024

internal const val BYTES_PER_KIB = 1_024

internal fun isShizukuRunning(): Boolean {
    ShizukuStateMachine.update()
    return ShizukuStateMachine.isRunning()
}

internal fun requireShizuku() {
    if (!isShizukuRunning()) refuse(ApiErrorCode.UNAVAILABLE, "Shizuku is not running")
}

/** The answer of a change that has nothing to say but whether it took. */
internal fun changed(done: Boolean, failure: String): LuaValue =
    if (done) LuaValue.Nil else refuse(ApiErrorCode.FAILED, failure)

internal fun ApiCall.ownManifest(): ExtensionManifest =
    ExtensionHost.find(context.extensionId)?.manifest ?: refuse(ApiErrorCode.NOT_FOUND, "the extension is gone")

internal fun ApiArgs.user(): UserId = intOrNull("user_id", 0..Int.MAX_VALUE)?.let(::UserId) ?: UserId.self()

/** `package_name`, for the user in `user_id` or else the one this app runs for. */
internal fun ApiArgs.app(): UserPackage = UserPackage(user(), packageName("package_name").value)

internal fun UserPackage.lua(vararg more: Pair<String, LuaValue?>): LuaValue =
    record("package_name" to packageName.lua(), "user_id" to user.value.lua(), *more)
