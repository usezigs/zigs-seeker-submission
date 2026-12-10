package app.zigs.android.seeker

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.zigs.android.MainActivity

// #16: Android Quick Settings tile for one-swipe launch into Offline Seeker Signer.
class SeekerQuickTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val airgapped = readAirgapDeviceState(this).airgapped
        tile.label = "Zigs Signer"
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = if (airgapped) "Air-gapped · QR" else "Offline QR"
        }
        tile.state = if (airgapped) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_OPEN_AIRGAP, true)
        }
        if (Build.VERSION.SDK_INT >= 34) {
            val pi = PendingIntent.getActivity(this, 42, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        const val EXTRA_OPEN_AIRGAP = "app.zigs.seeker.OPEN_AIRGAP"
    }
}
