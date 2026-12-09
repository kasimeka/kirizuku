package moe.shizuku.manager.manage

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.WifiEvent
import moe.shizuku.manager.log.WifiWhat
import moe.shizuku.manager.shell.ShellSession
import moe.shizuku.manager.utils.ShizukuStateMachine

/** Writes through `cmd wifi`, which exits 0 either way, so every write is read back. Keys come from [WifiPasswords]. */
object WifiControl {

    data class Entry(val id: Int, val ssid: String, val security: String)

    data class State(val enabled: Boolean, val connected: String?)

    /** `connect-network` exits 0 with the radio off too. */
    enum class Join {
        CONNECTED,
        RADIO_OFF,
        FAILED,
    }

    private const val LIST = "cmd wifi list-networks"
    private const val STATUS = "cmd wifi status"

    private sealed interface StatusRead {
        data class Read(val state: State) : StatusRead

        data class Unreadable(val printed: String) : StatusRead

        data object Failed : StatusRead
    }

    suspend fun state(): State? {
        // Asked twice: a freshly spawned shell can answer short.
        val first = readStatus()
        return when (val read = if (first is StatusRead.Unreadable) readStatus() else first) {
            is StatusRead.Read -> read.state
            is StatusRead.Unreadable -> {
                Log.event(WifiEvent(WifiWhat.STATUS_UNREADABLE))
                null
            }
            StatusRead.Failed -> null
        }
    }

    private suspend fun readStatus(): StatusRead {
        val (code, printed) = runCommand(STATUS) ?: return StatusRead.Failed
        if (code != 0) return StatusRead.Failed
        val state = WifiCli.stateOf(printed) ?: return StatusRead.Unreadable(printed)

        Log.event(WifiEvent(WifiWhat.STATUS_READ, exitCode = code, joined = state.connected != null))
        return StatusRead.Read(state)
    }

    /** Null when there is no shell. */
    suspend fun saved(): List<Entry>? =
        runCommand(LIST)?.let { (code, printed) ->
            if (code != 0) return@let null
            val entries = WifiCli.entries(printed)
            Log.event(WifiEvent(WifiWhat.LIST_READ, exitCode = code, count = entries.size))
            entries
        }

    /** [security] is [WifiPasswords.SavedNetwork.security]. */
    suspend fun connect(ssid: String, security: String, password: String): Join {
        val before = state()
        return if (before?.enabled == false) {
            Log.event(WifiEvent(WifiWhat.CONNECT_RADIO_OFF))
            Join.RADIO_OFF
        } else {
            join(ssid, security, password, before?.enabled)
        }
    }

    private suspend fun join(ssid: String, security: String, password: String, radioEnabled: Boolean?): Join {
        val result =
            runCommand(WifiCli.networkCommand("connect-network", ssid, security, password)) ?: return Join.FAILED

        val after = state()
        val verdict = WifiCli.joinVerdict(radioEnabled, result.first, after?.connected, ssid)

        val answer = if (verdict == Join.FAILED && after?.enabled == false) Join.RADIO_OFF else verdict

        Log.event(WifiEvent(WifiWhat.CONNECTED, exitCode = result.first, joined = answer == Join.CONNECTED))
        return answer
    }

    private suspend fun add(network: WifiBackup.Network): Boolean {
        val command = buildString {
            append(WifiCli.networkCommand("add-network", network.ssid, network.security, network.password))
            if (network.hidden) append(" -h")
            if (!network.autojoin) append(" -d")
        }

        val result = runCommand(command) ?: return false
        if (result.first != 0) Log.event(WifiEvent(WifiWhat.ADD_FAILED, exitCode = result.first))
        return result.first == 0
    }

    /** How many the phone has now, from one listing after the whole file. */
    suspend fun importAll(networks: List<WifiBackup.Network>): Int {
        networks.forEach { network ->
            val _ = runCatching { add(network) }
        }

        val names = saved().orEmpty().map { it.ssid.lowercase() }.toSet()
        val present = networks.count { it.ssid.lowercase() in names }
        Log.event(WifiEvent(WifiWhat.IMPORTED, count = present, total = networks.size))
        return present
    }

    /** By id: two configs can share a name. */
    suspend fun forget(id: Int): Boolean {
        val result = runCommand("cmd wifi forget-network $id") ?: return false
        val gone = saved()?.none { it.id == id } == true
        Log.event(WifiEvent(WifiWhat.FORGOTTEN, exitCode = result.first, count = if (gone) 1 else 0))
        return gone
    }

    /** Null when there was no shell. */
    suspend fun enable(): Boolean? {
        val result = runCommand("cmd wifi set-wifi-enabled enabled") ?: return null
        return result.first == 0
    }

    suspend fun forgetAll(): Int {
        val before = saved() ?: return 0
        val forgotten = before.count { entry ->
            runCommand("cmd wifi forget-network ${entry.id}")
            saved()?.none { it.id == entry.id } == true
        }
        Log.event(WifiEvent(WifiWhat.ALL_FORGOTTEN, count = forgotten, total = before.size))
        return forgotten
    }

    /** (exit code, output), or null when Shizuku is not running. */
    private suspend fun runCommand(command: String): Pair<Int, String>? =
        withContext(Dispatchers.IO) {
            if (!ShizukuStateMachine.isRunning()) return@withContext null

            val printed = StringBuilder()

            val code =
                runCatching {
                        ShellSession().run(command) { line ->
                            printed.append(line.text).append('\n')
                        }
                    }
                    .getOrElse { throwable ->
                        Log.event(WifiEvent(WifiWhat.COMMAND_DID_NOT_RUN, error = ErrorClass.of(throwable)))
                        return@withContext null
                    }

            // Never the command: it can carry a network's password.
            if (code != 0) Log.event(WifiEvent(WifiWhat.COMMAND_FAILED, exitCode = code))
            code to printed.toString()
        }
}
