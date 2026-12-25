package moe.shizuku.manager.toolbox.files

data class FilesPick(val name: String, val directory: Boolean)

fun offersInstall(selected: List<FilesPick>, accepts: (String) -> Boolean): Boolean =
    selected.isNotEmpty() && selected.all { !it.directory && accepts(it.name) }
