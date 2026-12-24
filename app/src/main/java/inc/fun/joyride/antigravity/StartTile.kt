package inc.`fun`.joyride.antigravity

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings tile: tap karne par Joyride Anti khulta hai. */
class StartTile : TileService() {

    override fun onStartListening() {
        try {
            qsTile?.let { tile ->
                tile.state = Tile.STATE_INACTIVE
                tile.updateTile()
            }
        } catch (ignored: Throwable) {
        }
    }

    override fun onClick() {
        try {
            val intent = Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) {
                val pending = PendingIntent.getActivity(
                    this, 0, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pending)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        } catch (ignored: Throwable) {
        }
    }
}
