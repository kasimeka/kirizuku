package moe.shizuku.manager.files

/** Names the small picture of a file, as it was when it had this size and modification time. */
data class FileThumbnail(val source: Source, val modified: Long, val size: Long, val path: String) {
    enum class Source(val wire: String) {
        IMAGE("image"),
        VIDEO("video"),
        /** What an audio file has embedded. */
        COVER("cover"),
        /** The icon of the app in an APK. */
        APP("app"),
    }

    fun encode(): String = "${source.wire}:$modified:$size:$path"

    companion object {
        private const val FIELDS = 4

        /** 64 MB once decoded. */
        private const val LARGE_PX_MAX = 16_000_000L

        /** The largest texture that every phone draws. */
        private const val LARGE_SIDE_PX_MAX = 8_192

        /** Null for anything but what [encode] makes. */
        fun parse(encoded: String): FileThumbnail? {
            val fields = encoded.split(':', limit = FIELDS)
            if (fields.size != FIELDS) return null
            val (wire, modified, size) = fields
            val path = fields.last()
            return FileThumbnail(
                source = Source.entries.firstOrNull { it.wire == wire } ?: return null,
                modified = modified.toLongOrNull() ?: return null,
                size = size.toLongOrNull() ?: return null,
                path = path.takeIf { it.startsWith('/') } ?: return null,
            )
        }

        /** By how much to divide [width] and [height] so that the shorter one still fills [side]. */
        fun sampleSize(width: Int, height: Int, side: Int): Int {
            var sample = 1
            while (minOf(width, height) / (sample * 2) >= side) sample *= 2
            return sample
        }

        /** By how much to divide [width] and [height] to stay within what a phone can hold and draw. */
        fun sampleSizeWithin(width: Int, height: Int): Int {
            var sample = 1
            while (
                maxOf(width, height) / sample > LARGE_SIDE_PX_MAX ||
                    (width / sample).toLong() * (height / sample) > LARGE_PX_MAX
            ) sample *= 2
            return sample
        }
    }
}
