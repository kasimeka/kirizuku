package moe.shizuku.manager.ui.screen

import android.content.pm.PackageInfo
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ui.filter.DisplayButton
import moe.shizuku.manager.ui.filter.DisplaySwitch

/** The same orders in every app list. */
enum class SortOrder(@param:StringRes val label: Int) {
    /** When the app first appeared on the device. */
    RECENTLY_INSTALLED(R.string.app_management_sort_last_added),

    /** When the APK last changed. */
    RECENTLY_UPDATED(R.string.updated),
    ALPHABETICAL(R.string.app_management_sort_alphabetical),
}

/**
 * Labels are resolved once per app, not per comparison: these lists re-sort on every keystroke. An app's copies in
 * other users stay next to it, so they can be compared.
 */
fun List<PackageInfo>.sortedForDisplay(
    order: SortOrder,
    label: (PackageInfo) -> String,
): List<PackageInfo> = sortedForDisplay(order, { it }, label)

/** As [sortedForDisplay] over package records, for rows that carry one, read off each by [info]. */
fun <T> List<T>.sortedForDisplay(
    order: SortOrder,
    info: (T) -> PackageInfo,
    label: (T) -> String,
): List<T> =
    when (order) {
        RECENTLY_INSTALLED -> sortedByDescending { info(it).firstInstallTime }
        RECENTLY_UPDATED -> sortedByDescending { info(it).lastUpdateTime }
        ALPHABETICAL -> map { it to label(it).lowercase() }.sortedBy { it.second }.map { it.first }
    }.withCopiesTogether { info(it).packageName }

/** Every item of a package moved up to the first one's place, the order otherwise kept. */
internal fun <T> List<T>.withCopiesTogether(packageOf: (T) -> String): List<T> = groupBy(packageOf).values.flatten()

/** Per list, prefixed so the keys cannot collide with another setting. */
object AppSortPreferences {

    private const val ORDER_PREFIX = "labs_sort_order_"
    private const val KEEP_PLACE_PREFIX = "labs_sort_keep_place_"

    fun order(key: String, default: SortOrder): SortOrder {
        val stored = ShizukuSettings.getPreferences().getString(ORDER_PREFIX + key, null)
        return SortOrder.entries.firstOrNull { it.name == stored } ?: default
    }

    fun setOrder(key: String, order: SortOrder) {
        ShizukuSettings.getPreferences().edit { putString(ORDER_PREFIX + key, order.name) }
    }

    fun keepInPlace(key: String): Boolean = ShizukuSettings.getPreferences().getBoolean(KEEP_PLACE_PREFIX + key, false)

    fun setKeepInPlace(key: String, keep: Boolean) {
        ShizukuSettings.getPreferences().edit { putBoolean(KEEP_PLACE_PREFIX + key, keep) }
    }

    /** Of every list whose key starts with [keyPrefix]. */
    fun forgetAll(keyPrefix: String) {
        val preferences = ShizukuSettings.getPreferences()
        val prefixes = listOf(ORDER_PREFIX + keyPrefix, KEEP_PLACE_PREFIX + keyPrefix)
        val stored = preferences.all.keys.filter { key -> prefixes.any(key::startsWith) }
        preferences.edit { stored.forEach(::remove) }
    }
}

@Stable
class AppSortState
internal constructor(
    private val key: String,
    initialOrder: SortOrder,
    initialKeepInPlace: Boolean,
) {
    private var orderState by mutableStateOf(initialOrder)
    private var keepInPlaceState by mutableStateOf(initialKeepInPlace)

    var order: SortOrder
        get() = orderState
        set(value) {
            orderState = value
            AppSortPreferences.setOrder(key, value)
        }

    var keepInPlace: Boolean
        get() = keepInPlaceState
        set(value) {
            keepInPlaceState = value
            AppSortPreferences.setKeepInPlace(key, value)
        }
}

/** [defaultOrder] only applies to a list that has never chosen one. */
@Composable
fun rememberAppSort(
    key: String,
    defaultOrder: SortOrder = ALPHABETICAL,
): AppSortState =
    remember(key) {
        AppSortState(
            key = key,
            initialOrder = AppSortPreferences.order(key, defaultOrder),
            initialKeepInPlace = AppSortPreferences.keepInPlace(key),
        )
    }

/** An app list's Display: the orders every app list shares, then [content] such as [KeepInPlaceSwitch]. */
@Composable
fun AppDisplayButton(
    sort: AppSortState,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    DisplayButton(
        orders = SortOrder.entries,
        order = sort.order,
        orderLabel = { stringResource(it.label) },
        onOrderChange = { sort.order = it },
        modifier = modifier,
        content = content,
    )
}

/** For lists that act on their apps, which put those first unless this is on. */
@Composable
fun KeepInPlaceSwitch(sort: AppSortState) {
    DisplaySwitch(stringResource(R.string.apps_sort_keep_in_place), sort.keepInPlace) { sort.keepInPlace = it }
}
