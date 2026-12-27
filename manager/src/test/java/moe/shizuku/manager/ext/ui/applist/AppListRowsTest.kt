package moe.shizuku.manager.ext.ui.applist

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import moe.shizuku.manager.R
import moe.shizuku.manager.ext.ui.AppListAction
import moe.shizuku.manager.ext.ui.AppListApp
import moe.shizuku.manager.ext.ui.AppListKey
import moe.shizuku.manager.ext.ui.AppListRow
import moe.shizuku.manager.ext.ui.AppListState
import moe.shizuku.manager.ext.ui.AppListStates
import moe.shizuku.manager.ext.ui.UiNode
import moe.shizuku.manager.ui.filter.FilterFields
import moe.shizuku.manager.ui.screen.AppKind
import moe.shizuku.manager.ui.screen.KIND_DEFAULT_WITH_UNINSTALLED
import moe.shizuku.manager.ui.screen.SortOrder
import moe.shizuku.manager.ui.screen.kindField
import moe.shizuku.manager.users.AppCopy
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppListRowsTest {
    private val off = AppListState("off", "Off")
    private val on = AppListState("on", "On")

    private fun copy(name: String, flags: Int = ApplicationInfo.FLAG_INSTALLED, apk: String? = "/app", user: Int = 0) =
        AppCopy(
            UserPackage(UserId(user), name),
            PackageInfo().apply {
                packageName = name
                applicationInfo =
                    ApplicationInfo().apply {
                        this.flags = flags
                        enabled = true
                        sourceDir = apk
                    }
            },
        )

    private fun rows(vararg copies: AppCopy) = listedApps(copies.toList(), showsUninstalled = true)

    private fun list(apps: Map<AppListKey, AppListApp> = emptyMap()) =
        UiNode.AppList(
            id = "list",
            states = AppListStates.Switched(off, on),
            apps = apps,
            actions = emptyList(),
            showsUninstalled = true,
            isClickable = false,
            enabled = true,
            loading = false,
        )

    private fun List<ListedApp>.names() = map { it.app.packageName }

    private val system = copy("sys", ApplicationInfo.FLAG_INSTALLED or ApplicationInfo.FLAG_SYSTEM)
    private val goneSystem = copy("gone", ApplicationInfo.FLAG_SYSTEM)
    private val dataOnly = copy("data.only", flags = 0, apk = null)

    @Test
    fun `an uninstalled app is listed when asked for and still on the phone`() {
        val copies = listOf(system, goneSystem, dataOnly)

        assertEquals(listOf("sys"), listedApps(copies, showsUninstalled = false).names())
        assertEquals(listOf("sys", "gone"), listedApps(copies, showsUninstalled = true).names())
    }

    @Test
    fun `an uninstalled system app is only uninstalled`() {
        val (installed, gone) = rows(system, goneSystem)

        assertEquals(setOf(AppKind.UNINSTALLED), gone.kinds(emptySet()))
        assertEquals(listOf(R.string.uninstalled), factChips(gone).map { it.first })
        assertEquals(setOf(AppKind.SYSTEM), installed.kinds(emptySet()))
        assertEquals(listOf(R.string.system), factChips(installed).map { it.first })
    }

    @Test
    fun `a list with uninstalled apps starts with them and system apps out of the way`() {
        val fields = FilterFields(listOf(kindField(withUninstalled = true) { row: ListedApp -> row.kinds(emptySet()) }))
        val shown = rows(system, goneSystem, copy("mine")).filter { KIND_DEFAULT_WITH_UNINSTALLED.matches(it, fields) }

        assertEquals(listOf("mine"), shown.names())
        assertEquals(KIND_DEFAULT_WITH_UNINSTALLED, KIND_DEFAULT_WITH_UNINSTALLED.within(fields))
    }

    @Test
    fun `an app is in the state that the extension gives it for that user, or in the first`() {
        val (own, work) = rows(copy("a"), copy("a", user = 10))
        val list = list(mapOf(AppListKey("a", 10) to AppListApp("on", emptyList())))

        assertEquals(off, list.stateOf(own.app))
        assertEquals(on, list.stateOf(work.app))
        assertEquals(setOf(work.app), list.changedApps(listOf(own, work)))
        assertNull(list().copy(states = AppListStates.None).stateOf(own.app))
    }

    @Test
    fun `pinned apps come first, then those that were switched on, each part sorted`() {
        val all = rows(copy("d"), copy("c"), copy("b"), copy("a"))
        val first = RowsFirst(pinned = setOf(all[1].app), changed = setOf(all[0].app, all[2].app))

        assertEquals(listOf("c", "b", "d", "a"), all.shownRows("", SortOrder.ALPHABETICAL, first, ::name).names())
    }

    @Test
    fun `the search looks at names and packages and not at what the extension wrote`() {
        val all = rows(copy("com.bank"), copy("com.shop"))
        val found = { query: String ->
            all.shownRows(query, SortOrder.ALPHABETICAL, RowsFirst(emptySet(), emptySet())) {
                    if (it.app.packageName == "com.shop") "Groceries" else "Money"
                }
                .names()
        }

        assertEquals(listOf("com.shop"), found(" groc "))
        assertEquals(listOf("com.bank"), found("BANK"))
        assertEquals(emptyList<String>(), found("chip"))
    }

    @Test
    fun `restore is for uninstalled apps and uninstall for the others`() {
        val picked = rows(system, goneSystem)
        fun action(applies: AppListAction.Applies) = AppListAction("a", "A", null, applies, isOnRow = false)

        assertEquals(listOf("sys"), picked.filter(action(INSTALLED)::isFor).names())
        assertEquals(listOf("gone"), picked.filter(action(UNINSTALLED)::isFor).names())
    }

    @Test
    fun `the extension hears whose app it is and whether it is installed`() {
        val gone = rows(copy("gone", ApplicationInfo.FLAG_SYSTEM, user = 10)).single()

        assertEquals(AppListRow(AppListKey("gone", 10), "Gone", isInstalled = false), gone.row("Gone"))
    }

    private fun name(row: ListedApp) = row.app.packageName
}
