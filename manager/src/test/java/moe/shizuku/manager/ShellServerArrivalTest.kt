package moe.shizuku.manager

import android.os.IBinder
import android.os.Process
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test
import rikka.shizuku.protocol.BinderDelivery
import rikka.shizuku.protocol.Protocol

class ShellServerArrivalTest {
    private fun binder(alive: Boolean, descriptor: String = Protocol.DESCRIPTOR): IBinder =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(IBinder::class.java)) { _, method, _ ->
            when (method.name) {
                "pingBinder" -> alive
                "getInterfaceDescriptor" -> descriptor
                else -> error("${method.name} was not expected")
            }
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
        check(false, binder(alive = true, descriptor = ""))
        check(false, delivered = null)
    }

    @Test
    fun `nobody else and no other call brings one`() {
        check(false, binder(alive = true), uid = Process.ROOT_UID)
        check(false, binder(alive = true), method = BinderDelivery.METHOD_GET_BINDER)
    }
}
