package moe.shizuku.manager

import java.io.File

/** For what the JVM cannot run: the text of [function] in [file], from its name to its closing brace. */
internal fun sourceOf(file: String, function: String): String {
    val lines = File("src/main/java").walk().single { it.name == "$file.kt" }.readLines()
    val body = lines.dropWhile { "fun $function(" !in it }
    val closing = body.first().takeWhile { it == ' ' } + "}"
    return body.takeWhile { it != closing }.joinToString("\n")
}
