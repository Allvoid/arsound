package app.revanced.extension.soundcloud.region;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

import androidx.compose.runtime.Composer;
import androidx.compose.ui.Modifier;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.settings.Settings;
import app.revanced.extension.soundcloud.shared.AppResources;

/**
 * A "?" next to unavailable tracks (Go+ preview, geo-blocked, or greyed-out tracks), which explains why
 * the track cannot be played in full and what helps.
 * <p>
 * SoundCloud draws the line of labels under a track title in two ways, a View ({@code MetaLabel}) and a Compose
 * one, both from the same list of label types. The patch remembers unavailable {@code TrackAccess} states when
 * {@code MetaLabel.ViewState} is built, carries that mark across {@code MetaLabelUtilsKt.a} onto the built label
 * list, and also checks for the geo-lock icon directly. The banner at the top of the track page is a third
 * place and gets its badge directly.
 */
@SuppressWarnings("unused")
public final class RegionHint {
    private static final String LOCK_ICON = "ic_labels_geo_locked";

    /**
     * Whether the label line being built holds the label. Set by {@link #noteLabels} and used by the call that
     * follows it in the same function, so it never outlives one line.
     */
    private static final ThreadLocal<Boolean> LINE_HAS_LABEL = new ThreadLocal<>();
    /** TrackAccess of the MetaLabel.ViewState currently being constructed in MetaLabelsKt. */
    private static final ThreadLocal<Object> CURRENT_ACCESS = new ThreadLocal<>();
    /** Whether the MetaLabel.ViewState currently being converted in MetaLabelUtilsKt.a needs the hint badge. */
    private static final ThreadLocal<Boolean> BUILDING_NEEDS_HINT = new ThreadLocal<>();

    private static final Object MAP_LOCK = new Object();
    private static final ReferenceQueue<Object> META_QUEUE = new ReferenceQueue<>();
    private static final Set<IdentityWeakKey> META_NEEDS_HINT = new HashSet<>();
    private static final ReferenceQueue<Object> LABELS_QUEUE = new ReferenceQueue<>();
    private static final Set<IdentityWeakKey> LABELS_NEED_HINT = new HashSet<>();

    private static volatile int lockIcon;
    private static volatile AccessMethods accessMethods;

    /**
     * The three TrackAccess methods, cached per concrete class. An immutable holder in one volatile field: a reader
     * never sees methods of one class next to the type of another. Keyed by the concrete class, because the methods
     * may be declared in an interface or a superclass.
     */
    private static final class AccessMethods {
        final Class<?> type;
        final Method availability;
        final Method requiredPlan;
        final Method unavailable;

        AccessMethods(Class<?> type) throws NoSuchMethodException {
            this.type = type;
            this.availability = type.getMethod("getAvailability");
            this.requiredPlan = type.getMethod("getRequiredPlan");
            this.unavailable = type.getMethod("isUnavailable");
        }
    }

    private static final class IdentityWeakKey extends WeakReference<Object> {
        private final int hash;

        IdentityWeakKey(Object referent, ReferenceQueue<Object> queue) {
            super(referent, queue);
            this.hash = System.identityHashCode(referent);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof IdentityWeakKey)) return false;
            Object a = get();
            Object b = ((IdentityWeakKey) other).get();
            return a != null && a == b;
        }
    }

    private RegionHint() {
    }

    static boolean isEnabled() {
        return Settings.isRegionHintEnabled();
    }

    /** "Don't show again" was ticked: no badge is shown from now on, and those on screen go. */
    static void turnOff(boolean russian) {
        Settings.putBoolean(Settings.REGION_HINT, false);
        RegionHintBadge.hideAll();
        try {
            Utils.showToastShort(RegionHintText.hiddenToast(russian));
        } catch (RuntimeException ex) {
            Logger.printException(() -> "Could not say that the hint is hidden", ex);
        }
    }

    private static int lockIcon() {
        int icon = lockIcon;
        if (icon == 0) {
            Context context = Utils.getContext();
            if (context != null) lockIcon = icon = AppResources.identifier(context, LOCK_ICON, "drawable");
        }
        return icon;
    }

    /** Injection point. Called at the start of MetaLabelsKt track methods with the track's {@code TrackAccess}. */
    public static void onTrackAccess(Object trackAccess) {
        CURRENT_ACCESS.set(trackAccess);
    }

    /** Injection point. Called at every return of MetaLabelsKt track methods with the built {@code MetaLabel.ViewState}. */
    public static Object rememberTrackAccess(Object viewState) {
        Object access = CURRENT_ACCESS.get();
        CURRENT_ACCESS.remove();
        if (viewState == null || access == null) return viewState;
        try {
            if (needsHintForAccess(access)) {
                synchronized (MAP_LOCK) {
                    expunge(META_QUEUE, META_NEEDS_HINT);
                    META_NEEDS_HINT.add(new IdentityWeakKey(viewState, META_QUEUE));
                }
            }
        } catch (Exception ex) {
            Logger.printException(() -> "rememberTrackAccess failure", ex);
        }
        return viewState;
    }

    /** Injection point. Called at the start of {@code MetaLabelUtilsKt.a} with {@code MetaLabel.ViewState}. */
    public static void onBuildLabelsStart(Object viewState) {
        boolean needs = false;
        if (viewState != null) {
            synchronized (MAP_LOCK) {
                expunge(META_QUEUE, META_NEEDS_HINT);
                needs = META_NEEDS_HINT.contains(new IdentityWeakKey(viewState, null));
            }
        }
        BUILDING_NEEDS_HINT.set(needs);
    }

    /** Injection point. Called at every return of {@code MetaLabelUtilsKt.a} with the built {@code List<MetaLabelType>}. */
    public static Object onBuildLabelsEnd(Object labels) {
        boolean needs = Boolean.TRUE.equals(BUILDING_NEEDS_HINT.get());
        BUILDING_NEEDS_HINT.remove();
        // Never mark an empty list: it is often a shared singleton (EmptyList.INSTANCE) that never gets collected,
        // so the mark would stay forever and put a "?" on every track without labels.
        if (needs && labels instanceof List && !((List<?>) labels).isEmpty()) {
            synchronized (MAP_LOCK) {
                expunge(LABELS_QUEUE, LABELS_NEED_HINT);
                LABELS_NEED_HINT.add(new IdentityWeakKey(labels, LABELS_QUEUE));
            }
        }
        return labels;
    }

    private static boolean isMarkedLabels(List<?> labels) {
        if (labels == null) return false;
        synchronized (MAP_LOCK) {
            expunge(LABELS_QUEUE, LABELS_NEED_HINT);
            return LABELS_NEED_HINT.contains(new IdentityWeakKey(labels, null));
        }
    }

    private static void expunge(ReferenceQueue<Object> queue, Set<IdentityWeakKey> set) {
        Reference<?> ref;
        while ((ref = queue.poll()) != null) {
            set.remove(ref);
        }
    }

    /** True for Go/Go+ (UPSELLABLE), geo-blocked (BLOCKED), or unavailable (NOT_FOR_SALE) tracks. */
    static boolean needsHintForAccess(Object trackAccess) {
        if (trackAccess == null) return false;
        try {
            Class<?> cls = trackAccess.getClass();
            AccessMethods methods = accessMethods;
            if (methods == null || methods.type != cls) {
                methods = new AccessMethods(cls);
                accessMethods = methods;
            }
            Object availability = methods.availability.invoke(trackAccess);
            if (isRestrictedAvailability(availability == null ? null : String.valueOf(availability))) return true;
            if (methods.requiredPlan.invoke(trackAccess) != null) return true;
            return Boolean.TRUE.equals(methods.unavailable.invoke(trackAccess));
        } catch (Exception ex) {
            return false;
        }
    }

    static boolean isRestrictedAvailability(String name) {
        if (name == null || name.isEmpty()) return false;
        String upper = name.toUpperCase(Locale.ROOT);
        return upper.equals("UPSELLABLE") || upper.equals("BLOCKED") || upper.equals("NOT_FOR_SALE");
    }

    /**
     * Injection point. Called with the label types of a line, before the line is built.
     */
    public static void noteLabels(List<?> labels) {
        boolean found = false;
        try {
            found = isEnabled() && (GeoLabel.contains(labels, lockIcon()) || isMarkedLabels(labels));
        } catch (Exception ex) {
            Logger.printException(() -> "noteLabels failure", ex);
        }
        LINE_HAS_LABEL.set(found);
    }

    private static boolean takeLineHasLabel() {
        boolean found = Boolean.TRUE.equals(LINE_HAS_LABEL.get());
        LINE_HAS_LABEL.set(false);
        return found && isEnabled();
    }

    /**
     * Injection point. Called with the pieces of a Compose label line, right before it is laid out.
     *
     * @return The pieces, with the badge at the end if the line holds the label.
     */
    public static List<Object> appendBadge(List<Object> pieces) {
        try {
            boolean hasLabel = takeLineHasLabel();
            if (pieces.isEmpty() || !hasLabel) return pieces;
            List<Object> withBadge = new ArrayList<>(pieces);
            withBadge.add(ComposeBadge.INSTANCE);
            return withBadge;
        } catch (Exception ex) {
            Logger.printException(() -> "appendBadge failure", ex);
            return pieces;
        }
    }

    /**
     * Injection point. Called with the views of a View label line, right before they are put in the line.
     *
     * @return The views, with the badge at the end if the line holds the label.
     */
    public static List<View> appendBadgeView(List<View> views) {
        try {
            boolean hasLabel = takeLineHasLabel();
            if (views.isEmpty() || !hasLabel) return views;
            View badge = new RegionHintBadge(views.get(0).getContext());
            badge.setId(View.generateViewId());
            badge.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            List<View> withBadge = new ArrayList<>(views);
            withBadge.add(badge);
            return withBadge;
        } catch (Exception ex) {
            Logger.printException(() -> "appendBadgeView failure", ex);
            return views;
        }
    }

    /**
     * Injection point. Called in the row of the banner at the top of a track page, after its text.
     */
    public static void bannerBadge(Composer composer) {
        try {
            if (isEnabled()) ComposeBadge.INSTANCE.invoke(Modifier.Companion, composer, 0);
        } catch (Exception ex) {
            Logger.printException(() -> "bannerBadge failure", ex);
        }
    }
}
