package moe.shizuku.manager.adb

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import moe.shizuku.manager.adb.AdbProtocol.A_CNXN
import moe.shizuku.manager.adb.AdbProtocol.A_MAXDATA
import moe.shizuku.manager.adb.AdbProtocol.A_STLS
import moe.shizuku.manager.adb.AdbProtocol.A_VERSION

/** Where Linux takes the port from when a program leaves the choice to it, as adbd does for wireless debugging. */
internal val CHOSEN_BY_LINUX = 32_768..60_999

private const val SCANNERS = 8

private const val CONNECT_MS_MAX = 250

/** For the whole answer, however slowly it comes. */
private const val REPLY_MS_MAX = 1_000L

private val THIS_PHONE = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

/**
 * The first of this phone's own [ports], but for [exclude], where adbd answers for wireless debugging; null when none
 * does. It needs neither the announcement nor the property that Android 17 takes away.
 */
internal suspend fun findWirelessPort(ports: IntRange = CHOSEN_BY_LINUX, exclude: Set<Int> = emptySet()): Int? {
    val next = AtomicInteger(ports.first)
    val found = AtomicInteger(0)
    coroutineScope {
        repeat(SCANNERS) {
            launch(Dispatchers.IO) {
                while (found.get() == 0) {
                    ensureActive()
                    val port = next.getAndIncrement()
                    if (port > ports.last) break
                    if (port !in exclude && answersAsWirelessDebugging(port)) {
                        val _ = found.compareAndSet(0, port)
                    }
                }
            }
        }
    }
    return found.get().takeIf { it != 0 }
}

/**
 * Only adbd answers a greeting with a request for TLS. A socket that Linux happened to connect to itself, which it can
 * within [CHOSEN_BY_LINUX], answers with the greeting.
 */
private fun answersAsWirelessDebugging(port: Int): Boolean =
    try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(THIS_PHONE, port), CONNECT_MS_MAX)
            socket.getOutputStream().write(AdbMessage(A_CNXN, A_VERSION, A_MAXDATA, "host::").toByteArray())
            socket.startsWith(TLS_REQUEST)
        }
    } catch (_: IOException) {
        false
    }

private val TLS_REQUEST = ByteBuffer.allocate(Int.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).putInt(A_STLS).array()

private fun Socket.startsWith(expected: ByteArray): Boolean {
    val giveUpAtNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(REPLY_MS_MAX)
    return expected.all { byte ->
        val leftMs = TimeUnit.NANOSECONDS.toMillis(giveUpAtNs - System.nanoTime())
        if (leftMs <= 0) return false
        soTimeout = leftMs.toInt()
        getInputStream().read() == byte.toUByte().toInt()
    }
}
