package moe.shizuku.manager.users

import org.junit.Assert.assertEquals
import org.junit.Test

/** Which packages a list may call hidden, from what each user's launcher answered. */
class LauncherlessTest {

    private val owner = UserId(0)
    private val work = UserId(10)

    private fun copy(user: UserId, packageName: String) = UserPackage(user, packageName)

    @Test
    fun `an app with an icon in any user is not launcherless`() {
        val copies = listOf(copy(owner, "com.bank"), copy(work, "com.bank"), copy(owner, "com.service"))

        assertEquals(
            setOf("com.service"),
            launcherlessAmong(copies, mapOf(owner to emptySet(), work to setOf("com.bank"))),
        )
    }

    @Test
    fun `an app that only an unanswered user has is not read as hidden`() {
        val copies = listOf(copy(owner, "com.service"), copy(work, "com.service"), copy(work, "com.work"))

        assertEquals(setOf("com.service"), launcherlessAmong(copies, mapOf(owner to setOf("com.bank"))))
    }
}
