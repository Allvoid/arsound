package app.revanced.extension.soundcloud.local;

import android.content.Context;
import android.graphics.Canvas;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewParent;

import androidx.compose.foundation.layout.SpacerKt;
import androidx.compose.runtime.Composer;
import androidx.compose.ui.Modifier;
import androidx.compose.ui.draw.DrawModifierKt;
import androidx.compose.ui.graphics.AndroidCanvas_androidKt;
import androidx.compose.ui.graphics.drawscope.ContentDrawScope;
import androidx.compose.ui.graphics.drawscope.DrawContext;
import androidx.compose.ui.platform.AndroidCompositionLocals_androidKt;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.shared.ComposeFollow;
import app.revanced.extension.soundcloud.shared.KotlinUnit;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function3;

/**
 * Multi-select for all Jetpack Compose track lists ({@code UserTopTracksFragment} "Top tracks",
 * {@code ComposeTrackLikesFragment} "Your likes", {@code ProfileScreenKt}, {@code DownloadsV2}, etc.).
 * <p>
 * Tracks are linked to their {@code MetaLabel.ViewState} in {@link QualityMarks#withMark}, and
 * {@code CellSmallTrackKt}'s clickable modifier is upgraded to {@code combinedClickable}:
 * long-pressing enters multi-select mode without triggering the track's click/playback,
 * draws the themed checkbox over the row's right edge, and reuses
 * {@link PlaylistMultiSelect} for the floating bottom pill and actions (Like all, Add all to
 * playlist, Download selected, Select all).
 */
@SuppressWarnings("unused")
public final class ComposeMultiSelect {
    /**
     * Identity-keyed weak map {@code MetaLabel.ViewState -> TrackUrn}.
     * Uses object identity ({@code ==} and {@link System#identityHashCode}) rather than {@code equals/hashCode}
     * so mutating {@code MetaLabel.ViewState.type} in {@link QualityMarks#withMark} never breaks lookup and two
     * distinct tracks with identical metadata text never collide.
     */
    private static final Map<IdentityWeakKey, Object> META_TO_URN = new LinkedHashMap<>();
    private static final java.lang.ref.ReferenceQueue<Object> REF_QUEUE = new java.lang.ref.ReferenceQueue<>();

    private static final class IdentityWeakKey extends WeakReference<Object> {
        private final int identityHash;

        IdentityWeakKey(Object referent, java.lang.ref.ReferenceQueue<Object> queue) {
            super(referent, queue);
            this.identityHash = System.identityHashCode(referent);
        }

        @Override
        public int hashCode() {
            return identityHash;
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

    private static void expungeStaleKeys() {
        java.lang.ref.Reference<?> ref;
        while ((ref = REF_QUEUE.poll()) != null) {
            META_TO_URN.remove(ref);
        }
    }

    /** Selection / mode change tick read during Compose composition to trigger recomposition. */
    private static final ComposeFollow STATE_TICK = new ComposeFollow();
    private static PlaylistMultiSelect activeHost;
    private static View activeView;
    /** Tracks encountered in this list during selection, including those scrolled off screen. */
    private static final Map<String, Object> SEEN_URNS = new LinkedHashMap<>();

    private static volatile Method clickableDefaultMethod;
    private static volatile Method combinedClickableMethod;
    private static volatile Method drawSizeMethod;
    private static Modifier selectionSpacer;

    private ComposeMultiSelect() {
    }

    /** Called from {@link QualityMarks#withMark} whenever a track's MetaLabel.ViewState is built. */
    static void rememberTrack(Object metaLabel, Object urn) {
        if (metaLabel == null || urn == null) return;
        if (PlaylistMultiSelect.extractTrackUrn(urn) != null) {
            synchronized (META_TO_URN) {
                expungeStaleKeys();
                META_TO_URN.put(new IdentityWeakKey(metaLabel, REF_QUEUE), urn);
            }
        }
    }

    private static Object lookupTrack(Object metaLabel) {
        if (metaLabel == null) return null;
        synchronized (META_TO_URN) {
            expungeStaleKeys();
            return META_TO_URN.get(new IdentityWeakKey(metaLabel, null));
        }
    }

    /**
     * Injection point replacing {@code ClickableKt.clickable-oSLSa3U$default} inside {@code CellSmallTrackKt}.
     */
    public static Modifier rowModifier(Modifier modifier, boolean enabled, Function0<Unit> onClick,
                                       Object metaLabel, Object composerObj) {
        try {
            Object urn = lookupTrack(metaLabel);
            Composer composer = composerObj instanceof Composer ? (Composer) composerObj : null;
            View hostView = composer == null ? null
                    : (View) composer.E(AndroidCompositionLocals_androidKt.getLocalView());

            // Rows inside a RecyclerView already handled by DragReorder / UniversalMultiSelect keep normal clickable.
            if (hostView == null || isInsideHandledRecycler(hostView)) {
                return defaultClickable(modifier, enabled, onClick);
            }

            STATE_TICK.follow();
            if (urn == null) {
                return defaultClickable(modifier, enabled,
                        activeView == hostView ? () -> KotlinUnit.INSTANCE : onClick);
            }

            String urnKey = String.valueOf(urn);
            boolean isActiveForThisHost = activeView == hostView;
            if (isActiveForThisHost) {
                SEEN_URNS.put(urnKey, urn);
            }

            Function0<Unit> onLongClick = () -> {
                onRowLongPressed(hostView, urn);
                return KotlinUnit.INSTANCE;
            };
            Function0<Unit> wrappedClick = () -> {
                if (activeHost != null && activeView == hostView) {
                    activeHost.toggleUrn(urn);
                } else if (onClick != null) {
                    // The host callback is foreign bytecode. Invoking it for its side effect avoids a Unit cast.
                    onClick.invoke();
                }
                return KotlinUnit.INSTANCE;
            };

            Modifier result = combinedClickable(modifier, enabled, onLongClick, wrappedClick);

            if (isActiveForThisHost) {
                boolean selected = activeHost != null && activeHost.isSelected(urnKey);
                Context context = hostView.getContext();
                result = DrawModifierKt.drawWithContent(result, drawScopeObj -> {
                    ContentDrawScope drawScope = (ContentDrawScope) drawScopeObj;
                    drawScope.drawContent();
                    try {
                        long size = getDrawSize(drawScope);
                        int w = Math.round(Float.intBitsToFloat((int) (size >> 32)));
                        int h = Math.round(Float.intBitsToFloat((int) (size & 0xffffffffL)));
                        Canvas nativeCanvas = AndroidCanvas_androidKt.getNativeCanvas(
                                drawScope.getDrawContext().getCanvas());
                        PlaylistMultiSelect.drawBadgeOnCanvas(nativeCanvas, context, w, h, selected);
                    } catch (Throwable ignored) {
                    }
                    return KotlinUnit.INSTANCE;
                });
            }
            return result;
        } catch (Throwable ex) {
            Logger.printException(() -> "ComposeMultiSelect rowModifier failed", ex);
            return defaultClickable(modifier, enabled, onClick);
        }
    }

    /** Replaces the trailing actions with space for the checkbox while this Compose list is selecting. */
    public static void rowEnd(Function3<Object, Object, Object, ?> endContent, Object scope,
                              Composer composer, Object changed) {
        STATE_TICK.follow();
        View host = (View) composer.E(AndroidCompositionLocals_androidKt.getLocalView());
        boolean selecting = host != null && activeView == host;
        composer.r(selecting ? 0x4ca42cb0 : 0x4ca42cb1);
        if (selecting) {
            SpacerKt.Spacer(selectionSpacer(), composer, 0);
        } else {
            endContent.invoke(scope, composer, changed);
        }
        composer.o();
    }

    private static Modifier selectionSpacer() {
        if (selectionSpacer == null) {
            try {
                Method width = Class.forName("androidx.compose.foundation.layout.SizeKt")
                        .getMethod("width-3ABfNKs", Modifier.class, float.class);
                selectionSpacer = (Modifier) width.invoke(null, Modifier.Companion, 48f);
            } catch (ReflectiveOperationException ex) {
                Logger.printException(() -> "Could not reserve space for track selection", ex);
                selectionSpacer = Modifier.Companion;
            }
        }
        return selectionSpacer;
    }

    private static void onRowLongPressed(View hostView, Object urn) {
        if (!hostView.isShown() || isInsideHandledRecycler(hostView)) return;
        if (activeView != hostView) {
            exitActiveMode();
            activeView = hostView;
            SEEN_URNS.clear();
            SEEN_URNS.put(String.valueOf(urn), urn);
            SelectionController controller = new SelectionController() {
                @Override
                public void exitMode() {
                    exitActiveMode();
                }

                @Override
                public Object itemForView(View child) {
                    return null;
                }

                @Override
                public List<Object> selectableItems() {
                    return new ArrayList<>(SEEN_URNS.values());
                }

                @Override
                public void onSelectionChanged() {
                    STATE_TICK.changed();
                }
            };
            PlaylistMultiSelect host = new PlaylistMultiSelect(hostView, null, controller);
            activeHost = host;
            host.onModeStarted(hostView, urn);
            hostView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        } else if (activeHost != null) {
            activeHost.toggleUrn(urn);
            hostView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        }
    }

    private static void exitActiveMode() {
        PlaylistMultiSelect host = activeHost;
        activeHost = null;
        activeView = null;
        SEEN_URNS.clear();
        if (host != null) {
            host.onModeStopped();
            STATE_TICK.changed();
        }
    }

    private static boolean isInsideHandledRecycler(View view) {
        ViewParent parent = view.getParent();
        while (parent instanceof View) {
            View v = (View) parent;
            if (v.getTag(DragReorder.TAG_MULTISELECT_INSTALLED) != null) return true;
            parent = v.getParent();
        }
        return false;
    }

    private static Modifier defaultClickable(Modifier modifier, boolean enabled, Function0<Unit> onClick) {
        try {
            Method m = clickableDefaultMethod;
            if (m == null) {
                Class<?> clickableKt = Class.forName("androidx.compose.foundation.ClickableKt", false,
                        modifier.getClass().getClassLoader());
                for (Method cand : clickableKt.getMethods()) {
                    if (cand.getName().equals("clickable-oSLSa3U$default") && cand.getParameterTypes().length == 8) {
                        m = cand;
                        break;
                    }
                }
                clickableDefaultMethod = m;
            }
            if (m != null) {
                return (Modifier) m.invoke(null, modifier, enabled, null, null, null, onClick, 14, null);
            }
        } catch (Throwable ex) {
            Logger.printException(() -> "ComposeMultiSelect defaultClickable failed", ex);
        }
        return modifier;
    }

    private static Modifier combinedClickable(Modifier modifier, boolean enabled,
                                              Function0<Unit> onLongClick, Function0<Unit> onClick) throws Exception {
        Method m = combinedClickableMethod;
        if (m == null) {
            Class<?> clickableKt = Class.forName("androidx.compose.foundation.ClickableKt", false,
                    modifier.getClass().getClassLoader());
            for (Method cand : clickableKt.getMethods()) {
                if (cand.getName().equals("combinedClickable-hoGz1lA") && cand.getParameterTypes().length == 10) {
                    m = cand;
                    break;
                }
            }
            combinedClickableMethod = m;
        }
        if (m == null) return defaultClickable(modifier, enabled, onClick);
        return (Modifier) m.invoke(null, modifier, enabled, null, null, null, onLongClick, null, true, null, onClick);
    }

    private static long getDrawSize(ContentDrawScope scope) throws Exception {
        Method size = drawSizeMethod;
        if (size == null) {
            size = DrawContext.class.getMethod("getSize-NH-jbRc");
            drawSizeMethod = size;
        }
        return (Long) size.invoke(scope.getDrawContext());
    }
}
