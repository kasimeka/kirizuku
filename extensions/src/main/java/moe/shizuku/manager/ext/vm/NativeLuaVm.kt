package moe.shizuku.manager.ext.vm

/** JNI bindings registered by `libkirilua.so`'s `JNI_OnLoad`. */
internal object NativeLuaVm {
    init {
        System.loadLibrary("kirilua")
    }

    external fun nativeCreate(bytesMax: Long, instructionsMax: Long): Long

    external fun nativeDestroy(handle: Long)

    external fun nativeLoadChunk(handle: Long, name: String, src: ByteArray): ByteArray?

    external fun nativeCall(
        handle: Long,
        fnName: String,
        argsTlv: ByteArray,
        bridge: HostBridge?,
    ): ByteArray

    external fun nativeStats(handle: Long): LongArray?
}
