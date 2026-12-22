package app.revanced.extension.soundcloud.tile;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.graphics.drawable.Icon;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import app.revanced.extension.soundcloud.player.CurrentPlayState;
import app.revanced.extension.soundcloud.player.MediaKeys;

/** Quick settings tile: shows whether SoundCloud plays and pauses or resumes it. */
public final class PlayPauseTileService extends TileService {
    @Override
    public void onStartListening() {
        super.onStartListening();
        update();
    }

    @Override
    public void onClick() {
        super.onClick();
        boolean playing = CurrentPlayState.isPlaying();
        if (playing) MediaKeys.pause(this);
        else MediaKeys.play(this);
        // The player answers in a moment without telling the tile; show the asked state and check it again shortly.
        updateTile(!playing);
        android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
        handler.postDelayed(this::update, 700);
    }

    private void update() {
        updateTile(CurrentPlayState.isPlaying());
    }

    private void updateTile(boolean playing) {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setState(playing ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel(text(playing ? "Arsound: пауза" : "Arsound: играть", playing ? "Arsound: pause" : "Arsound: play"));
        tile.setIcon(Icon.createWithResource(this,
                playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play));
        tile.updateTile();
    }
}
