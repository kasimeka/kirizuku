package moe.shizuku.manager.ext.runtime

enum class ExtensionLogEvent {
    INSTALLED,
    REMOVED,
    LOAD_FAILED,
    RUNTIME_ERROR,
    BUDGET_EXCEEDED,
}

fun interface ExtensionLogger {
    fun log(event: ExtensionLogEvent, extensionId: String)

    companion object {
        val NOOP: ExtensionLogger = ExtensionLogger { _, _ -> }
    }
}
