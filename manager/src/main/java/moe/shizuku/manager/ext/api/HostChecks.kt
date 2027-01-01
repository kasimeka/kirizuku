package moe.shizuku.manager.ext.api

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import moe.shizuku.manager.authorization.AskedServer
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.review.ExtensionReviews
import moe.shizuku.manager.ext.review.Review
import moe.shizuku.manager.ext.review.Reviewed
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.WithoutRoot

internal const val LIST_ROWS_MAX = 1_024

internal const val BYTES_PER_KIB = 1_024

internal fun isShizukuRunning(): Boolean {
    ShizukuStateMachine.update()
    return ShizukuStateMachine.isRunning()
}

internal fun requireShizuku() {
    if (!isShizukuRunning()) refuse(ApiErrorCode.UNAVAILABLE, "Shizuku is not running")
}

/** Waits for [work], which the call's hold on root goes along with, whatever thread it goes on with. */
internal fun <T> blocking(work: suspend CoroutineScope.() -> T): T = runBlocking(WithoutRoot.element(), work)

/** The answer of a change that has nothing to say but whether it took. */
internal fun changed(done: Boolean, failure: String): LuaValue =
    if (done) LuaValue.Nil else refuse(ApiErrorCode.FAILED, failure)

internal fun ApiCall.ownManifest(): ExtensionManifest =
    ExtensionHost.find(context.extensionId)?.manifest ?: refuse(ApiErrorCode.NOT_FOUND, "the extension is gone")

internal fun ApiArgs.user(): UserId = intOrNull("user_id", 0..Int.MAX_VALUE)?.let(::UserId) ?: UserId.self()

/** `package_name`, for the user in `user_id` or else the one this app runs for. */
internal fun ApiArgs.app(): UserPackage = UserPackage(user(), packageName("package_name").value)

/** One to [LIST_ROWS_MAX] tables in `apps`, each as [app] reads it. */
internal fun ApiArgs.apps(): Set<UserPackage> =
    records("apps", LIST_ROWS_MAX)
        .ifEmpty { refuse(ApiErrorCode.INVALID, "'apps' must be 1 to $LIST_ROWS_MAX tables") }
        .mapTo(LinkedHashSet()) { it.app() }

/** Shows the user all of it and waits, for what they leave ticked. */
internal fun <K> ApiCall.reviewed(review: Review<K>): Set<K> {
    // Before the question: a server that comes during it may run as root, which nobody was asked about.
    val server = AskedServer.now()
    val answer = runBlocking { ExtensionReviews.ask(context.extensionId, review) }
    return answer.allowed(server.isStillThere())
}

internal fun <K> Reviewed<K>.allowed(isSameServer: Boolean): Set<K> =
    when (this) {
        is Reviewed.Allowed ->
            if (isSameServer) keys else refuse(ApiErrorCode.UNAVAILABLE, "Shizuku restarted while the user was asked")
        Reviewed.Refused -> refuse(ApiErrorCode.DENIED, "the user refused")
        Reviewed.NotShown -> refuse(ApiErrorCode.DENIED, "the extension's screen has to be open to ask the user")
        Reviewed.Busy -> refuse(ApiErrorCode.BUSY, "the user is looking at other changes")
    }

internal fun UserPackage.lua(vararg more: Pair<String, LuaValue?>): LuaValue =
    record("package_name" to packageName.lua(), "user_id" to user.value.lua(), *more)
