package moe.shizuku.manager.profiles

import moe.shizuku.manager.ext.api.PackageName
import moe.shizuku.manager.users.AppUser
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserState
import moe.shizuku.manager.users.Users
import moe.shizuku.manager.utils.Shell
import moe.shizuku.manager.utils.ShizukuShell
import moe.shizuku.manager.utils.shellQuote
import rikka.shizuku.server.UserKind

/** What only the device policy knows of a profile. */
data class ProfilePolicy(val owner: String?, val blocksDebugging: Boolean) {
    /** Why only Android's settings can delete the profile, or null when this can. */
    val keepsIt: String?
        get() = owner?.let { "$it manages this profile, so Android's settings delete it" }

    /** Why nothing inside the profile can be changed, or null when it can. */
    val keepsAdbOut: String?
        get() = if (blocksDebugging) "${owner ?: "the profile"} keeps ADB out of this profile" else null

    companion object {
        /** By user, as [ProfileTool.DESCRIBE] prints them. */
        fun parse(lines: List<String>): Map<UserId, ProfilePolicy> =
            lines
                .mapNotNull { line ->
                    val fields = line.split('\t')
                    val user = fields.first().toIntOrNull()
                    val isBlocked = fields.getOrNull(2)?.toBooleanStrictOrNull()
                    if (user == null || isBlocked == null) null
                    else UserId(user) to ProfilePolicy(fields[1].ifEmpty { null }, isBlocked)
                }
                .toMap()
    }
}

data class WorkProfile(val user: AppUser, val policy: ProfilePolicy) {
    val isPaused: Boolean
        get() = user.state != UserState.RUNNING
}

/** What Android answered, in its own words where it refused. */
sealed interface ProfileAnswer<out T> {
    data class Done<T>(val value: T) : ProfileAnswer<T>

    data class Refused(val why: String) : ProfileAnswer<Nothing>
}

/** The phone's work profiles, as the shell reads and changes them. Blocking. */
class WorkProfiles(
    private val shell: Shell = ShizukuShell,
    private val tool: (List<String>) -> ToolAnswer = { ProfileTool.run(shell, it) },
) {
    fun all(): ProfileAnswer<List<WorkProfile>> {
        val users = Users.allOrNull(shell)?.filter { it.kind == UserKind.WORK_PROFILE } ?: return refused(null)
        if (users.isEmpty()) return ProfileAnswer.Done(emptyList())
        val ids = users.map { it.id.value.toString() }
        return when (val answer = tool(listOf(ProfileTool.DESCRIBE) + ids)) {
            is ToolAnswer.Refused -> refused(answer.why)
            is ToolAnswer.Said -> {
                val policies = ProfilePolicy.parse(answer.lines)
                ProfileAnswer.Done(users.map { WorkProfile(it, policies[it.id] ?: return refused(null)) })
            }
        }
    }

    fun create(name: String): ProfileAnswer<UserId> {
        val said = shell.output("pm create-user --profileOf ${PERSONAL.value} --managed ${shellQuote(name)} 2>&1")
        val user = madeUser(said) ?: return refused(said)
        // Only now can apps be added to it. One that did not start is listed as paused.
        val _ = start(user)
        return ProfileAnswer.Done(user)
    }

    /** Ends with false when Android first asks the user for the profile's own lock. */
    fun setPaused(user: UserId, isPaused: Boolean): ProfileAnswer<Boolean> =
        when (val answer = tool(listOf(ProfileTool.QUIET, user.value.toString(), isPaused.toString()))) {
            is ToolAnswer.Refused -> refused(answer.why)
            is ToolAnswer.Said ->
                when {
                    answer.lines.last() != "true" -> ProfileAnswer.Done(false)
                    // One that had stopped without a pause has nothing to end, and stays stopped.
                    isPaused || start(user) -> ProfileAnswer.Done(true)
                    else -> refused("Android did not start it")
                }
        }

    /** A failure exits with 0 too. */
    private fun start(user: UserId): Boolean =
        "Success" in shell.output("am start-user -w ${user.value} 2>&1").orEmpty()

    fun addApp(user: UserId, packageName: PackageName): ProfileAnswer<Unit> =
        // It says so and still exits with 0 for an app that is not on the phone.
        changed("pm install-existing ${user.shellArg()} ${packageName.value}") { "installed for user" in it }

    fun removeApp(user: UserId, packageName: PackageName): ProfileAnswer<Unit> =
        changed("pm uninstall ${user.shellArg()} ${packageName.value}") { "Success" in it }

    fun delete(user: UserId): ProfileAnswer<Unit> = changed("pm remove-user ${user.value}") { "Success" in it }

    private fun changed(command: String, isDone: (String) -> Boolean): ProfileAnswer<Unit> {
        val said = shell.output("$command 2>&1")
        return if (said != null && isDone(said)) ProfileAnswer.Done(Unit) else refused(said)
    }

    private fun refused(said: String?) =
        ProfileAnswer.Refused(said?.lineSequence()?.firstOrNull { it.isNotBlank() } ?: "Android gave no answer")

    companion object {
        private val MADE = Regex("Success: created user id (\\d+)")

        fun madeUser(said: String?): UserId? = said?.let(MADE::find)?.let { UserId(it.groupValues[1].toInt()) }
    }
}
