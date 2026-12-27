package moe.shizuku.manager.toolbox.install

import java.util.concurrent.atomic.AtomicReference

internal data class IncomingPackages(val paths: List<String>, val unread: List<String>)

/** The packages that a file manager sent to the installer. The last ones count. */
internal object InstallInbox {
    private val waiting = AtomicReference<IncomingPackages?>(null)

    fun put(paths: List<String>, unread: List<String>) = waiting.set(IncomingPackages(paths, unread))

    /** Each is handed out once. */
    fun take(): IncomingPackages? = waiting.getAndSet(null)
}
