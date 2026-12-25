package moe.shizuku.manager.ext.cap

import android.content.Context
import android.os.Build
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.manage.AppFirewall
import moe.shizuku.manager.manage.FirewallChain
import moe.shizuku.manager.manage.FirewallList
import moe.shizuku.manager.manage.gate.BlockedGates
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage

/** Firewall capability wrapping [AppFirewall], [FirewallChain], [FirewallList], and [BlockedGates]. */
class FirewallCapability(private val context: Context) : CapabilityProvider {
    override val capability: Capability = Capability.FIREWALL
    override val sliceName: String = "firewall"

    override fun requiresRuntimeGrant(method: String): Boolean =
        method !in setOf("is_supported", "is_active", "is_chain_on", "read_state")

    override fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue {
        val map = args.asMapOrNull().orEmpty()
        return when (method) {
            "is_supported" ->
                LuaValue.Bool(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU || FirewallChain.isAvailable())
            "is_active" -> LuaValue.Bool(FirewallList.readFirewallBlockedInstalled().isNotEmpty())
            "is_chain_on" -> FirewallChain.isOn()?.let(LuaValue::Bool) ?: LuaValue.Nil
            "set_chain_on" -> {
                val on = map["on"].asBoolOrNull() ?: false
                val ok = FirewallChain.setOn(on)
                (if (ok) on else FirewallChain.isOn())?.let(LuaValue::Bool) ?: LuaValue.Nil
            }
            "read_state" ->
                LuaValue.map(
                    "gate_on" to LuaValue.Bool(BlockedGates.isEnabled(GATE_KEY)),
                    "mobile_only_supported" to LuaValue.Bool(AppFirewall.supportsMobileOnly()),
                    "blocked" to encodeSet(FirewallList.readFirewallBlockedInstalled()),
                    "mobile_only" to encodeSet(FirewallList.readFirewallMobileOnly()),
                )
            "set_blocked" -> {
                val app = parseApp(map)
                val block = map["block"].asBoolOrNull() ?: false
                LuaValue.Bool(AppFirewall.setNetworkBlocked(context, app, block))
            }
            "set_mobile_only" -> {
                val app = parseApp(map)
                val on = map["on"].asBoolOrNull() ?: false
                LuaValue.Bool(AppFirewall.setFirewallMobileOnly(context, app, on))
            }
            "set_gate" -> {
                val on = map["on"].asBoolOrNull() ?: false
                val ok =
                    BlockedGates.set(GATE_KEY, on, FirewallList::readFirewallBlockedInstalled) { app, block ->
                        AppFirewall.setNetworkBlocked(context, app, block)
                    }
                LuaValue.Bool(ok)
            }
            else -> throw IllegalArgumentException("unknown firewall method: $method")
        }
    }

    private fun parseApp(map: Map<String, LuaValue>): UserPackage {
        val pkg = requireNotNull(map["package_name"].asStrOrNull()) { "package_name is required" }
        val user = UserId(map["user_id"].asIntOrNull() ?: 0)
        return UserPackage(user, pkg)
    }

    private fun encodeSet(apps: Set<UserPackage>): LuaValue =
        LuaValue.Array(
            apps.map { up ->
                LuaValue.map(
                    "package_name" to LuaValue.of(up.packageName),
                    "user_id" to LuaValue.of(up.user.value),
                )
            }
        )

    private companion object {
        const val GATE_KEY = "FIREWALL"
    }
}
