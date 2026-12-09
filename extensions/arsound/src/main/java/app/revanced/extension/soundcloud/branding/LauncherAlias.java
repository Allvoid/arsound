package app.revanced.extension.soundcloud.branding;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import app.revanced.extension.shared.Logger;

/**
 * Which launcher entry is enabled. Every icon variant is its own entry (an activity alias of SoundCloud's start
 * screen), and only one of them is enabled.
 */
final class LauncherAlias {
    private static final String PREFERENCES_NAME = "arsound_app_icon";
    private static final String CHOSEN = "chosen";

    private LauncherAlias() {
    }

    private static ComponentName component(Context context, String className) {
        return new ComponentName(context.getPackageName(), className);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE);
    }

    /** Returns every MAIN/LAUNCHER activity or activity-alias currently active for this package. */
    private static List<String> activeLauncherClasses(Context context, PackageManager manager) {
        Intent query = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setPackage(context.getPackageName());
        List<ResolveInfo> resolved = manager.queryIntentActivities(query, 0);
        List<String> names = new ArrayList<>(resolved.size());
        for (ResolveInfo info : resolved) {
            if (info.activityInfo != null && info.activityInfo.name != null) names.add(info.activityInfo.name);
        }
        return names;
    }

    private static boolean isComponentDisabled(Context context, PackageManager manager, String className) {
        try {
            return manager.getComponentEnabledSetting(component(context, className))
                    == PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        } catch (Exception ex) {
            return false;
        }
    }

    private static boolean isComponentEnabledOrDefault(PackageManager manager, ComponentName name, String defaultAlias) {
        try {
            int state = manager.getComponentEnabledSetting(name);
            return state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    || (state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && name.getClassName().equals(defaultAlias));
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * Re-enables the activities behind the icon if something disabled them: LauncherActivity (an earlier build's
     * native SoundCloud switcher did) and, since 1.3.6, the alias target RecoveryActivity, without which no icon shows.
     */
    static void healIfNeeded(Context context) {
        try {
            PackageManager manager = context.getPackageManager();
            for (String className : new String[]{
                    LauncherSwitchPlan.LAUNCHER_ACTIVITY, LauncherSwitchPlan.ALIAS_TARGET_ACTIVITY}) {
                if (!isComponentDisabled(context, manager, className)) continue;
                manager.setComponentEnabledSetting(component(context, className),
                        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP);
                Logger.printInfo(() -> "Re-enabled disabled " + className);
            }
        } catch (Exception ex) {
            Logger.printException(() -> "Could not heal the launcher activities", ex);
        }
    }

    /** The variant whose launcher entry is enabled; the default one if the user never changed it. */
    static String current(Context context) {
        healIfNeeded(context);
        PackageManager manager = context.getPackageManager();
        String chosen = preferences(context).getString(CHOSEN, null);
        List<String> active = activeLauncherClasses(context, manager);
        String found = LauncherSwitchPlan.resolveCurrent(active, chosen, IconCatalog.defaultId(), IconCatalog::isKnown);
        if (!found.equals(chosen)) {
            preferences(context).edit().putString(CHOSEN, found).apply();
        }
        return found;
    }

    /**
     * Shows another icon. Commits the choice synchronously, re-enables {@code LauncherActivity} if needed, enables
     * only the chosen alias, and disables all other active launcher components (atomically on Android 13+).
     */
    static boolean apply(Context context, String id) {
        try {
            PackageManager manager = context.getPackageManager();
            String before = preferences(context).getString(CHOSEN, null);
            // Commit synchronously before PackageManager flips component states in case the launcher/OS kills the task.
            preferences(context).edit().putString(CHOSEN, id).commit();

            List<String> active = activeLauncherClasses(context, manager);
            boolean launcherDisabled = isComponentDisabled(context, manager, LauncherSwitchPlan.LAUNCHER_ACTIVITY);
            boolean aliasTargetDisabled = isComponentDisabled(context, manager, LauncherSwitchPlan.ALIAS_TARGET_ACTIVITY);
            LauncherSwitchPlan.Plan plan = LauncherSwitchPlan.build(
                    id, IconCatalog.defaultId(), before, active, launcherDisabled, aliasTargetDisabled);

            String defaultAlias = LauncherSwitchPlan.ALIAS_PREFIX + IconCatalog.defaultId();
            List<String> toDisable = new ArrayList<>();
            for (String className : plan.disableComponents) {
                ComponentName candidate = component(context, className);
                if (active.contains(className) || isComponentEnabledOrDefault(manager, candidate, defaultAlias)) {
                    toDisable.add(className);
                }
            }

            if (!applyAtomicallyIfSupported(context, manager, plan, toDisable)) {
                applySequentially(context, manager, plan, toDisable);
            }

            BrandMark.onIconChanged(id);
            List<String> after = activeLauncherClasses(context, manager);
            Logger.printInfo(() -> "App icon changed to " + id + " (active: " + after + ")");
            return true;
        } catch (Exception ex) {
            Logger.printException(() -> "Could not change the app icon", ex);
            return false;
        }
    }

    private static boolean applyAtomicallyIfSupported(Context context,
                                                      PackageManager manager,
                                                      LauncherSwitchPlan.Plan plan,
                                                      List<String> toDisable) {
        if (Build.VERSION.SDK_INT < 33) return false;
        try {
            Class<?> settingClass = Class.forName("android.content.pm.PackageManager$ComponentEnabledSetting");
            Constructor<?> ctor = settingClass.getConstructor(ComponentName.class, int.class, int.class);
            Method batchMethod = PackageManager.class.getMethod("setComponentEnabledSettings", List.class);

            List<Object> batch = new ArrayList<>();
            if (plan.enableLauncherActivity) {
                batch.add(ctor.newInstance(component(context, LauncherSwitchPlan.LAUNCHER_ACTIVITY),
                        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP));
            }
            if (plan.enableAliasTarget) {
                batch.add(ctor.newInstance(component(context, LauncherSwitchPlan.ALIAS_TARGET_ACTIVITY),
                        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP));
            }
            batch.add(ctor.newInstance(component(context, plan.enableAlias),
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP));
            for (String className : toDisable) {
                batch.add(ctor.newInstance(component(context, className),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP));
            }
            batchMethod.invoke(manager, batch);
            return true;
        } catch (Throwable ex) {
            Logger.printInfo(() -> "Atomic icon switch unavailable, using sequential update: " + ex);
            return false;
        }
    }

    private static void applySequentially(Context context,
                                          PackageManager manager,
                                          LauncherSwitchPlan.Plan plan,
                                          List<String> toDisable) {
        if (plan.enableLauncherActivity) {
            manager.setComponentEnabledSetting(component(context, LauncherSwitchPlan.LAUNCHER_ACTIVITY),
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP);
        }
        if (plan.enableAliasTarget) {
            manager.setComponentEnabledSetting(component(context, LauncherSwitchPlan.ALIAS_TARGET_ACTIVITY),
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP);
        }
        manager.setComponentEnabledSetting(component(context, plan.enableAlias),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
        for (String className : toDisable) {
            try {
                manager.setComponentEnabledSetting(component(context, className),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
            } catch (Exception ex) {
                Logger.printInfo(() -> "Could not disable launcher component " + className + ": " + ex);
            }
        }
    }
}
