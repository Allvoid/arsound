package app.revanced.extension.soundcloud.tile;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.graphics.drawable.Icon;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import app.revanced.extension.soundcloud.settings.Settings;

/** Quick settings tile: switches offline mode, where only downloaded and imported tracks play. */
public final class OfflineTileService extends TileService {
    @Override
    public void onStartListening() {
        super.onStartListening();
        update();
    }

    @Override
    public void onClick() {
        super.onClick();
        boolean next = !Settings.isOfflineModeEnabled();
        Settings.setOfflineModeEnabled(next);
        update();
        android.widget.Toast.makeText(this, next
                        ? text("Офлайн-режим включён", "Offline mode is on")
                        : text("Офлайн-режим выключен", "Offline mode is off"),
                android.widget.Toast.LENGTH_SHORT).show();
    }

    private void update() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean offline = Settings.isOfflineModeEnabled();
        tile.setState(offline ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel(offline ? text("Офлайн-режим: вкл", "Offline mode: on")
                : text("Офлайн-режим: выкл", "Offline mode: off"));
        tile.setIcon(Icon.createWithResource(this, offline
                ? android.R.drawable.ic_menu_close_clear_cancel
                : android.R.drawable.ic_menu_compass));
        tile.updateTile();
    }
}
