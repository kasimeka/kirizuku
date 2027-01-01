package moe.shizuku.manager.manage

import moe.shizuku.manager.manage.gate.BlockedGates
import moe.shizuku.manager.users.Users
import moe.shizuku.manager.users.users

/**
 * The records this app keeps per copy (hiding lists, pins, what the gates kept) lose a user's copies once the shell
 * confirms that user is gone. The firewall list prunes its own as it is read. Needs the shell; blocking.
 */
object UserRecords {

    fun forgetDeletedUsers() {
        val named =
            (HidingLists.appsOnLists() + PinnedApps.all() + BlockedGates.allKept() + FirewallList.readWifiBlocked())
                .users()
        val gone = Users.deletedAmong(named)
        if (gone.isEmpty()) return
        HidingLists.forgetUsers(gone)
        PinnedApps.forgetUsers(gone)
        BlockedGates.forgetUsers(gone)
        WifiFirewall.forgetUsers(gone)
    }
}
