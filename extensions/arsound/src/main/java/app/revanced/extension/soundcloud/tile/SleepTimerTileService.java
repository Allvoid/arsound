package app.revanced.extension.soundcloud.tile;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.graphics.drawable.Icon;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import app.revanced.extension.soundcloud.player.SleepTimer;

/** Quick settings tile: turns a 30 minute sleep timer on or off. */
public final class SleepTimerTileService extends TileService {
    private static final int QUICK_MINUTES = 30;

    @Override
    public void onStartListening() {
        super.onStartListening();
        update();
    }

    @Override
    public void onClick() {
        super.onClick();
        if (SleepTimer.isActive()) SleepTimer.cancel(this);
        else SleepTimer.startForMinutes(this, QUICK_MINUTES);
        update();
    }

    private void update() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean active = SleepTimer.isActive();
        long stopAt = SleepTimer.stopAt();
        long minutesLeft = active ? Math.max(1, (stopAt - System.currentTimeMillis() + 59_999) / 60_000) : 0;
        tile.setState(active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel(active
                ? text("Сон через " + minutesLeft + " мин", "Sleep in " + minutesLeft + " min")
                : text("Таймер сна: 30 мин", "Sleep timer: 30 min"));
        tile.setIcon(Icon.createWithResource(this, android.R.drawable.ic_lock_idle_alarm));
        tile.updateTile();
    }
}
