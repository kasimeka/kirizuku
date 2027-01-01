package moe.shizuku.manager.start

import java.util.concurrent.TimeoutException

/** Android did not let the app turn wireless debugging on, and lets nobody without Wi-Fi. */
internal class WifiMissingException : TimeoutException("wireless debugging is off and needs Wi-Fi to be turned on")
