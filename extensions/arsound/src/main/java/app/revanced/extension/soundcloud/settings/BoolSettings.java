package app.revanced.extension.soundcloud.settings;

/**
 * Every on/off setting of the mod that lives in {@link Settings}' preferences file, with its default. The keys are
 * the ones users already have saved: they must not change.
 */
public final class BoolSettings {
    private BoolSettings() {
    }

    /** Off by default. If the context is not yet available, it stays off as well. */
    public static final BoolSetting TELEMETRY_ENABLED = new BoolSetting(Settings.TELEMETRY_ENABLED, false);
    /** Activity logs are enabled until the user turns them off on this installation. */
    public static final BoolSetting UPTIME_LOGS = new BoolSetting(Settings.UPTIME_LOGS, Settings.UPTIME_LOGS_DEFAULT, true);
    /** Sends error reports to the developer's server. Off by default: nothing leaves the phone without the user's yes. */
    public static final BoolSetting ERROR_REPORTS_ENABLED = new BoolSetting(Settings.ERROR_REPORTS_ENABLED, false);
    /** On by default, the offer screen cannot load its prices outside of Google Play anyway. */
    public static final BoolSetting HIDE_SUBSCRIPTION_OFFERS = new BoolSetting(Settings.HIDE_SUBSCRIPTION_OFFERS, true);
    /**
     * Removes the Upgrade tab from the bottom bar. Off by default. Written in the background like most settings: the
     * Upgrade tab page only makes the main screen again, which reads the value from memory, and the "Bottom bar"
     * screen flushes it to the disk before its restart.
     */
    public static final BoolSetting HIDE_UPGRADE_TAB = new BoolSetting(Settings.HIDE_UPGRADE_TAB, false);
    /** Takes the Home, Feed and Search tabs out of the bottom bar (Library stays). Off by default; written at once: the app restarts. */
    public static final BoolSetting HIDE_TAB_HOME = new BoolSetting(Settings.HIDE_TAB_HOME, false, true);
    public static final BoolSetting HIDE_TAB_FEED = new BoolSetting(Settings.HIDE_TAB_FEED, false, true);
    public static final BoolSetting HIDE_TAB_SEARCH = new BoolSetting(Settings.HIDE_TAB_SEARCH, false, true);
    /** Takes Arsound's "My Wave" tab out of the bottom bar. Off by default; the app restarts to apply. */
    public static final BoolSetting HIDE_TAB_WAVE = new BoolSetting(Settings.HIDE_TAB_WAVE, false, true);
    /** Checks GitHub for a newer Arsound release on every launch. On by default. */
    public static final BoolSetting UPDATE_CHECK = new BoolSetting(Settings.UPDATE_CHECK, true);
    /** Shows stored playlists before the server answers. On by default. */
    public static final BoolSetting OFFLINE_FIRST = new BoolSetting(Settings.OFFLINE_FIRST, true);
    /** Retries transient playback errors automatically. On by default. */
    public static final BoolSetting PLAYBACK_RETRY = new BoolSetting(Settings.PLAYBACK_RETRY, true);
    /** Reduces background polling. On by default. */
    public static final BoolSetting POWER_SAVING = new BoolSetting(Settings.POWER_SAVING, true);
    public static final BoolSetting CUSTOM_DNS = new BoolSetting(Settings.CUSTOM_DNS, false);
    /** Routes every request through the manual proxy. Off by default; the host, port and login stay saved while off. */
    public static final BoolSetting PROXY_ENABLED = new BoolSetting(Settings.PROXY_ENABLED, false);
    /** Saves the contents of all library playlists ahead of time, as text. On by default. */
    public static final BoolSetting PLAYLIST_PRELOAD = new BoolSetting(Settings.PLAYLIST_PRELOAD, true);
    /** Status pill on the main screen when there is no network or SoundCloud is switched off. On by default. */
    public static final BoolSetting NETWORK_BANNER = new BoolSetting(Settings.NETWORK_BANNER, true);
    /** Offline mode: every request to SoundCloud fails at once, so downloaded and imported tracks play. Off by default. */
    public static final BoolSetting OFFLINE_MODE = new BoolSetting(Settings.OFFLINE_MODE, false);
    /** Asks before SoundCloud's bot protection opens its check screen. On by default. */
    public static final BoolSetting DATADOME_PROMPT = new BoolSetting(Settings.DATADOME_PROMPT, true);
    /** Manual order of the library playlists, rearranged with a long press. On by default. */
    public static final BoolSetting PLAYLIST_ORDER = new BoolSetting(Settings.PLAYLIST_ORDER, true);
    /** The "Imported" playlist. On by default. */
    public static final BoolSetting SAVED_PLAYLIST = new BoolSetting(Settings.SAVED_PLAYLIST, true);
    public static final BoolSetting SAVED_PLAYLIST_HIDDEN = new BoolSetting(Settings.SAVED_PLAYLIST_HIDDEN, false);
    /** Imported files among "Your likes", on this phone only. On by default; independent of the "Imported" playlist. */
    public static final BoolSetting IMPORTED_IN_LIKES = new BoolSetting(Settings.IMPORTED_IN_LIKES, true);
    /** A file that is imported is liked at once: heart filled, among "Your likes". On by default; files already imported are not touched. */
    public static final BoolSetting LIKE_ON_IMPORT = new BoolSetting(Settings.LIKE_ON_IMPORT, true);
    public static final BoolSetting REGION_GUARD = new BoolSetting(Settings.REGION_GUARD, false);
    /** Checks the IP country again when the network or the VPN changes. On by default. */
    public static final BoolSetting REGION_RECHECK_ON_CHANGE = new BoolSetting(Settings.REGION_RECHECK_ON_CHANGE, true);
    /** Checks the IP country again every 30 seconds while requests go. On by default. */
    public static final BoolSetting REGION_RECHECK_PERIODIC = new BoolSetting(Settings.REGION_RECHECK_PERIODIC, true);
    /** The "?" next to "Not available in your country" on tracks, with its explanation. On by default. */
    public static final BoolSetting REGION_HINT = new BoolSetting(Settings.REGION_HINT, true);
    /** Plays without taking the audio focus, so other apps do not pause SoundCloud. Off by default. */
    public static final BoolSetting MIX_WITH_OTHER_APPS = new BoolSetting(Settings.MIX_WITH_OTHER_APPS, false);
    /** SoundCloud's own download buttons download with Arsound instead of offering a subscription. On by default. */
    public static final BoolSetting INTERCEPT_DOWNLOAD_BUTTONS = new BoolSetting(Settings.INTERCEPT_DOWNLOAD_BUTTONS, true);
    /** The lyrics button in the full-screen player. On by default; the lyrics themselves are shown after a tap on it. */
    public static final BoolSetting LYRICS_ENABLED = new BoolSetting(Settings.LYRICS_ENABLED, true);
    /** Off until the user taps the lyrics button the first time; nothing is looked up while it is off. */
    public static final BoolSetting LYRICS_VISIBLE = new BoolSetting(Settings.LYRICS_VISIBLE, false);
    /** Recognises the words of songs without lyrics with a neural network on the phone. Off until the user agrees. */
    public static final BoolSetting LYRICS_AI_ENABLED = new BoolSetting(Settings.LYRICS_AI_ENABLED, false);
    /** Takes the voice out of the music before the network listens: far fewer wrong words, several times slower. On by default. */
    public static final BoolSetting LYRICS_AI_SEPARATE = new BoolSetting(Settings.LYRICS_AI_SEPARATE, true);
    /** SoundCloud's "Share screenshot" sheet after a screenshot. Off by default. */
    public static final BoolSetting SCREENSHOT_SHARE = new BoolSetting(Settings.SCREENSHOT_SHARE, false);
    /** The animated background of the chosen theme: sparks, stars, fireflies, petals. On by default. */
    public static final BoolSetting THEME_EFFECTS = new BoolSetting(Settings.THEME_EFFECTS, true);
    /** Removes the picture behind the title of "Your likes" (the hearts) and of the purchases page. Off by default. */
    public static final BoolSetting HIDE_HEADER_ARTWORK = new BoolSetting(Settings.HIDE_HEADER_ARTWORK, false);
    /**
     * The glow around the play and pause buttons in the theme's colour. On by default; off swaps in flat buttons and
     * restarts the app, as the buttons are part of the theme's resource table. Written at once for that restart.
     */
    public static final BoolSetting PLAY_GLOW = new BoolSetting(Settings.PLAY_GLOW, true, true);
    /** Removes the theme's greeting ("Привет, имя / Что послушаем?") from the top of the home screen. Off by default. */
    public static final BoolSetting HIDE_HOME_GREETING = new BoolSetting(Settings.HIDE_HOME_GREETING, false);
    /**
     * Keeps the player from doing needless work while it is pulled up and down, so it does not stutter on the way
     * down. Off puts SoundCloud's own behaviour back. On by default.
     */
    public static final BoolSetting SMOOTH_PLAYER_COLLAPSE = new BoolSetting(Settings.SMOOTH_PLAYER_COLLAPSE, true);
    /**
     * The open player shows the whole cover between the title and the waveform, on a blurred copy of it, instead of
     * SoundCloud's strip of it that slides sideways. On by default; written at once, the app restarts after a switch.
     */
    public static final BoolSetting WHOLE_PLAYER_COVER = new BoolSetting(Settings.WHOLE_PLAYER_COVER, true, true);
    /** The end of a track fades out and the next one fades in. Off by default. */
    public static final BoolSetting CROSSFADE = new BoolSetting(Settings.CROSSFADE, false);
    /** Smooth loudness normalization across tracks, preserving dynamics. Off by default. */
    public static final BoolSetting LOUDNESS_NORMALIZATION = new BoolSetting(Settings.LOUDNESS_NORMALIZATION, false);
    /**
     * The next track starts without a gap: it is opened in a second player ahead and goes on the moment the first one
     * ends, as on Arsound Desktop; only for a track on the phone (a streamed one starts the usual way). Off by default until it is tried on a phone.
     */
    public static final BoolSetting GAPLESS = new BoolSetting(Settings.GAPLESS, false);
    /** Every track plays slowed, unless its title says it is slowed or sped up already. Off by default. */
    public static final BoolSetting SLOWED_PLAYBACK = new BoolSetting(Settings.SLOWED_PLAYBACK, false);
    /** Hides the comments that pop up over the player and their marks on the waveform. Off by default. */
    public static final BoolSetting HIDE_PLAYER_COMMENTS = new BoolSetting(Settings.HIDE_PLAYER_COMMENTS, false);
    public static final BoolSetting DUPLICATE_FILTER = new BoolSetting(Settings.DUPLICATE_FILTER, false);
    public static final BoolSetting MERGE_EDITED_VERSIONS = new BoolSetting(Settings.MERGE_EDITED_VERSIONS, false);
    /** The Feed tab leaves out reposts, as the desktop's "Hide reposts" tick does. Off by default. */
    public static final BoolSetting HIDE_FEED_REPOSTS = new BoolSetting(Settings.HIDE_FEED_REPOSTS, false);
    public static final BoolSetting DEVELOPER_MODE = new BoolSetting(Settings.DEVELOPER_MODE, false);
    /**
     * Controls the player-level ad request guard. Enabled by default because an ad request that
     * cannot be fulfilled otherwise leaves the player in an unnecessary loading state.
     */
    public static final BoolSetting BLOCK_PLAYBACK_ADS = new BoolSetting(Settings.BLOCK_PLAYBACK_ADS, true);
    /**
     * Removes the playlist import banner ("Transfer your gems") from the library. On by default:
     * the banner comes back on its own after it is closed.
     */
    public static final BoolSetting HIDE_IMPORT_BANNER = new BoolSetting(Settings.HIDE_IMPORT_BANNER, true);
    /** Motion blur of a list or a pager while it moves fast (motion/MotionBlur). Off by default. */
    public static final BoolSetting MOTION_BLUR = new BoolSetting(Settings.MOTION_BLUR, false);
    /** Cards and outlines for the Library and the track lists. Off by default: SoundCloud's rows stay plain. */
    public static final BoolSetting CARDS_ENABLED = new BoolSetting(Settings.CARDS_ENABLED, false);
    /** Motion blur for scrolling up and down. On by default; counts only with {@link #MOTION_BLUR}. */
    public static final BoolSetting MOTION_BLUR_SCROLL = new BoolSetting(Settings.MOTION_BLUR_SCROLL, true);
    /** Motion blur for swipes to the sides (tabs, pagers). On by default; counts only with {@link #MOTION_BLUR}. */
    public static final BoolSetting MOTION_BLUR_SWIPES = new BoolSetting(Settings.MOTION_BLUR_SWIPES, true);
}
