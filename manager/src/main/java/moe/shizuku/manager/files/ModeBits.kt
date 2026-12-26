package moe.shizuku.manager.files

/** Pure POSIX mode bit conversions (file kind, symbolic rwx string, octal string, and permission matrix). */
object ModeBits {
    private const val S_IFMT = 0xF000
    private const val S_IFIFO = 0x1000
    private const val S_IFCHR = 0x2000
    private const val S_IFDIR = 0x4000
    private const val S_IFBLK = 0x6000
    private const val S_IFREG = 0x8000
    private const val S_IFLNK = 0xA000
    private const val S_IFSOCK = 0xC000

    private const val S_ISUID = 0x0800
    private const val S_ISGID = 0x0400
    private const val S_ISVTX = 0x0200

    private const val S_IRUSR = 0x0100
    private const val S_IWUSR = 0x0080
    private const val S_IXUSR = 0x0040
    private const val S_IRGRP = 0x0020
    private const val S_IWGRP = 0x0010
    private const val S_IXGRP = 0x0008
    private const val S_IROTH = 0x0004
    private const val S_IWOTH = 0x0002
    private const val S_IXOTH = 0x0001

    private const val PERM_MASK = 0x0FFF

    enum class EntryKind(val wire: String, val typeChar: Char) {
        REGULAR_FILE("regular_file", '-'),
        DIRECTORY("directory", 'd'),
        SYMLINK("symlink", 'l'),
        SOCKET("socket", 's'),
        FIFO("fifo", 'p'),
        BLOCK_DEVICE("block_device", 'b'),
        CHAR_DEVICE("char_device", 'c'),
        UNKNOWN("unknown", '?'),
        ;

        companion object {
            fun fromWire(value: String): EntryKind = entries.firstOrNull { it.wire == value } ?: UNKNOWN
        }
    }

    data class Matrix(
        val ownerRead: Boolean,
        val ownerWrite: Boolean,
        val ownerExec: Boolean,
        val groupRead: Boolean,
        val groupWrite: Boolean,
        val groupExec: Boolean,
        val otherRead: Boolean,
        val otherWrite: Boolean,
        val otherExec: Boolean,
        val setuid: Boolean = false,
        val setgid: Boolean = false,
        val sticky: Boolean = false,
    ) {
        fun toPermBits(): Int {
            var bits = 0
            if (ownerRead) bits = bits or S_IRUSR
            if (ownerWrite) bits = bits or S_IWUSR
            if (ownerExec) bits = bits or S_IXUSR
            if (groupRead) bits = bits or S_IRGRP
            if (groupWrite) bits = bits or S_IWGRP
            if (groupExec) bits = bits or S_IXGRP
            if (otherRead) bits = bits or S_IROTH
            if (otherWrite) bits = bits or S_IWOTH
            if (otherExec) bits = bits or S_IXOTH
            if (setuid) bits = bits or S_ISUID
            if (setgid) bits = bits or S_ISGID
            if (sticky) bits = bits or S_ISVTX
            return bits
        }
    }

    fun kindOf(mode: Int): EntryKind =
        when (mode and S_IFMT) {
            S_IFREG -> EntryKind.REGULAR_FILE
            S_IFDIR -> EntryKind.DIRECTORY
            S_IFLNK -> EntryKind.SYMLINK
            S_IFSOCK -> EntryKind.SOCKET
            S_IFIFO -> EntryKind.FIFO
            S_IFBLK -> EntryKind.BLOCK_DEVICE
            S_IFCHR -> EntryKind.CHAR_DEVICE
            else -> EntryKind.UNKNOWN
        }

    fun matrixOf(mode: Int): Matrix =
        Matrix(
            ownerRead = (mode and S_IRUSR) != 0,
            ownerWrite = (mode and S_IWUSR) != 0,
            ownerExec = (mode and S_IXUSR) != 0,
            groupRead = (mode and S_IRGRP) != 0,
            groupWrite = (mode and S_IWGRP) != 0,
            groupExec = (mode and S_IXGRP) != 0,
            otherRead = (mode and S_IROTH) != 0,
            otherWrite = (mode and S_IWOTH) != 0,
            otherExec = (mode and S_IXOTH) != 0,
            setuid = (mode and S_ISUID) != 0,
            setgid = (mode and S_ISGID) != 0,
            sticky = (mode and S_ISVTX) != 0,
        )

    fun toOctalString(mode: Int): String = (mode and PERM_MASK).toString(8).padStart(4, '0')

    fun toSymbolic(mode: Int): String {
        val m = matrixOf(mode)
        val out = CharArray(10)
        out[0] = kindOf(mode).typeChar
        out[1] = if (m.ownerRead) 'r' else '-'
        out[2] = if (m.ownerWrite) 'w' else '-'
        out[3] =
            when {
                m.setuid && m.ownerExec -> 's'
                m.setuid -> 'S'
                m.ownerExec -> 'x'
                else -> '-'
            }
        out[4] = if (m.groupRead) 'r' else '-'
        out[5] = if (m.groupWrite) 'w' else '-'
        out[6] =
            when {
                m.setgid && m.groupExec -> 's'
                m.setgid -> 'S'
                m.groupExec -> 'x'
                else -> '-'
            }
        out[7] = if (m.otherRead) 'r' else '-'
        out[8] = if (m.otherWrite) 'w' else '-'
        out[9] =
            when {
                m.sticky && m.otherExec -> 't'
                m.sticky -> 'T'
                m.otherExec -> 'x'
                else -> '-'
            }
        return String(out)
    }

    fun parseOctal(value: String): Int? {
        val trimmed = value.trim()
        if (trimmed.isEmpty() || trimmed.length > 4) return null
        if (!trimmed.all { it in '0'..'7' }) return null
        return trimmed.toIntOrNull(8)?.takeIf { it in 0..PERM_MASK }
    }
}
