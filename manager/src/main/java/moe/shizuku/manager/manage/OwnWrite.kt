package moe.shizuku.manager.manage

import java.util.concurrent.atomic.AtomicReference

/**
 * The last value this process wrote to a setting that Android 17 does not let it read. Any change of the setting is
 * told of, without who made it, so one that comes [OWN_CHANGE_MS_MAX] after the write is somebody else's.
 */
internal class OwnWrite {
    private data class Written(val isOn: Boolean, val atMs: Long)

    private val written = AtomicReference<Written?>(null)

    val isOn: Boolean?
        get() = written.get()?.isOn

    /** Null where the write was refused. */
    fun wrote(isOn: Boolean?, nowMs: Long) {
        written.set(isOn?.let { Written(it, nowMs) })
    }

    fun settingChanged(nowMs: Long) {
        val _ = written.updateAndGet { last -> last?.takeIf { nowMs - it.atMs <= OWN_CHANGE_MS_MAX } }
    }

    internal companion object {
        const val OWN_CHANGE_MS_MAX = 2_000L
    }
}
