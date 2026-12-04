package app.revanced.extension.soundcloud.shared;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

import kotlin.Unit;

/**
 * Resolves {@link Unit}'s singleton instance without hardcoding the field name, because R8 renames
 * {@code Unit.INSTANCE} (e.g. to {@code a}) in shrunk SoundCloud builds.
 */
public final class KotlinUnit {
    public static final Unit INSTANCE = resolve();

    private KotlinUnit() {
    }

    private static Unit resolve() {
        for (Field f : Unit.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == Unit.class) {
                try {
                    f.setAccessible(true);
                    return (Unit) f.get(null);
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }
}
