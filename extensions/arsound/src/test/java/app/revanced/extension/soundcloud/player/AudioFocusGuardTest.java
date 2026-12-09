package app.revanced.extension.soundcloud.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AudioFocusGuardTest {
    private static final int GRANTED = 1;
    private static final int FAILED = 0;
    private static final int DELAYED = 2;

    @Test
    public void aGrantAlwaysAllowsPlayback() {
        assertTrue(AudioFocusGuard.mayPlay(false, GRANTED));
        assertTrue(AudioFocusGuard.mayPlay(true, GRANTED));
    }

    @Test
    public void aRefusalWhileTheFocusIsHeldIsIgnored() {
        // The automatic next track in the background: Android may answer FAILED although the focus is held.
        assertTrue(AudioFocusGuard.mayPlay(true, FAILED));
        assertTrue(AudioFocusGuard.mayPlay(true, DELAYED));
    }

    @Test
    public void aRefusalWithoutTheFocusStopsThePlayer() {
        assertFalse(AudioFocusGuard.mayPlay(false, FAILED));
        assertFalse(AudioFocusGuard.mayPlay(false, DELAYED));
    }

    @Test
    public void anEndedEventOfAPausedPlayerIsIgnored() {
        assertTrue(AudioFocusGuard.ignoreEndedWhilePaused(false, 4));
    }

    @Test
    public void aRealCompletionIsNotIgnored() {
        assertFalse(AudioFocusGuard.ignoreEndedWhilePaused(true, 4));
        assertFalse(AudioFocusGuard.ignoreEndedWhilePaused(false, 3));
        assertFalse(AudioFocusGuard.ignoreEndedWhilePaused(true, 3));
    }
}
