package moe.shizuku.manager

import android.os.IBinder
import android.os.Process
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test
import rikka.shizuku.protocol.BinderDelivery

class ShellServerArrivalTest {
    private fun binder(alive: Boolean): IBinder =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(IBinder::class.java)) { _, method, _ ->
            check(method.name == "pingBinder") { "${method.name} was not expected" }
            alive
        } as IBinder

    private fun check(
        expected: Boolean,
        delivered: IBinder?,
        method: String = BinderDelivery.METHOD_SEND_BINDER,
        uid: Int = Process.SHELL_UID,
    ) = assertEquals(expected, isShellServerArriving(method, uid) { delivered })

    @Test
    fun `a server of the shell's arrives with a binder that answers`() {
        check(true, binder(alive = true))
        check(false, binder(alive = false))
        check(false, delivered = null)
    }

    @Test
    fun `nobody else and no other call brings one`() {
        check(false, binder(alive = true), uid = Process.ROOT_UID)
        check(false, binder(alive = true), method = BinderDelivery.METHOD_GET_BINDER)
    }
}
