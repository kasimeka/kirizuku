package moe.shizuku.manager.profiles

import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.users.UserId
import moe.shizuku.manager.users.UserPackage
import moe.shizuku.manager.utils.Shell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppConnectionsTest {
    private val work = NumberedUser(UserId(10), 12)
    private val one = AskedConnection(requireNotNull(ExtensionId.parse("one")), SideCopy(work, "a.mail"))
    private val two = one.copy(extension = requireNotNull(ExtensionId.parse("two")))
    private val personalMail = UserPackage(PERSONAL, "a.mail")
    private val workMail = UserPackage(UserId(10), "a.mail")
    private val none = AppConnections()

    private fun AppConnections.endingApps(isThere: Boolean = true) = ending { isThere }.mapTo(mutableSetOf()) { it.app }

    @Test
    fun `both copies are taken back once no extension wants them`() {
        val left = none.with(one, emptySet()).with(two, setOf(personalMail, workMail)).without(one)
        assertEquals(Disconnected.WANTED_BY_ANOTHER, left.stateOf(one))
        assertEquals(emptySet<UserPackage>(), left.endingApps())
        val last = left.without(two)
        assertEquals(Disconnected.NOT_YET, last.stateOf(two))
        assertEquals(setOf(personalMail, workMail), last.endingApps())
        assertEquals(Disconnected.ENDED, last.ended().stateOf(two))
        assertEquals(none, last.ended())
    }

    @Test
    fun `what something else allowed ends only when the user takes it back`() {
        val both = setOf(personalMail, workMail)
        assertEquals(emptySet<UserPackage>(), none.with(one, both).only { false }.endingApps())
        assertEquals(setOf(workMail), none.with(one, setOf(personalMail)).only { false }.endingApps())
        assertEquals(both, none.without(one).endingApps())
    }

    @Test
    fun `a refused end leaves what something else allowed`() {
        val both = setOf(personalMail, workMail)
        val left = none.with(one, both).with(two, both).without(one)
        assertEquals(Disconnected.WANTED_BY_ANOTHER, left.stateOf(one))
        assertEquals(emptySet<UserPackage>(), left.only { false }.endingApps())
    }

    @Test
    fun `of a connection that the phone refused, only what it took is taken back`() {
        assertEquals(setOf(workMail), none.with(one, setOf(personalMail)).refused(none).endingApps())
        val before = none.with(one, emptySet())
        assertEquals(before, before.with(one, setOf(personalMail, workMail)).refused(before))
    }

    @Test
    fun `a work copy that is gone ends its connection, and a list without an answer does not`() {
        val all = none.with(one, emptySet())
        val users = setOf(UserId(10))
        fun installed(said: String?) = ConnectionShell(Setting(said)).installed(users)
        assertEquals(emptySet<AskedConnection>(), all.withoutUninstalled(installed("package:a.maps")).asked)
        assertEquals(all, all.withoutUninstalled(installed("package:a.maps\npackage:a.mail")))
        assertEquals(all, all.withoutUninstalled(installed("Error: cmd: Can't find service: package")))
        assertEquals(all, all.withoutUninstalled(installed(null)))
    }

    @Test
    fun `what a deleted profile leaves on the personal side ends, and a new user with its id is left alone`() {
        assertEquals(setOf(personalMail), none.with(one, emptySet()).only { false }.endingApps(isThere = false))
    }

    @Test
    fun `the personal copy stays connected for another profile`() {
        val other = one.copy(work = SideCopy(NumberedUser(UserId(11), 13), "a.mail"))
        val left = none.with(one, emptySet()).with(other, setOf(personalMail)).without(one)
        assertEquals(setOf(workMail), left.endingApps())
        assertEquals(Disconnected.ENDED, left.ended().stateOf(one))
    }

    @Test
    fun `connections are read back as they were written`() {
        assertEquals(one, AskedConnection.parse(one.toString()))
        assertEquals(one.copies, one.copies.mapNotNull { SideCopy.parse(it.toString()) }.toSet())
        assertNull(SideCopy.parse("10:12"))
    }

    @Test
    fun `only an app with a copy on both sides can be connected`() {
        val copies =
            setOf(
                personalMail,
                workMail,
                UserPackage(UserId(10), "a.maps"),
                UserPackage(PERSONAL, "a.notes"),
                UserPackage(UserId(12), "a.notes"),
            )
        assertEquals(listOf("a.mail"), ProfileReach.onBothSides(copies, UserId(10)))
    }

    @Test
    fun `the app's mode counts before the package's, and an error tells nothing`() {
        val output =
            """
            #copy 0:a.mail
            Uid mode: INTERACT_ACROSS_PROFILES: allow
            INTERACT_ACROSS_PROFILES: default
            #copy 10:a.mail
            Uid mode: INTERACT_ACROSS_PROFILES: ignore
            INTERACT_ACROSS_PROFILES: allow; time=+1m ago
            #copy 10:a.maps
            INTERACT_ACROSS_PROFILES: allow; time=+1m ago
            #copy 10:a.gone
            Error: No UID for a.gone in user 10
            #copy 10:a.new
            No operations.
            #copy 10:a.shut
            java.lang.SecurityException: Shell cannot access user 10
            #copy 10:a.cut
            """
                .trimIndent()
        assertEquals(
            mapOf(
                personalMail to CopyState.ALLOWED,
                workMail to CopyState.NOT_ALLOWED,
                UserPackage(UserId(10), "a.maps") to CopyState.ALLOWED,
                UserPackage(UserId(10), "a.gone") to CopyState.NOT_ALLOWED,
                UserPackage(UserId(10), "a.new") to CopyState.NOT_ALLOWED,
            ),
            ConnectionShell.parseStates(output),
        )
    }

    /** Answers a read with the mode of each copy, or not at all for one without. */
    private class Phone(private val modes: Map<String, String>) : Shell {
        val commands = mutableListOf<String>()

        override fun output(command: String): String {
            commands += command
            return Regex("#copy ([^']+)").findAll(command).joinToString("\n") { copy ->
                copy.value + modes[copy.groupValues[1]]?.let { "\nINTERACT_ACROSS_PROFILES: $it" }.orEmpty()
            }
        }

        override fun ok(command: String): Boolean {
            commands += command
            return true
        }
    }

    @Test
    fun `what has no answer is neither allowed nor ended`() {
        val phone = ConnectionShell(Phone(mapOf("0:a.mail" to "default")))
        val copies = listOf(personalMail, workMail)
        assertNull(phone.allowed(copies))
        assertEquals(false, phone.allow(copies))
        assertEquals(none.copy(applied = setOf(one.work)), phone.settle(none.without(one)) { true })
        val refusing = ConnectionShell(Phone(mapOf("0:a.mail" to "allow", "10:a.mail" to "allow")))
        assertEquals(none.without(one), refusing.settle(none.without(one)) { true })
    }

    @Test
    fun `a connection that is wanted is left alone`() {
        val phone = Phone(mapOf("0:a.mail" to "allow", "10:a.mail" to "allow"))
        val wanted = none.with(one, emptySet())
        assertEquals(wanted, ConnectionShell(phone).settle(wanted) { true })
        assertEquals(emptyList<String>(), phone.commands)
        assertEquals(true, ConnectionShell(phone).allow(listOf(personalMail, workMail)))
        assertEquals(
            "cmd appops set --user 0 --uid a.mail INTERACT_ACROSS_PROFILES allow; " +
                "cmd appops set --user 10 --uid a.mail INTERACT_ACROSS_PROFILES allow",
            phone.commands.first(),
        )
    }

    private class Setting(private val value: String?) : Shell {
        override fun output(command: String): String? = value

        override fun ok(command: String): Boolean = true
    }

    @Test
    fun `a directory search that cannot be read is not off`() {
        fun read(value: String?) = ProfileReach(UserId(10), Setting(value)).hasDirectorySearch()
        assertEquals(listOf(true, false, false, null), listOf("1", "0", "null", null).map(::read))
        assertEquals(false, ProfileReach(UserId(10), Setting(null)).setDirectorySearch(false))
    }

    @Test
    fun `accounts are read by user`() {
        val dump =
            """
            User UserInfo{0:Owner:4c13}:
              Accounts: 2
                Account {name=me@example.com, type=com.google}
                Account {name=Chat, type=a.chat}

              Accounts History
            User UserInfo{10:Work:1030}:
              Accounts: 0
            """
                .trimIndent()
        val accounts = ProfileReach.parseAccounts(dump)
        assertEquals(
            setOf(PhoneAccount("me@example.com", "com.google"), PhoneAccount("Chat", "a.chat")),
            accounts[PERSONAL],
        )
        assertEquals(emptySet<PhoneAccount>(), accounts[UserId(10)])
    }
}
