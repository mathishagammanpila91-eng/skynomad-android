package com.skydive.assistant.service

import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.skydive.assistant.SkydiveApp

class SkydiveTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val active = SkydiveApp.instance.sessionManager.state.value.isOverlayActive
        if (active) {
            SkydiveOverlayService.stop(this)
        } else {
            talk()
        }
        qsTile?.apply {
            state = if (active) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
            subtitle = if (active) "Off" else "Active"
            updateTile()
        }
    }

    /** Turns on and starts listening. An activity is needed, or Android won't open the microphone. */
    @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
    private fun talk() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) startActivityAndCollapse(TalkActivity.pending(this))
        else startActivityAndCollapse(Intent(this, TalkActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun syncTile() {
        val active = SkydiveApp.instance.sessionManager.state.value.isOverlayActive
        qsTile?.apply {
            state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            label = "Skynomad"
            subtitle = if (active) "Cursor on" else "Tap to launch"
            updateTile()
        }
    }
}
