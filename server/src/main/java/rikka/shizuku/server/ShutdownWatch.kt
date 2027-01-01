package rikka.shizuku.server

import java.io.File
import java.io.IOException
import kirizuku.log.Log
import kirizuku.log.ServerEvent

/**
 * Runs [RadioHold]'s command as the phone shuts down, as the shell user whatever the server runs as.
 *
 * The starter waits for the shutdown in a process of its own (`shutdown.rs`), which ends with the thread that starts
 * it.
 */
internal object ShutdownWatch {
    /** To be called on a thread that lives as long as the server. */
    fun start(starter: File) {
        try {
            val _ =
                ProcessBuilder(starter.path, "--on-shutdown=${RadioHold.commandToHold()}")
                    .redirectInput(NOWHERE)
                    .redirectOutput(NOWHERE)
                    .redirectErrorStream(true)
                    .start()
        } catch (e: IOException) {
            Log.event(ServerEvent.PlatformCallFailed(e))
        }
    }

    private val NOWHERE = File("/dev/null")
}
