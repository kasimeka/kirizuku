package moe.shizuku.manager.ext.cap

import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.manage.PinnedApps
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage

/** Shared pinned-apps capability backed by [PinnedApps]. */
class PinsCapability : CapabilityProvider {
    override val capability: Capability = Capability.PINS
    override val sliceName: String = "pins"

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val map = args.asMapOrNull().orEmpty()
        return when (method) {
            "all" ->
                LuaValue.Array(
                    PinnedApps.all().map { up ->
                        LuaValue.map(
                            "package_name" to LuaValue.of(up.packageName),
                            "user_id" to LuaValue.of(up.user.value),
                        )
                    }
                )
            "toggle" -> {
                val pkg = requireNotNull(map["package_name"].asStrOrNull()) { "pins.toggle requires package_name" }
                val userId = map["user_id"].asIntOrNull() ?: 0
                val up = UserPackage(UserId(userId), pkg)
                LuaValue.Bool(PinnedApps.toggle(up))
            }
            "clear" -> {
                PinnedApps.clear()
                LuaValue.Bool(true)
            }
            else -> throw IllegalArgumentException("unknown pins method: $method")
        }
    }
}
