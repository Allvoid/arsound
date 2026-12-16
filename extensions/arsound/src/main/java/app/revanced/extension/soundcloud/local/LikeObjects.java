package app.revanced.extension.soundcloud.local;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Date;

import app.revanced.extension.soundcloud.shared.Reflect;

/**
 * Makes the SoundCloud objects that stand for an imported file in the likes: its urn, a {@code Like} row for the
 * list and a {@code PlayItemInfo} for the play queue. Reflection, because the extension does not see the app's classes.
 */
final class LikeObjects {
    private final ClassLoader loader;
    private final Constructor<?> likeConstructor;
    private final Constructor<?> playItemConstructor;
    private final Field likeDateField;
    private final Field likeUrnField;
    private final Field playItemUrnField;

    LikeObjects(ClassLoader loader) throws ReflectiveOperationException {
        this.loader = loader;
        Class<?> urn = Class.forName("com.soundcloud.android.foundation.domain.Urn", false, loader);
        Class<?> likeClass = Class.forName("com.soundcloud.android.foundation.domain.collections.Like", false, loader);
        Class<?> playItemClass = Class.forName("com.soundcloud.android.data.core.PlayItemInfo", false, loader);
        likeConstructor = likeClass.getConstructor(urn, Date.class, boolean.class);
        playItemConstructor = playItemClass.getConstructor(urn, boolean.class);
        likeDateField = Reflect.field(likeClass, f -> f.getType() == Date.class && !Modifier.isStatic(f.getModifiers()));
        likeUrnField = Reflect.field(likeClass, f -> urn.isAssignableFrom(f.getType()) && !Modifier.isStatic(f.getModifiers()));
        playItemUrnField = Reflect.field(playItemClass, f -> urn.isAssignableFrom(f.getType()) && !Modifier.isStatic(f.getModifiers()));
    }

    /** The urn of the file, or null if the file is gone. */
    Object urn(File file) {
        return LocalAdditions.toUrn(loader, LocalAdditions.fileEntry(file));
    }

    /** A like of the file, made at the time the file was imported. */
    Object like(Object urn, File file) throws ReflectiveOperationException {
        return likeConstructor.newInstance(urn, new Date(file.lastModified()), false);
    }

    /** An entry of the play queue. */
    Object playItem(Object urn) throws ReflectiveOperationException {
        return playItemConstructor.newInstance(urn, false);
    }

    /** The creation timestamp of a {@code Like} in milliseconds, or 0 if unavailable. */
    long likeCreatedAt(Object like) {
        if (like == null || likeDateField == null) return 0L;
        try {
            Date date = (Date) likeDateField.get(like);
            return date != null ? date.getTime() : 0L;
        } catch (Exception ex) {
            return 0L;
        }
    }

    /** The urn string of a {@code Like}, or null if unavailable. */
    String likeUrn(Object like) {
        if (like == null || likeUrnField == null) return null;
        try {
            Object urn = likeUrnField.get(like);
            return urn != null ? String.valueOf(urn) : null;
        } catch (Exception ex) {
            return null;
        }
    }

    /** The urn string of a {@code PlayItemInfo}, or null if unavailable. */
    String playItemUrn(Object playItem) {
        if (playItem == null || playItemUrnField == null) return null;
        try {
            Object urn = playItemUrnField.get(playItem);
            return urn != null ? String.valueOf(urn) : null;
        } catch (Exception ex) {
            return null;
        }
    }

    /** True for the urn of a file on this phone, as opposed to a SoundCloud track. */
    static boolean isLocal(Object urn) {
        return Urns.isLocalFile(urn);
    }

    /** The file of a local urn, or null for any other urn. */
    static File fileOf(Object urn) {
        if (!Urns.isLocalFile(urn)) return null;
        try {
            return Urns.fileOf(urn);
        } catch (Exception ex) {
            return null;
        }
    }
}
