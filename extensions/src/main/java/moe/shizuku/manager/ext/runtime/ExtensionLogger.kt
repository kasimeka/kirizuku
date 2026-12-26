package moe.shizuku.manager.ext.runtime

enum class ExtensionLogEvent {
    LOADED,
    UNLOADED,
    LOAD_FAILED,
    RUNTIME_ERROR,
    BUDGET_EXCEEDED,
    HOST_CALL_FAILED,
    PERMISSION_PROMPTED,
    PERMISSION_GRANTED,
    PERMISSION_DENIED,
    HOOK_FAILED,
    INSTALLED,
    REMOVED,
}

data class ExtensionLogContext(
    val detail: String? = null,
    val slice: String? = null,
    val method: String? = null,
    val hook: String? = null,
) {
    companion object {
        val EMPTY = ExtensionLogContext()
    }
}

fun interface ExtensionLogger {
    fun log(event: ExtensionLogEvent, extensionId: String, context: ExtensionLogContext)

    fun log(event: ExtensionLogEvent, extensionId: String) {
        log(event, extensionId, ExtensionLogContext.EMPTY)
    }

    companion object {
        val NOOP: ExtensionLogger = ExtensionLogger { _, _, _ -> }
    }
}
