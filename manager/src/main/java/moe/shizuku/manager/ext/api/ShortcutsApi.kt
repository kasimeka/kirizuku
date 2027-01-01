package moe.shizuku.manager.ext.api

import android.content.Context
import moe.shizuku.manager.ext.shortcuts.ShortcutEvent
import moe.shizuku.manager.ext.shortcuts.Shortcuts
import moe.shizuku.manager.ext.store.ExtensionHost
import moe.shizuku.manager.ext.vm.LuaValue

internal fun shortcutsApi(app: Context): ApiNamespace =
    apiNamespace("shortcuts") {
        on("status") {
            val events = Shortcuts.of(app, context.extensionId)
            record(
                "events" to LuaValue.Array(events.map { it.wire.lua() }),
                "shizuku_running" to isShizukuRunning().lua(),
                "system_action_waits" to Shortcuts.isSystemActionWaiting(app, events).lua(),
            )
        }
        on("set") {
            val events = args.choices("events", ShortcutEvent.entries) { it.wire }
            requireShizuku()
            if (ExtensionHost.find(context.extensionId)?.manifest?.hooks?.onShortcut != true) {
                refuse(ApiErrorCode.UNSUPPORTED, "the manifest has no 'hooks.on_shortcut'")
            }
            if (!Shortcuts.isAllowed(app, context.extensionId)) {
                refuse(ApiErrorCode.DENIED, "allowed only once, and listening needs a permission that lasts")
            }
            Shortcuts.set(app, context.extensionId, events)
            LuaValue.Nil
        }
        on("clear") {
            Shortcuts.clear(app, context.extensionId)
            LuaValue.Nil
        }
    }
