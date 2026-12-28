package moe.shizuku.manager.toolbox.install

import moe.shizuku.manager.FakePreferences
import org.junit.Assert.assertEquals
import org.junit.Test

class InstallerOptionsTest {
    private val store = PreferencesInstallerOptionsStore(FakePreferences())

    @Test
    fun `an install only replaces until something else is chosen`() = assertEquals(AppInstall.Options(), store.load())

    @Test
    fun `what was chosen is there the next time, without where the package came from`() {
        val chosen =
            AppInstall.Options(
                replace = false,
                grantAll = true,
                allowTest = true,
                keepRunning = true,
                skipVerification = true,
                bypassLowTargetSdk = true,
                user = InstallUser.All,
                location = InstallLocation.Shared,
                installerPackage = "com.android.vending",
                instant = true,
                rollback = true,
                ignoreDexoptProfile = true,
                dexoptFilter = "speed",
                referrer = "https://example.test/from",
            )
        store.save(chosen)
        assertEquals(chosen.copy(referrer = null), store.load())
    }
}
