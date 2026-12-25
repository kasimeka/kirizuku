package moe.shizuku.manager.toolbox.install

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallInspectTest {

    @Test
    fun `a package is readable locally or once the shell is running`() {
        assertTrue(canInspect(localReadable = true, shellRunning = false))
        assertTrue(canInspect(localReadable = false, shellRunning = true))
        assertFalse(canInspect(localReadable = false, shellRunning = false))
    }

    @Test
    fun `only a readable copy outside the shell workspace is staged`() {
        assertTrue(shouldStageForShell("/sdcard/app.apk", localReadable = true))
        assertFalse(shouldStageForShell("/data/local/tmp/app.apk", localReadable = true))
        assertFalse(shouldStageForShell("/sdcard/app.apk", localReadable = false))
    }
}
