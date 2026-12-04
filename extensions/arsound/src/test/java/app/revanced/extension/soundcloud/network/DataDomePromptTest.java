package app.revanced.extension.soundcloud.network;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

public class DataDomePromptTest {

    @Before
    public void resetCooldown() {
        DataDomePrompt.clearCooldown();
    }

    @Test
    public void cooldownStartsInactive() {
        assertFalse(DataDomePrompt.shouldAutoPostpone(1_000L));
    }

    @Test
    public void postponeSuppressesRepeatedPromptsUntilCooldownExpires() {
        DataDomePrompt.markPostponed(10_000L);
        assertTrue(DataDomePrompt.shouldAutoPostpone(10_000L));
        assertTrue(DataDomePrompt.shouldAutoPostpone(10_000L + DataDomePrompt.POSTPONE_COOLDOWN_MS - 1L));
        assertFalse(DataDomePrompt.shouldAutoPostpone(10_000L + DataDomePrompt.POSTPONE_COOLDOWN_MS));
        // Once expired, it stays cleared.
        assertFalse(DataDomePrompt.shouldAutoPostpone(10_000L + DataDomePrompt.POSTPONE_COOLDOWN_MS + 5_000L));
    }

    @Test
    public void verifyClearsCooldownImmediately() {
        DataDomePrompt.markPostponed(5_000L);
        assertTrue(DataDomePrompt.shouldAutoPostpone(6_000L));
        DataDomePrompt.clearCooldown();
        assertFalse(DataDomePrompt.shouldAutoPostpone(6_001L));
    }

    @Test
    public void negativeMonotonicTimestampsAndBackwardClockDoNotStick() {
        DataDomePrompt.markPostponed(-50_000L);
        assertTrue(DataDomePrompt.shouldAutoPostpone(-50_000L + 100L));
        assertFalse(DataDomePrompt.shouldAutoPostpone(-50_000L - 1L));

        DataDomePrompt.markPostponed(-50_000L);
        assertFalse(DataDomePrompt.shouldAutoPostpone(-50_000L + DataDomePrompt.POSTPONE_COOLDOWN_MS));
    }
}
