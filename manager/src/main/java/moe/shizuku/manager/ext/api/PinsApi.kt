package moe.shizuku.manager.ext.api

import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.manage.PinnedApps

/** The apps pinned to the top, which every screen and extension shares. */
internal fun pinsApi(): ApiNamespace =
    apiNamespace("pins") {
        on("list") { PinnedApps.all().toList().pageOf(args.page(LIST_ROWS_MAX)) { it.lua() } }
        on("toggle") { PinnedApps.toggle(args.app()).lua() }
        on("clear") {
            PinnedApps.clear()
            LuaValue.Nil
        }
    }
