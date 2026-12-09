package app.revanced.extension.soundcloud.branding;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public class LauncherSwitchPlanTest {
    private static final String DEFAULT_ID = "classic";
    private static final Set<String> KNOWN = new HashSet<>(Arrays.asList("classic", "dark", "sc_sunset"));

    @Test
    public void normalSwitchEnablesTargetAndDisablesOldAndDefault() {
        LauncherSwitchPlan.Plan plan = LauncherSwitchPlan.build(
                "dark",
                DEFAULT_ID,
                "classic",
                Collections.singletonList(LauncherSwitchPlan.ALIAS_PREFIX + "classic"),
                false,
                false);
        assertFalse(plan.enableLauncherActivity);
        assertFalse(plan.enableAliasTarget);
        assertEquals(LauncherSwitchPlan.ALIAS_PREFIX + "dark", plan.enableAlias);
        assertEquals(Collections.singletonList(LauncherSwitchPlan.ALIAS_PREFIX + "classic"), plan.disableComponents);
    }

    @Test
    public void healsDisabledTargetActivityAndRogueAliases() {
        LauncherSwitchPlan.Plan plan = LauncherSwitchPlan.build(
                "classic",
                DEFAULT_ID,
                null,
                Arrays.asList(
                        "com.soundcloud.android.launcher.LauncherActivitySunsetIconAlias",
                        LauncherSwitchPlan.ALIAS_PREFIX + "dark",
                        LauncherSwitchPlan.LAUNCHER_ACTIVITY,
                        LauncherSwitchPlan.ALIAS_TARGET_ACTIVITY),
                true,
                true);
        assertTrue(plan.enableLauncherActivity);
        assertTrue(plan.enableAliasTarget);
        assertEquals(LauncherSwitchPlan.ALIAS_PREFIX + "classic", plan.enableAlias);
        assertEquals(
                Arrays.asList(
                        "com.soundcloud.android.launcher.LauncherActivitySunsetIconAlias",
                        LauncherSwitchPlan.ALIAS_PREFIX + "dark"),
                plan.disableComponents);
    }

    @Test
    public void resolveCurrentPrefersActiveLauncherStateOverStalePref() {
        assertEquals("dark", LauncherSwitchPlan.resolveCurrent(
                Collections.singletonList(LauncherSwitchPlan.ALIAS_PREFIX + "dark"),
                "classic",
                DEFAULT_ID,
                KNOWN::contains));
        assertEquals("classic", LauncherSwitchPlan.resolveCurrent(
                Arrays.asList(LauncherSwitchPlan.ALIAS_PREFIX + "dark", LauncherSwitchPlan.ALIAS_PREFIX + "classic"),
                "classic",
                DEFAULT_ID,
                KNOWN::contains));
        assertEquals(DEFAULT_ID, LauncherSwitchPlan.resolveCurrent(
                Collections.emptyList(),
                null,
                DEFAULT_ID,
                KNOWN::contains));
    }
}
