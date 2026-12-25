package com.skydive.assistant.service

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
            SkydiveOverlayService.start(this)
        }
        qsTile?.apply {
            state = if (active) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
            subtitle = if (active) "Off" else "Active"
            updateTile()
        }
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
