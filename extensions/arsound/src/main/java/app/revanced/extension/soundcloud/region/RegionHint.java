package app.revanced.extension.soundcloud.region;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

import androidx.compose.runtime.Composer;
import androidx.compose.ui.Modifier;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.settings.Settings;
import app.revanced.extension.soundcloud.shared.AppResources;
import app.revanced.extension.soundcloud.shared.Lang;
import app.revanced.extension.soundcloud.shared.Reflect;

/**
 * A "?" next to unavailable tracks (Go+ preview, geo-blocked, or region-snipped tracks), which explains why
 * the track cannot be played in full and what helps. Also clarifies generic "Unavailable" labels inline
 * using {@code TrackAccess} and {@code Track} policy/monetization fields.
 */
@SuppressWarnings("unused")
public final class RegionHint {
    private static final String LOCK_ICON = "ic_labels_geo_locked";
    private static final String NOT_AVAILABLE_STRING = "metadata_track_not_available";
    private static final String ICON_WITH_TEXT = "MetaLabelType$IconWithText";
    private static final String SECONDARY_TEXT = "com.soundcloud.android.ui.components.labels.MetaLabelType$SecondaryText";
    private static final String ICON_WITH_TEXT_CLASS = "com.soundcloud.android.ui.components.labels.MetaLabelType$IconWithText";

    private static final ThreadLocal<RegionHintText.Reason> LINE_REASON = new ThreadLocal<>();
    private static final ThreadLocal<Object> CURRENT_ITEM = new ThreadLocal<>();
    private static final ThreadLocal<Object> CURRENT_ACCESS = new ThreadLocal<>();
    private static final ThreadLocal<RegionHintText.Reason> BUILDING_REASON = new ThreadLocal<>();

    private static final Object MAP_LOCK = new Object();
    private static final ReferenceQueue<Object> META_QUEUE = new ReferenceQueue<>();
    private static final Map<IdentityWeakKey, RegionHintText.Reason> META_REASONS = new HashMap<>();
    private static final ReferenceQueue<Object> LABELS_QUEUE = new ReferenceQueue<>();
    private static final Map<IdentityWeakKey, RegionHintText.Reason> LABELS_REASONS = new HashMap<>();
    private static final Set<String> LOGGED_TRACKS = Collections.newSetFromMap(new ConcurrentHashMap<>());

    private static volatile int lockIcon;
    private static volatile String notAvailableText;
    private static volatile AccessMethods accessMethods;
    private static volatile TrackInfoMethods trackInfoMethods;
    private static volatile LabelFields labelFields;
    private static volatile SuggestionMethods suggestionMethods;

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

    private static final class TrackInfoMethods {
        final Class<?> itemType;
        final Method getTrack;
        final Method getUrn;
        final Method getTitle;
        final Method getBlocked;
        final Method getSnipped;
        final Method getSubMidTier;
        final Method getSubHighTier;
        final Method getMonetizationModel;
        final Method getTrackPolicy;
        final Method getSnippetDuration;
        final Method getFullDuration;

        TrackInfoMethods(Class<?> itemType) throws NoSuchMethodException {
            this.itemType = itemType;
            this.getTrack = itemType.getMethod("getTrack");
            Class<?> trackType = getTrack.getReturnType();
            this.getUrn = trackType.getMethod("getTrackUrn");
            this.getTitle = trackType.getMethod("getTitle");
            this.getBlocked = trackType.getMethod("getBlocked");
            this.getSnipped = trackType.getMethod("getSnipped");
            this.getSubMidTier = trackType.getMethod("getSubMidTier");
            this.getSubHighTier = trackType.getMethod("getSubHighTier");
            this.getMonetizationModel = trackType.getMethod("getMonetizationModel");
            this.getTrackPolicy = trackType.getMethod("getTrackPolicy");
            this.getSnippetDuration = trackType.getMethod("getSnippetDuration");
            this.getFullDuration = trackType.getMethod("getFullDuration");
        }
    }

    private static final class LabelFields {
        final Class<?> type;
        final Field text;
        final Field icon;
        final Constructor<?> constructor;

        LabelFields(Class<?> type) throws NoSuchMethodException {
            this.type = type;
            this.text = Reflect.field(type, f -> f.getType() == String.class && !Reflect.isStatic(f));
            this.icon = Reflect.field(type, f -> f.getType() == int.class && !Reflect.isStatic(f));
            this.constructor = type.getConstructor(String.class, int.class);
        }
    }

    private static final class SuggestionMethods {
        final Class<?> itemType;
        final Field policyField;
        final Method getBlocked;
        final Method getSnipped;
        final Method getSubMidTier;
        final Method getSubHighTier;
        final Method getRequiredPlan;
        final Field cellBindingField;
        final Field bindingMetaLabelField;
        final Method setMetaLabels;
        final Constructor<?> iconWithTextCtor;
        final Constructor<?> secondaryTextCtor;

        SuggestionMethods(Object item, Object cellView) throws Exception {
            this.itemType = item.getClass();
            ClassLoader loader = itemType.getClassLoader();
            this.policyField = Reflect.field(itemType,
                    f -> f.getType().getName().endsWith(".TrackPolicyFlags") && !Reflect.isStatic(f));
            Class<?> policyType = policyField.getType();
            this.getBlocked = policyType.getMethod("getBlocked");
            this.getSnipped = policyType.getMethod("getSnipped");
            this.getSubMidTier = policyType.getMethod("getSubMidTier");
            this.getSubHighTier = policyType.getMethod("getSubHighTier");
            this.getRequiredPlan = policyType.getMethod("getRequiredPlan");

            Class<?> cellType = cellView.getClass();
            this.cellBindingField = Reflect.field(cellType,
                    f -> f.getType().getName().endsWith(".LayoutCellMicroTrackBinding") && !Reflect.isStatic(f));
            Class<?> bindingType = cellBindingField.getType();
            this.bindingMetaLabelField = Reflect.field(bindingType,
                    f -> f.getType().getName().endsWith(".MetaLabel") && !Reflect.isStatic(f));
            this.setMetaLabels = bindingMetaLabelField.getType().getMethod("n", List.class);

            Class<?> iconCls = Class.forName(ICON_WITH_TEXT_CLASS, false, loader);
            this.iconWithTextCtor = iconCls.getConstructor(String.class, int.class);
            Class<?> secondaryCls = Class.forName(SECONDARY_TEXT, false, loader);
            this.secondaryTextCtor = secondaryCls.getConstructor(String.class, Integer.class);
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

    private static String notAvailableText() {
        String cached = notAvailableText;
        if (cached != null) return cached;
        Context context = Utils.getContext();
        if (context == null) return "";
        int id = AppResources.identifier(context, NOT_AVAILABLE_STRING, "string");
        String value = id != 0 ? context.getString(id) : "";
        notAvailableText = value;
        return value;
    }

    /** Injection point. Called at the start of MetaLabelsKt track methods with the track's {@code TrackItem}. */
    public static void onTrackItem(Object trackItem) {
        CURRENT_ITEM.set(trackItem);
    }

    /** Injection point. Called at the start of MetaLabelsKt track methods with the track's {@code TrackAccess}. */
    public static void onTrackAccess(Object trackAccess) {
        CURRENT_ACCESS.set(trackAccess);
    }

    /** Injection point. Called at every return of MetaLabelsKt track methods with the built {@code MetaLabel.ViewState}. */
    public static Object rememberTrackAccess(Object viewState) {
        Object access = CURRENT_ACCESS.get();
        Object item = CURRENT_ITEM.get();
        CURRENT_ACCESS.remove();
        CURRENT_ITEM.remove();
        if (viewState == null || access == null) return viewState;
        try {
            RegionHintText.Reason reason = reasonOf(item, access);
            if (reason != null) {
                synchronized (MAP_LOCK) {
                    expunge(META_QUEUE, META_REASONS);
                    META_REASONS.put(new IdentityWeakKey(viewState, META_QUEUE), reason);
                }
            }
        } catch (Exception ex) {
            Logger.printException(() -> "rememberTrackAccess failure", ex);
        }
        return viewState;
    }

    /** Injection point. Called at the start of {@code MetaLabelUtilsKt.a} with {@code MetaLabel.ViewState}. */
    public static void onBuildLabelsStart(Object viewState) {
        RegionHintText.Reason reason = null;
        if (viewState != null) {
            synchronized (MAP_LOCK) {
                expunge(META_QUEUE, META_REASONS);
                reason = META_REASONS.get(new IdentityWeakKey(viewState, null));
            }
        }
        BUILDING_REASON.set(reason);
    }

    /** Injection point. Called at every return of {@code MetaLabelUtilsKt.a} with the built {@code List<MetaLabelType>}. */
    public static Object onBuildLabelsEnd(Object labels) {
        RegionHintText.Reason reason = BUILDING_REASON.get();
        BUILDING_REASON.remove();
        // Never mark an empty list: it is often a shared singleton (EmptyList.INSTANCE) that never gets collected,
        // so the mark would stay forever and put a "?" on every track without labels.
        if (reason != null && labels instanceof List && !((List<?>) labels).isEmpty()) {
            List<?> result = replaceGenericUnavailableLabel((List<?>) labels, reason);
            synchronized (MAP_LOCK) {
                expunge(LABELS_QUEUE, LABELS_REASONS);
                LABELS_REASONS.put(new IdentityWeakKey(result, LABELS_QUEUE), reason);
            }
            return result;
        }
        return labels;
    }

    /**
     * Replaces SoundCloud's generic "Unavailable" ({@code metadata_track_not_available}) label text with a short
     * reason. Leaves geo-lock, no-Wi-Fi, no-connection, and no-storage labels untouched.
     */
    static List<?> replaceGenericUnavailableLabel(List<?> labels, RegionHintText.Reason reason) {
        String replacement = RegionHintText.inlineLabel(reason, Lang.russian());
        if (replacement == null || replacement.isEmpty()) return labels;
        String genericText = notAvailableText();
        int lock = lockIcon();
        List<Object> updated = null;
        for (int i = 0; i < labels.size(); i++) {
            Object label = labels.get(i);
            if (label == null || !label.getClass().getName().endsWith(ICON_WITH_TEXT)) continue;
            try {
                LabelFields fields = labelFields;
                if (fields == null || fields.type != label.getClass()) {
                    fields = new LabelFields(label.getClass());
                    labelFields = fields;
                }
                if (fields.text == null || fields.icon == null) continue;
                int icon = fields.icon.getInt(label);
                if (lock != 0 && icon == lock) continue;
                String current = String.valueOf(fields.text.get(label));
                boolean isGeneric = (!genericText.isEmpty() && genericText.equals(current))
                        || current.equals("Недоступно")
                        || current.equalsIgnoreCase("Unavailable")
                        || current.equalsIgnoreCase("Not available");
                if (!isGeneric) continue;
                if (updated == null) updated = new ArrayList<>(labels);
                updated.set(i, fields.constructor.newInstance(replacement, icon));
            } catch (Exception ex) {
                Logger.printException(() -> "Could not clarify unavailable track label", ex);
                return labels;
            }
        }
        return updated != null ? updated : labels;
    }

    private static RegionHintText.Reason reasonOfLabels(List<?> labels) {
        if (labels == null) return null;
        synchronized (MAP_LOCK) {
            expunge(LABELS_QUEUE, LABELS_REASONS);
            return LABELS_REASONS.get(new IdentityWeakKey(labels, null));
        }
    }

    private static void expunge(ReferenceQueue<Object> queue, Map<IdentityWeakKey, RegionHintText.Reason> map) {
        Reference<?> ref;
        while ((ref = queue.poll()) != null) {
            map.remove(ref);
        }
    }

    private static RegionHintText.Reason reasonOf(Object trackItem, Object trackAccess) {
        if (trackAccess == null) return null;
        try {
            Class<?> cls = trackAccess.getClass();
            AccessMethods methods = accessMethods;
            if (methods == null || methods.type != cls) {
                methods = new AccessMethods(cls);
                accessMethods = methods;
            }
            Object availabilityObj = methods.availability.invoke(trackAccess);
            Object planObj = methods.requiredPlan.invoke(trackAccess);
            boolean unavailable = Boolean.TRUE.equals(methods.unavailable.invoke(trackAccess));
            String availability = availabilityObj == null ? null : String.valueOf(availabilityObj);
            String requiredPlan = planObj == null ? null : String.valueOf(planObj);

            String monetization = null;
            String policy = null;
            boolean blocked = false;
            boolean snipped = false;
            boolean subMid = false;
            boolean subHigh = false;
            String urn = null;
            String title = null;
            long snippetMs = 0;
            long fullMs = 0;

            if (trackItem != null) {
                try {
                    TrackInfoMethods tm = trackInfoMethods;
                    if (tm == null || tm.itemType != trackItem.getClass()) {
                        tm = new TrackInfoMethods(trackItem.getClass());
                        trackInfoMethods = tm;
                    }
                    Object track = tm.getTrack.invoke(trackItem);
                    if (track != null) {
                        urn = String.valueOf(tm.getUrn.invoke(track));
                        title = String.valueOf(tm.getTitle.invoke(track));
                        blocked = Boolean.TRUE.equals(tm.getBlocked.invoke(track));
                        snipped = Boolean.TRUE.equals(tm.getSnipped.invoke(track));
                        subMid = Boolean.TRUE.equals(tm.getSubMidTier.invoke(track));
                        subHigh = Boolean.TRUE.equals(tm.getSubHighTier.invoke(track));
                        Object monObj = tm.getMonetizationModel.invoke(track);
                        monetization = monObj == null ? null : String.valueOf(monObj);
                        Object policyObj = tm.getTrackPolicy.invoke(track);
                        if (policyObj != null) {
                            Object p = policyObj.getClass().getMethod("getPolicy").invoke(policyObj);
                            policy = p == null ? null : String.valueOf(p);
                        }
                        snippetMs = ((Long) tm.getSnippetDuration.invoke(track)).longValue();
                        fullMs = ((Long) tm.getFullDuration.invoke(track)).longValue();
                    }
                } catch (Exception ignored) {
                }
            }

            RegionHintText.Reason reason = reasonFor(availability, requiredPlan, unavailable,
                    blocked, snipped, subMid, subHigh, monetization, policy);
            if (reason != null && urn != null && LOGGED_TRACKS.add(urn)) {
                final String logLine = "RegionHint: " + urn + " \"" + title + "\" reason=" + reason
                        + " avail=" + availability + " plan=" + requiredPlan
                        + " blocked=" + blocked + " snipped=" + snipped
                        + " subMid=" + subMid + " subHigh=" + subHigh
                        + " monetization=" + monetization + " policy=" + policy
                        + " snipMs=" + snippetMs + " fullMs=" + fullMs;
                Logger.printInfo(() -> logLine);
            }
            return reason;
        } catch (Exception ex) {
            return null;
        }
    }

    static RegionHintText.Reason reasonFor(String availability, String requiredPlan, boolean unavailable) {
        return reasonFor(availability, requiredPlan, unavailable, false, false, false, false, null, null);
    }

    static RegionHintText.Reason reasonFor(String availability, String requiredPlan, boolean unavailable,
                                           boolean blocked, boolean snipped, boolean subMid, boolean subHigh,
                                           String monetization, String policy) {
        String upper = availability == null ? "" : availability.toUpperCase(Locale.ROOT);
        String mon = monetization == null ? "" : monetization.toUpperCase(Locale.ROOT);
        String pol = policy == null ? "" : policy.toUpperCase(Locale.ROOT);
        String plan = requiredPlan == null ? "" : requiredPlan.toUpperCase(Locale.ROOT);

        if (blocked || upper.equals("BLOCKED") || pol.contains("BLOCK")) {
            return RegionHintText.Reason.REGION_BLOCKED;
        }
        if (upper.equals("UPSELLABLE") || !plan.isEmpty() || subHigh || subMid
                || mon.contains("SUB") || mon.contains("GO_PLUS")) {
            if (plan.equals("GO") || (subMid && !subHigh)) {
                return RegionHintText.Reason.SUBSCRIPTION_GO;
            }
            return RegionHintText.Reason.SUBSCRIPTION_GO_PLUS;
        }
        if (upper.equals("NOT_FOR_SALE") || (unavailable && snipped)) {
            return RegionHintText.Reason.REGION_BLOCKED;
        }
        return unavailable ? RegionHintText.Reason.UNKNOWN : null;
    }

    static RegionHintText.Reason reasonForFlags(boolean blocked, boolean snipped, boolean subMid, boolean subHigh,
                                                String requiredPlan) {
        if (blocked) return RegionHintText.Reason.REGION_BLOCKED;
        String plan = requiredPlan == null ? "" : requiredPlan.toUpperCase(Locale.ROOT);
        if (!plan.isEmpty() || subHigh || subMid) {
            if (plan.equals("GO") || (subMid && !subHigh)) {
                return RegionHintText.Reason.SUBSCRIPTION_GO;
            }
            return RegionHintText.Reason.SUBSCRIPTION_GO_PLUS;
        }
        if (snipped) return RegionHintText.Reason.REGION_BLOCKED;
        return null;
    }

    /**
     * Injection point. Called at the end of {@code TrackSuggestionItemRenderer$ViewHolder.bindItem} so search
     * autocomplete rows show the restriction reason and "?" hint too (SoundCloud always passes null MetaLabel there).
     */
    public static void bindSuggestion(View cellView, Object suggestionItem) {
        if (cellView == null || suggestionItem == null) return;
        try {
            SuggestionMethods sm = suggestionMethods;
            if (sm == null || sm.itemType != suggestionItem.getClass()) {
                sm = new SuggestionMethods(suggestionItem, cellView);
                suggestionMethods = sm;
            }
            if (sm.cellBindingField == null || sm.bindingMetaLabelField == null) return;
            Object binding = sm.cellBindingField.get(cellView);
            if (binding == null) return;
            View metaLabel = (View) sm.bindingMetaLabelField.get(binding);
            if (metaLabel == null) return;

            if (!isEnabled() || sm.policyField == null) {
                metaLabel.setVisibility(View.GONE);
                return;
            }
            Object policy = sm.policyField.get(suggestionItem);
            if (policy == null) {
                metaLabel.setVisibility(View.GONE);
                return;
            }
            boolean blocked = Boolean.TRUE.equals(sm.getBlocked.invoke(policy));
            boolean snipped = Boolean.TRUE.equals(sm.getSnipped.invoke(policy));
            boolean subMid = Boolean.TRUE.equals(sm.getSubMidTier.invoke(policy));
            boolean subHigh = Boolean.TRUE.equals(sm.getSubHighTier.invoke(policy));
            Object planObj = sm.getRequiredPlan.invoke(policy);
            String requiredPlan = planObj == null ? null : String.valueOf(planObj);

            RegionHintText.Reason reason = reasonForFlags(blocked, snipped, subMid, subHigh, requiredPlan);
            if (reason == null) {
                metaLabel.setVisibility(View.GONE);
                return;
            }
            String text = RegionHintText.inlineLabel(reason, Lang.russian());
            if (text == null || text.isEmpty()) {
                metaLabel.setVisibility(View.GONE);
                return;
            }
            int icon = reason == RegionHintText.Reason.REGION_BLOCKED ? lockIcon() : 0;
            Object label = icon != 0
                    ? sm.iconWithTextCtor.newInstance(text, icon)
                    : sm.secondaryTextCtor.newInstance(text, null);
            List<Object> labels = Collections.singletonList(label);
            synchronized (MAP_LOCK) {
                expunge(LABELS_QUEUE, LABELS_REASONS);
                LABELS_REASONS.put(new IdentityWeakKey(labels, LABELS_QUEUE), reason);
            }
            metaLabel.setVisibility(View.VISIBLE);
            sm.setMetaLabels.invoke(metaLabel, labels);
        } catch (Exception ex) {
            Logger.printException(() -> "bindSuggestion failure", ex);
        }
    }

    /** True for Go/Go+ (UPSELLABLE), geo-blocked (BLOCKED), or unavailable (NOT_FOR_SALE) tracks. */
    static boolean needsHintForAccess(Object trackAccess) {
        return reasonOf(null, trackAccess) != null;
    }

    static boolean isRestrictedAvailability(String name) {
        return reasonFor(name, null, false) != null;
    }

    /**
     * Injection point. Called with the label types of a line, before the line is built.
     */
    public static void noteLabels(List<?> labels) {
        RegionHintText.Reason reason = null;
        try {
            if (isEnabled()) {
                if (GeoLabel.contains(labels, lockIcon())) reason = RegionHintText.Reason.REGION_BLOCKED;
                else reason = reasonOfLabels(labels);
            }
        } catch (Exception ex) {
            Logger.printException(() -> "noteLabels failure", ex);
        }
        LINE_REASON.set(reason);
    }

    private static RegionHintText.Reason takeLineReason() {
        RegionHintText.Reason reason = LINE_REASON.get();
        LINE_REASON.set(null);
        return isEnabled() ? reason : null;
    }

    /**
     * Injection point. Called with the pieces of a Compose label line, right before it is laid out.
     *
     * @return The pieces, with the badge at the end if the line holds the label.
     */
    public static List<Object> appendBadge(List<Object> pieces) {
        try {
            RegionHintText.Reason reason = takeLineReason();
            if (pieces.isEmpty() || reason == null) return pieces;
            List<Object> withBadge = new ArrayList<>(pieces);
            withBadge.add(ComposeBadge.of(reason));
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
            RegionHintText.Reason reason = takeLineReason();
            if (views.isEmpty() || reason == null) return views;
            View badge = new RegionHintBadge(views.get(0).getContext(), reason);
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
            if (isEnabled()) ComposeBadge.of(RegionHintText.Reason.REGION_BLOCKED).invoke(Modifier.Companion, composer, 0);
        } catch (Exception ex) {
            Logger.printException(() -> "bannerBadge failure", ex);
        }
    }
}
