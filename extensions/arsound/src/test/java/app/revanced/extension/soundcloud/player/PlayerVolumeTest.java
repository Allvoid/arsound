package app.revanced.extension.soundcloud.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PlayerVolumeTest {

    @Test
    public void fullVolumeAlreadyAppliedOnAudiblePlayerIsSkipped() {
        assertFalse(PlayerVolume.shouldApply(1f, 1f, false, 1f));
        assertFalse(PlayerVolume.shouldApply(1f, 1f, false, Float.NaN));
    }

    @Test
    public void switchingToAnotherPlayerInstanceAlwaysSyncsVolume() {
        assertTrue(PlayerVolume.shouldApply(1f, 1f, true, 1f));
        assertTrue(PlayerVolume.shouldApply(1f, 1f, true, Float.NaN));
    }

    @Test
    public void silentPlayerTriggersRestoreWhenTargetIsAudible() {
        // Reproduces ticket #167: BaseExoPlayer left at 0.00 while PlayerVolume thinks applied == 1.00.
        assertTrue(PlayerVolume.shouldApply(1f, 1f, false, 0f));
        assertTrue(PlayerVolume.shouldApply(1f, 1f, false, 0.01f));
    }

    @Test
    public void soundCloudDuckingIsNotOverwritten() {
        // SoundCloud ducks to 0.10 on transient audio focus loss; must stay untouched.
        assertFalse(PlayerVolume.shouldApply(1f, 1f, false, 0.10f));
        assertFalse(PlayerVolume.shouldApply(1f, 1f, false, 0.50f));
    }

    @Test
    public void lowerTargetOrPreviousFadeAlwaysApplies() {
        assertTrue(PlayerVolume.shouldApply(0.5f, 1f, false, 1f));
        assertTrue(PlayerVolume.shouldApply(0f, 0f, false, 0f));
        assertTrue(PlayerVolume.shouldApply(1f, 0f, false, 0f));
    }
}
