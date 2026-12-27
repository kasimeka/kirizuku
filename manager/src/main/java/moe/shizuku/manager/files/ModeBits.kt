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
    private const val OCTAL = 8
    private const val OCTAL_DIGITS = 4

    enum class EntryKind(val wire: String, val typeChar: Char) {
        REGULAR_FILE("regular_file", '-'),
        DIRECTORY("directory", 'd'),
        SYMLINK("symlink", 'l'),
        SOCKET("socket", 's'),
        FIFO("fifo", 'p'),
        BLOCK_DEVICE("block_device", 'b'),
        CHAR_DEVICE("char_device", 'c'),
        UNKNOWN("unknown", '?');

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

    fun toOctalString(mode: Int): String = (mode and PERM_MASK).toString(OCTAL).padStart(OCTAL_DIGITS, '0')

    fun toSymbolic(mode: Int): String {
        val m = matrixOf(mode)
        return kindOf(mode).typeChar +
            triplet(m.ownerRead, m.ownerWrite, execute(m.ownerExec, m.setuid, 's')) +
            triplet(m.groupRead, m.groupWrite, execute(m.groupExec, m.setgid, 's')) +
            triplet(m.otherRead, m.otherWrite, execute(m.otherExec, m.sticky, 't'))
    }

    private fun triplet(read: Boolean, write: Boolean, execute: Char): String =
        "${if (read) 'r' else '-'}${if (write) 'w' else '-'}$execute"

    /** The special bit takes the place of the execute bit, in upper case where that is not set. */
    private fun execute(set: Boolean, special: Boolean, letter: Char): Char =
        when {
            special -> if (set) letter else letter.uppercaseChar()
            set -> 'x'
            else -> '-'
        }

    fun parseOctal(value: String): Int? {
        val trimmed = value.trim()
        if (trimmed.isEmpty() || trimmed.length > OCTAL_DIGITS) return null
        if (!trimmed.all { it in '0'..'7' }) return null
        return trimmed.toIntOrNull(OCTAL)?.takeIf { it in 0..PERM_MASK }
    }
}
