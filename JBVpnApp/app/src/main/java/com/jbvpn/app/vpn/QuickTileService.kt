package com.jbvpn.app.vpn

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.jbvpn.app.MainActivity
import com.jbvpn.app.R

/** Плитка «JB VPN» в шторке быстрых настроек. */
class QuickTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        render()
    }

    @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val on = VpnState.state.value.isOn
        if (on) {
            VpnController.disconnect(this)
        } else {
            val connect = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this, 0, connect,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                startActivityAndCollapse(pi)
            } else {
                startActivityAndCollapse(connect)
            }
        }
        qsTile?.state = if (on) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        qsTile?.updateTile()
    }

    private fun render() {
        val tile = qsTile ?: return
        tile.state = if (VpnState.state.value.isOn) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.icon = Icon.createWithResource(this, R.drawable.ic_stat_vpn)
        tile.label = getString(R.string.app_name)
        tile.updateTile()
    }
}
