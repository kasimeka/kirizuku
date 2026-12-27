package moe.shizuku.manager.ui.filter

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import moe.shizuku.manager.ShizukuSettings

/** Per list, prefixed so the keys cannot collide with another setting. */
object ListFilterPreferences {

    private const val PREFIX = "list_filter_"

    fun filter(key: String, defaults: ListFilter): ListFilter =
        ListFilter.decode(ShizukuSettings.getPreferences().getString(PREFIX + key, null), defaults)

    fun setFilter(key: String, filter: ListFilter) {
        ShizukuSettings.getPreferences().edit { putString(PREFIX + key, filter.encode()) }
    }

    /** Of every list whose key starts with [keyPrefix]. */
    fun forgetAll(keyPrefix: String) {
        val preferences = ShizukuSettings.getPreferences()
        val stored = preferences.all.keys.filter { it.startsWith(PREFIX + keyPrefix) }
        preferences.edit { stored.forEach(::remove) }
    }
}

/** Where the filter sheet is open: the list of fields, or one field's values. */
sealed interface FilterPage {
    data object Fields : FilterPage

    data class Values(val field: FieldId) : FilterPage
}

/** The filter as stored, which may name what the list no longer has, and where its sheet is open. */
@Stable
class StoredListFilter internal constructor(private val key: String, initial: ListFilter) {
    var filter by mutableStateOf(initial)
        private set

    var page by mutableStateOf<FilterPage?>(null)

    fun store(filter: ListFilter) {
        this.filter = filter
        ListFilterPreferences.setFilter(key, filter)
    }
}

/**
 * A list's filter read against its [fields]. Made anew each composition, as the fields are; edits go through [set],
 * which stores them under the list's key.
 */
class ListFilterState<R> internal constructor(private val stored: StoredListFilter, val fields: FilterFields<R>) {
    val value: ListFilter = stored.filter.within(fields)

    var page: FilterPage?
        get() = stored.page
        set(page) {
            stored.page = page
        }

    fun matches(row: R): Boolean = value.matches(row, fields)

    fun set(filter: ListFilter) = stored.store(filter)

    /** Straight to the values when there is only one field to choose. */
    fun open() {
        page = fields.all.singleOrNull()?.let { FilterPage.Values(it.id) } ?: FilterPage.Fields
    }
}

/** [fields] may hold nulls for fields a list lacks here, such as User on a device with one user. */
@Composable
fun <R> rememberListFilter(
    listKey: String,
    fields: List<FilterField<R, *>?>,
    defaults: ListFilter = ListFilter.None,
): ListFilterState<R> {
    val stored = remember(listKey) { StoredListFilter(listKey, ListFilterPreferences.filter(listKey, defaults)) }
    return ListFilterState(stored, FilterFields(fields.filterNotNull()))
}
