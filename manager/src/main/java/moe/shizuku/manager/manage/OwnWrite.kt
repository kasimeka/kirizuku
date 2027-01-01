package moe.shizuku.manager.manage

/**
 * The last value this process wrote to a setting that Android 17 does not let it read. Any change of the setting is
 * told of, without who made it, so one that comes [OWN_CHANGE_MS_MAX] after the write is somebody else's.
 */
internal class OwnWrite {
    private data class Written(val isOn: Boolean, val atMs: Long)

    @Volatile private var written: Written? = null

    val isOn: Boolean?
        get() = written?.isOn

    /** Null where the write was refused. */
    fun wrote(isOn: Boolean?, nowMs: Long) {
        written = isOn?.let { Written(it, nowMs) }
    }

    fun settingChanged(nowMs: Long) {
        if (written?.let { nowMs - it.atMs > OWN_CHANGE_MS_MAX } == true) written = null
    }

    internal companion object {
        const val OWN_CHANGE_MS_MAX = 2_000L
    }
}
