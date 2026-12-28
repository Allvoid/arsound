package app.revanced.extension.soundcloud.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicReference;

public class PlayerPageRecoveryTest {

    public static final class StandardBehaviorSubject {
        private final boolean complete;
        private final boolean errored;

        StandardBehaviorSubject(boolean complete, boolean errored) {
            this.complete = complete;
            this.errored = errored;
        }

        public boolean hasComplete() {
            return complete;
        }

        public boolean hasThrowable() {
            return errored;
        }
    }

    public static final class ShrunkBehaviorSubject {
        public final AtomicReference<Object> a = new AtomicReference<>();
        public final AtomicReference<Object> e = new AtomicReference<>();
    }

    public enum NotificationLite {
        COMPLETE
    }

    public static final class FakeNotFound {
        private final Exception exception;

        FakeNotFound(Exception exception) {
            this.exception = exception;
        }

        public Exception getException() {
            return exception;
        }
    }

    @Test
    public void detectsStandardCompletedOrErroredSubjects() {
        StandardBehaviorSubject alive = new StandardBehaviorSubject(false, false);
        StandardBehaviorSubject completed = new StandardBehaviorSubject(true, false);
        StandardBehaviorSubject errored = new StandardBehaviorSubject(false, true);

        assertSame(alive, PlayerPageRecovery.aliveSubject(alive));
        assertNull(PlayerPageRecovery.aliveSubject(completed));
        assertNull(PlayerPageRecovery.aliveSubject(errored));
    }

    @Test
    public void detectsShrunkTerminatedBehaviorSubjects() {
        ShrunkBehaviorSubject alive = new ShrunkBehaviorSubject();
        alive.a.set("track-item");
        assertFalse(PlayerPageRecovery.isTerminatedSubject(alive));
        assertSame(alive, PlayerPageRecovery.aliveSubject(alive));

        ShrunkBehaviorSubject completed = new ShrunkBehaviorSubject();
        completed.a.set(NotificationLite.COMPLETE);
        assertTrue(PlayerPageRecovery.isTerminatedSubject(completed));
        assertNull(PlayerPageRecovery.aliveSubject(completed));

        ShrunkBehaviorSubject errored = new ShrunkBehaviorSubject();
        errored.e.set(new RuntimeException("terminated"));
        assertTrue(PlayerPageRecovery.isTerminatedSubject(errored));
        assertNull(PlayerPageRecovery.aliveSubject(errored));
    }

    @Test
    public void dropsTransientOrLocallyPlayableNotFoundAndKeepsRealMissing() {
        assertTrue(PlayerPageRecovery.shouldDropNotFound(true, false));
        assertTrue(PlayerPageRecovery.shouldDropNotFound(false, true));
        assertTrue(PlayerPageRecovery.shouldDropNotFound(true, true));
        assertFalse(PlayerPageRecovery.shouldDropNotFound(false, false));

        // Non-NotFound responses always pass through.
        assertTrue(PlayerPageRecovery.shouldForwardResponse("FoundItem", "soundcloud:tracks:123"));
    }

    @Test
    public void recognizesTerminalMarkers() {
        assertFalse(PlayerPageRecovery.isTerminalMarker(null));
        assertFalse(PlayerPageRecovery.isTerminalMarker("TrackItem"));
        assertTrue(PlayerPageRecovery.isTerminalMarker(new IllegalStateException("done")));
        assertTrue(PlayerPageRecovery.isTerminalMarker(NotificationLite.COMPLETE));
    }
}
