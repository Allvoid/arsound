package com.soundcloud.android.exoplayer;

import androidx.media3.exoplayer.ExoPlayer;

public abstract class BaseExoPlayer {
    public int creations;
    public long position;
    private ExoPlayer current;

    public abstract ExoPlayer k();

    public final ExoPlayer m() {
        if (current == null) current = k();
        return current;
    }
}
