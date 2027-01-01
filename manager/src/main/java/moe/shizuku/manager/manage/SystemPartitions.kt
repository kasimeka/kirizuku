package moe.shizuku.manager.manage

import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell

/**
 * Whether the system's own partitions can be changed, for the processes of Shizuku; the rest of Android goes on seeing
 * them as they were mounted. Only root may, and a restart of the phone mounts them read-only again. Blocking.
 */
internal object SystemPartitions {
    data class Mounted(val path: String, val device: String, val type: String, val isWritable: Boolean)

    sealed interface Change {
        data object Done : Change

        /** Nothing but another system image changes that; [reason] is for the user. */
        data class Impossible(val reason: String) : Change

        data object Refused : Change
    }

    private val PATHS = setOf("/", "/system", "/system_ext", "/product", "/vendor", "/odm")

    /** Of these no file can be changed, whatever they are mounted as. */
    private val READ_ONLY_TYPES = setOf("erofs", "squashfs")

    fun isWritable(shell: Shell = ShizukuShell): Boolean = mounted(shell).any { it.isWritable }

    private fun mounted(shell: Shell) = mountedIn(shell.output("cat /proc/mounts").orEmpty())

    /** From `/proc/mounts`, where the last one on a path is what is seen there. */
    internal fun mountedIn(mounts: String): List<Mounted> =
        mounts
            .lines()
            .mapNotNull(MOUNT::find)
            .map { it.groupValues.drop(1) }
            .associateBy({ (_, path) -> path }) { fields ->
                val (device, path, type) = fields
                Mounted(path, device, type, isWritable = "rw" in fields.last().split(','))
            }
            .values
            .filter { it.path in PATHS }

    /** Device, path, type and options. */
    private val MOUNT = Regex("""^(\S+) (\S+) (\S+) (\S+)""")

    fun setWritable(writable: Boolean, shell: Shell = ShizukuShell): Change {
        val before = mounted(shell)
        val candidates =
            if (writable) before.filter { it.type !in READ_ONLY_TYPES } else before.filter { it.isWritable }
        if (candidates.isEmpty()) {
            return if (writable)
                Change.Impossible("this phone's system partitions are of a kind that cannot be written")
            else Change.Done
        }
        val mode = if (writable) "rw" else "ro"
        candidates.forEach {
            val _ = shell.ok("mount -o remount,$mode ${it.path}")
        }
        val after = mounted(shell)
        return when {
            writable && after.any { it.isWritable } -> Change.Done
            !writable && after.none { it.isWritable } -> Change.Done
            writable && candidates.all { shell.output("blockdev --getro ${it.device}") == "1" } ->
                Change.Impossible("verified boot keeps this phone's system partitions read-only")
            else -> Change.Refused
        }
    }
}
