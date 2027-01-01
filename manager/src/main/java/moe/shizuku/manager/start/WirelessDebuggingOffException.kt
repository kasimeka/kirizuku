package moe.shizuku.manager.start

import java.util.concurrent.TimeoutException

/** Android did not let the app turn wireless debugging on, and the user has not either. */
internal class WirelessDebuggingOffException :
    TimeoutException("wireless debugging is off and only the user can turn it on")
