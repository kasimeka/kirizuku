package moe.shizuku.manager.adb

import java.net.ConnectException
import moe.shizuku.manager.log.Pairing
import org.junit.Assert.assertEquals
import org.junit.Test

class PairingRunTest {
    private val record = Pairing(NOTIFICATION)

    private fun reportsOf(loadKey: () -> String, pair: (String) -> Boolean): List<Result<Boolean>> = buildList {
        runPairing(record, loadKey, pair, report = ::add)
    }

    @Test
    fun `a key store that fails is reported, and nothing is paired with`() {
        val failure = AdbKeyException(IllegalStateException("the vendor's keystore"))
        val reports = reportsOf(loadKey = { throw failure }, pair = { error("paired without a key") })
        assertEquals(listOf(Result.failure<Boolean>(failure)), reports)
    }

    @Test
    fun `what became of the pairing is reported once`() {
        val refused = ConnectException()
        assertEquals(listOf(Result.success(true)), reportsOf({ "key" }, { it == "key" }))
        assertEquals(listOf(Result.failure<Boolean>(refused)), reportsOf({ "key" }, { throw refused }))
    }
}
