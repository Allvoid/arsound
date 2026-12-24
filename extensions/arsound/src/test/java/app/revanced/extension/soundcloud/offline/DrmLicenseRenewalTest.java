package app.revanced.extension.soundcloud.offline;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DrmLicenseRenewalTest {
    private static final long T0 = 1_700_000_000_000L;

    @Test
    public void skipsWhenOffline() {
        assertFalse(DrmLicenseRenewal.shouldEnqueue(T0, 0, false, false, "SE", false));
        assertFalse(DrmLicenseRenewal.shouldEnqueue(T0, 0, false, true, "SE", false));
    }

    @Test
    public void waitsForAllowedCountryWhenRegionGuardIsActive() {
        assertFalse(DrmLicenseRenewal.shouldEnqueue(T0, 0, true, true, null, false));
        assertFalse(DrmLicenseRenewal.shouldEnqueue(T0, 0, true, true, "RU", true));
        assertTrue(DrmLicenseRenewal.shouldEnqueue(T0, 0, true, true, "SE", false));
    }

    @Test
    public void runsWithoutCountryWhenRegionGuardIsOff() {
        assertTrue(DrmLicenseRenewal.shouldEnqueue(T0, 0, true, false, null, false));
    }

    @Test
    public void respectsCooldownAndClockRollback() {
        long justBefore = T0 + DrmLicenseRenewal.COOLDOWN_MS - 1;
        long atCooldown = T0 + DrmLicenseRenewal.COOLDOWN_MS;
        assertFalse(DrmLicenseRenewal.shouldEnqueue(justBefore, T0, true, true, "SE", false));
        assertTrue(DrmLicenseRenewal.shouldEnqueue(atCooldown, T0, true, true, "SE", false));
        assertTrue(DrmLicenseRenewal.shouldEnqueue(T0 - 60_000, T0, true, true, "SE", false));
    }

    @Test
    public void cancelsOnlyWithinShortWindowAfterEnqueue() {
        assertFalse(DrmLicenseRenewal.shouldCancelOnBlocked(T0, 0));
        assertTrue(DrmLicenseRenewal.shouldCancelOnBlocked(T0 + DrmLicenseRenewal.CANCEL_WINDOW_MS - 1, T0));
        assertFalse(DrmLicenseRenewal.shouldCancelOnBlocked(T0 + DrmLicenseRenewal.CANCEL_WINDOW_MS, T0));
        assertFalse(DrmLicenseRenewal.shouldCancelOnBlocked(T0 - 1_000, T0));
    }

    @Test
    public void detectsWorkManagerNotInitializedThroughReflectionWrapper() {
        IllegalStateException root = new IllegalStateException("WorkManager is not initialized properly.");
        java.lang.reflect.InvocationTargetException wrapped = new java.lang.reflect.InvocationTargetException(root);
        assertTrue(DrmLicenseRenewal.isWorkManagerUninitialized(root));
        assertTrue(DrmLicenseRenewal.isWorkManagerUninitialized(wrapped));
        assertFalse(DrmLicenseRenewal.isWorkManagerUninitialized(new IllegalStateException("other error")));
        assertFalse(DrmLicenseRenewal.isWorkManagerUninitialized(null));
    }
}
