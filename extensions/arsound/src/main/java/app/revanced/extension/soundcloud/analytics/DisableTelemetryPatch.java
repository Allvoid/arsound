package app.revanced.extension.soundcloud.analytics;

import app.revanced.extension.soundcloud.settings.Settings;

@SuppressWarnings("unused")
public final class DisableTelemetryPatch {
    private static final String PLAYBACK_SESSION_EVENT_PREFIX =
            "com.soundcloud.android.foundation.events.PlaybackSessionEvent";

    /**
     * Injection point in {@code EventLoggerAnalyticsProvider.b(TrackingEvent)}.
     * When telemetry is disabled, only playback session events are allowed so SoundCloud still counts
     * 30-second track plays for Play History and Fan Leaderboard.
     */
    public static boolean shouldTrackEvent(Object event) {
        if (Settings.isTelemetryEnabled()) return true;
        return event != null && event.getClass().getName().startsWith(PLAYBACK_SESSION_EVENT_PREFIX);
    }

    /** Injection point for playback performance and error telemetry methods. */
    public static boolean shouldTrackTelemetry() {
        return Settings.isTelemetryEnabled();
    }
}
