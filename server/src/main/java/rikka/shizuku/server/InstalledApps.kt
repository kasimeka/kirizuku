package rikka.shizuku.server

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import kirizuku.log.Listing
import rikka.shizuku.server.util.InstalledPackagesCompat
import rikka.shizuku.server.util.UsersCompat

/** The apps of every user, listed once for the whole start. An empty list for a user means it could not be read. */
internal class InstalledApps
private constructor(val byUser: Map<Int, List<PackageInfo>>, private val unlocked: Map<Int, Boolean?>) {

    val listing: Listing
        get() = Listing(byUser.size, byUser.values.sumOf { it.size }, whileLocked = unlocked[0] == false)

    /** AOSP lists the same apps before a user's first unlock; no record is removed on a list from then all the same. */
    fun wasUnlocked(userId: Int): Boolean = unlocked[userId] == true

    companion object {
        fun list(): InstalledApps {
            val byUser = LinkedHashMap<Int, List<PackageInfo>>()
            // Sampled just before each listing: an unlock in between would make a partial list look complete.
            val unlocked = linkedMapOf(0 to UsersCompat.isUserUnlocked(0))
            UsersCompat.getUserIdsNoThrow().forEach { userId ->
                if (userId != 0) unlocked[userId] = UsersCompat.isUserUnlocked(userId)
                byUser[userId] =
                    InstalledPackagesCompat.getInstalledPackagesNoThrow(
                        PackageManager.GET_PERMISSIONS.toLong(),
                        userId,
                    )
            }
            return InstalledApps(byUser, unlocked)
        }
    }
}
