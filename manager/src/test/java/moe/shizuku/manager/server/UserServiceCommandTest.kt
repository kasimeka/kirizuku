package moe.shizuku.manager.server

import moe.shizuku.starter.ServiceStarter
import org.junit.Assert.assertEquals
import org.junit.Test
import rikka.shizuku.server.UserServiceDebug
import rikka.shizuku.server.UserServiceLaunch

/** The shell command the server runs for a user service: app_process runs ServiceStarter by name. */
class UserServiceCommandTest {

    private fun launch(debug: UserServiceDebug) =
        UserServiceLaunch(
            token = "t'1",
            packageName = "com.example",
            className = "com.example.Service",
            uid = 10_123,
            processName = "com.example:svc",
            debug = debug,
        )

    @Test
    fun `the command starts ServiceStarter from the manager's APK with every client part quoted`() {
        val launch = launch(UserServiceDebug.Off)
        assertEquals(
            "(CLASSPATH='/data/app/m-1/base.apk' /system/bin/app_process /system/bin --nice-name='com.example:svc'" +
                " moe.shizuku.starter.ServiceStarter --manager='moe.shizuku.privileged.api' " +
                launch.shellArguments() +
                ")&",
            ServiceStarter.commandForUserService(
                "/system/bin/app_process",
                "/data/app/m-1/base.apk",
                "moe.shizuku.privileged.api",
                launch,
            ),
        )
    }

    @Test
    fun `a debuggable service's process gets the debugger options`() {
        val command = ServiceStarter.commandForUserService("ap", "a.apk", "m", launch(UserServiceDebug.Debuggable))
        assertEquals(
            true,
            command.startsWith(
                "(CLASSPATH='a.apk' ap -Xcompiler-option --debuggable -XjdwpProvider:adbconnection" +
                    " -XjdwpOptions:suspend=n,server=y /system/bin --nice-name="
            ),
        )
    }
}
