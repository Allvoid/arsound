package app.revanced.extension.soundcloud.branding;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Pure planning logic for switching launcher activity-aliases cleanly and healing a disabled target activity or
 * competing aliases without depending on Android classes, so it runs on the JVM.
 */
final class LauncherSwitchPlan {
    static final String LAUNCHER_ACTIVITY = "com.soundcloud.android.launcher.LauncherActivity";
    /** Must match the alias names the branding patch adds to the manifest. */
    static final String ALIAS_PREFIX = "com.soundcloud.android.launcher.ArsoundIcon_";

    static final class Plan {
        final boolean enableLauncherActivity;
        final String enableAlias;
        final List<String> disableComponents;

        Plan(boolean enableLauncherActivity, String enableAlias, List<String> disableComponents) {
            this.enableLauncherActivity = enableLauncherActivity;
            this.enableAlias = enableAlias;
            this.disableComponents = disableComponents;
        }
    }

    private LauncherSwitchPlan() {
    }

    /** Picks the active icon id from what the launcher reports, preferring {@code chosenPref} if active. */
    static String resolveCurrent(Collection<String> activeLauncherClasses,
                                 String chosenPref,
                                 String defaultId,
                                 Predicate<String> isKnownId) {
        List<String> activeKnown = new ArrayList<>();
        for (String cls : activeLauncherClasses) {
            if (cls != null && cls.startsWith(ALIAS_PREFIX)) {
                String id = cls.substring(ALIAS_PREFIX.length());
                if (isKnownId.test(id)) activeKnown.add(id);
            }
        }
        if (chosenPref != null && activeKnown.contains(chosenPref)) return chosenPref;
        if (!activeKnown.isEmpty()) return activeKnown.get(0);
        if (chosenPref != null && isKnownId.test(chosenPref)) return chosenPref;
        return defaultId;
    }

    /** Computes which components must be enabled or disabled for a clean single-icon state. */
    static Plan build(String targetId,
                      String defaultId,
                      String beforePref,
                      Collection<String> activeLauncherClasses,
                      boolean targetActivityDisabled) {
        String enableAlias = ALIAS_PREFIX + targetId;
        Set<String> disable = new LinkedHashSet<>();
        for (String cls : activeLauncherClasses) {
            if (cls != null && !cls.equals(enableAlias) && !cls.equals(LAUNCHER_ACTIVITY)) {
                disable.add(cls);
            }
        }
        if (beforePref != null && !beforePref.equals(targetId)) {
            disable.add(ALIAS_PREFIX + beforePref);
        }
        if (defaultId != null && !defaultId.equals(targetId)) {
            disable.add(ALIAS_PREFIX + defaultId);
        }
        disable.remove(LAUNCHER_ACTIVITY);
        disable.remove(enableAlias);
        return new Plan(targetActivityDisabled, enableAlias, new ArrayList<>(disable));
    }
}
