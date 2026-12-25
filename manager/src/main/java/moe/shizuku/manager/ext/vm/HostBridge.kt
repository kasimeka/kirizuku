package moe.shizuku.manager.ext.vm

/** Callback invoked from `libkirilua.so` when Lua calls `kiri._host_call` or `require`. */
interface HostBridge {
    fun invoke(slice: String, method: String, argsTlv: ByteArray): ByteArray
}
