package moe.shizuku.manager.toolbox.install

fun canInspect(localReadable: Boolean, shellRunning: Boolean): Boolean = localReadable || shellRunning

fun shouldStageForShell(path: String, localReadable: Boolean): Boolean =
    localReadable && !path.startsWith("$SHELL_WORKSPACE/")

internal const val SHELL_WORKSPACE = "/data/local/tmp"

fun isInstallerPackage(name: String): Boolean {
    val extension = name.substringAfterLast('.', missingDelimiterValue = "").lowercase()
    return extension in setOf("apk", "apks", "apkm", "xapk")
}
