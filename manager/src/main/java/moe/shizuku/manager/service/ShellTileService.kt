package moe.shizuku.manager.service

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.utils.pendingActivity

class ShellTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.let { tile ->
            tile.state = Tile.STATE_INACTIVE
            tile.label = getString(R.string.shell)
            tile.updateTile()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated") // The Intent form only runs where it is the only one.
    override fun onClick() {
        super.onClick()
        val intent =
            Intent(this, MainActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
                .putExtra(AppConstants.EXTRA_OPEN_TOOL, SHELL_ROUTE)
        // Request code 0 is the plain MainActivity open; this intent carries the shell route.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(pendingActivity(SHELL_TILE_REQUEST, intent))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(intent)
        }
    }

    private companion object {
        const val SHELL_TILE_REQUEST = 34
        const val SHELL_ROUTE = "shell"
    }
}
