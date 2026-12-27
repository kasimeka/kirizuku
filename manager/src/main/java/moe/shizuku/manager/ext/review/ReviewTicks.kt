package moe.shizuku.manager.ext.review

/** Everything an extension wants to change, all ticked until the user unticks some. */
internal data class ReviewTicks<K>(val all: List<K>, private val unticked: Set<K> = emptySet()) {
    /** What the extension may go on with. */
    val ticked: Set<K> = all.filterTo(LinkedHashSet()) { it !in unticked }

    fun with(key: K, isTicked: Boolean): ReviewTicks<K> =
        copy(unticked = if (isTicked) unticked - key else unticked + key)
}
