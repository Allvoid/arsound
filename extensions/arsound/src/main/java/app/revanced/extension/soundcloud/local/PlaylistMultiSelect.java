package app.revanced.extension.soundcloud.local;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.download.DownloadPlaylistPatch;
import app.revanced.extension.soundcloud.download.DownloadTrackPatch;
import app.revanced.extension.soundcloud.shared.AboveBottomBar;
import app.revanced.extension.soundcloud.shared.ArsoundDialog;
import app.revanced.extension.soundcloud.shared.Colors;
import app.revanced.extension.soundcloud.shared.Dimens;
import app.revanced.extension.soundcloud.shared.Rx;
import app.revanced.extension.soundcloud.shared.Toasts;
import app.revanced.extension.soundcloud.theme.ArsoundTheme;

/**
 * Multi-select mode on playlist track lists, layered onto {@link DragReorder}:
 * long-pressing a track enters selection + reorder mode, draws a minimalist themed checkbox over each row's overflow
 * slot, and shows a floating bottom pill above the mini-player / navigation bar to like all selected tracks or add
 * them all to a playlist in one tap.
 */
final class PlaylistMultiSelect implements DragReorder.ModeHost {
    private static final String API = "https://api-v2.soundcloud.com/";
    private static final int TAG_CHECK = 0x7f_ad_50_11;
    private static final int TAG_OVERFLOW = 0x7f_ad_50_12;
    private static final String[] OVERFLOW_IDS = {"overflow_button", "btn_overflow", "more_button"};
    private static final long PLAYLIST_CACHE_MS = 5 * 60_000L;

    private static PlaylistMultiSelect currentSelection;
    private static final View.OnAttachStateChangeListener ROW_LIFECYCLE = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View row) {}
        @Override public void onViewDetachedFromWindow(View row) {
            restoreRow(row);
        }
    };

    private static volatile List<PlaylistChoice> cachedPlaylists;
    private static volatile long cachedPlaylistsAt;
    private static volatile boolean loadingPlaylists;
    private static final Map<String, Bitmap> COVER_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
                    return size() > 48;
                }
            });

    private final View root;
    private final ViewGroup recycler;
    private final SelectionController reorder;
    private final View listView;
    private final ViewTreeObserver.OnPreDrawListener visibilityListener;
    private final View.OnAttachStateChangeListener listLifecycle = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View view) {}
        @Override public void onViewDetachedFromWindow(View view) {
            reorder.exitMode();
        }
    };
    private final Map<String, Object> selectedUrns = new LinkedHashMap<>();

    private boolean active;
    private ViewGroup floatingParent;
    private FrameLayout barHolder;
    private LinearLayout actionBar;
    private TextView countLabel;
    private Activity backActivity;
    private Object backInvokedCallback;

    PlaylistMultiSelect(View root, ViewGroup recycler, SelectionController reorder) {
        this.root = root;
        this.recycler = recycler;
        this.reorder = reorder;
        listView = recycler == null ? root : recycler;
        visibilityListener = () -> {
            if (!listView.isShown()) reorder.exitMode();
            return true;
        };
    }

    @Override
    public void onModeStarted(View initialChild, Object initialItem) {
        if (currentSelection != null && currentSelection != this) currentSelection.reorder.exitMode();
        currentSelection = this;
        active = true;
        listView.addOnAttachStateChangeListener(listLifecycle);
        listView.getViewTreeObserver().addOnPreDrawListener(visibilityListener);
        selectedUrns.clear();
        Object urn = trackUrn(initialItem);
        if (urn != null) selectedUrns.put(String.valueOf(urn), urn);
        showActionBar();
        if (recycler != null) {
            syncVisibleRows();
            recycler.post(() -> {
                if (active) syncVisibleRows();
            });
        }
        updateCount();
        preloadPlaylists();
    }

    @Override
    public void onModeStopped() {
        active = false;
        if (currentSelection == this) currentSelection = null;
        listView.removeOnAttachStateChangeListener(listLifecycle);
        ViewTreeObserver observer = listView.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(visibilityListener);
        selectedUrns.clear();
        hideActionBar();
        if (recycler != null) restoreVisibleRows();
    }

    @Override
    public void onLayoutUpdated() {
        if (active && recycler != null) syncVisibleRows();
    }

    boolean isSelected(String urnKey) {
        return urnKey != null && selectedUrns.containsKey(urnKey);
    }

    void toggleUrn(Object urn) {
        if (!active || urn == null) return;
        String key = String.valueOf(urn);
        if (selectedUrns.remove(key) == null) selectedUrns.put(key, urn);
        updateCount();
    }

    static void drawBadgeOnCanvas(Canvas canvas, Context context, int width, int height, boolean checked) {
        if (width <= 0 || height <= 0) return;
        CheckBadgeDrawable badge = new CheckBadgeDrawable(
                context,
                accentColor(context),
                surfaceColor(context),
                outlineColor(context),
                true
        );
        int size = Dimens.dp(context, 22);
        int cx = width - Dimens.dp(context, 24);
        int cy = height / 2;
        int half = size / 2;
        badge.setBounds(cx - half, cy - half, cx - half + size, cy - half + size);
        badge.setChecked(checked);
        badge.draw(canvas);
    }

    @Override
    public boolean onRowTapped(View child, Object item) {
        if (!active) return false;
        Object urn = trackUrn(item);
        if (urn == null) return false;
        String key = String.valueOf(urn);
        if (selectedUrns.remove(key) == null) selectedUrns.put(key, urn);
        syncVisibleRows();
        updateCount();
        return true;
    }

    private static String urnOf(Object item) {
        Object urn = trackUrn(item);
        return urn == null ? null : String.valueOf(urn);
    }

    private static Object trackUrn(Object item) {
        return extractTrackUrn(item);
    }

    /**
     * Extracts a SoundCloud track URN ({@code soundcloud:tracks:...}) or local track URN from any adapter item
     * (playlist track, artist profile track, search result, feed item, history item, etc.). Returns null for
     * non-track rows (headers, playlists, users, ads).
     */
    static Object extractTrackUrn(Object item) {
        if (item == null) return null;
        Object direct = directTrackUrn(item);
        if (direct != null) return direct;
        // One level deep: wrappers like TrackLikesSearchItem, StreamItem, SectionTrackItem hold a TrackItem/TrackUrn field.
        Class<?> cls = item.getClass();
        while (cls != null && cls != Object.class) {
            for (java.lang.reflect.Field f : cls.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                Class<?> ft = f.getType();
                if (ft.isPrimitive() || ft == String.class || ft == Boolean.class || Number.class.isAssignableFrom(ft)) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object val = f.get(item);
                    if (val == null || val == item) continue;
                    if (isTrackUrnObject(val)) return val;
                    String fn = ft.getName();
                    if (fn.startsWith("com.soundcloud.")) {
                        Object nested = directTrackUrn(val);
                        if (nested != null) return nested;
                    }
                } catch (Exception ignored) {
                }
            }
            cls = cls.getSuperclass();
        }
        return null;
    }

    private static Object directTrackUrn(Object item) {
        if (isTrackUrnObject(item)) return item;
        try {
            Object urn = Urns.of(item);
            if (isTrackUrnObject(urn)) return urn;
        } catch (Exception ignored) {
        }
        return null;
    }

    private static boolean isTrackUrnObject(Object urn) {
        if (urn == null) return false;
        if (Urns.isLocalFile(urn)) return true;
        String text = String.valueOf(urn);
        return text.startsWith("soundcloud:tracks:");
    }

    // region Row checkboxes

    private void syncVisibleRows() {
        for (int i = 0; i < recycler.getChildCount(); i++) {
            View row = recycler.getChildAt(i);
            Object item = reorder.itemForView(row);
            String urn = urnOf(item);
            if (urn == null) {
                restoreRow(row);
                continue;
            }
            attachCheckToRow(row, selectedUrns.containsKey(urn));
        }
    }

    private void restoreVisibleRows() {
        for (int i = 0; i < recycler.getChildCount(); i++) {
            restoreRow(recycler.getChildAt(i));
        }
    }

    private void attachCheckToRow(View row, boolean checked) {
        View overflow = row instanceof ViewGroup ? findOverflowButton((ViewGroup) row) : null;
        if (overflow != null) {
            if (overflow.getVisibility() == View.VISIBLE) {
                row.setTag(TAG_OVERFLOW, overflow);
                overflow.setVisibility(View.INVISIBLE);
            }
        }
        // Use ViewOverlay + Drawable instead of addView(): SoundCloud's track rows are ComposeViews,
        // which throw UnsupportedOperationException on addView().
        Object existing = row.getTag(TAG_CHECK);
        CheckBadgeDrawable badge;
        if (existing instanceof CheckBadgeDrawable) {
            badge = (CheckBadgeDrawable) existing;
        } else {
            Context context = row.getContext();
            badge = new CheckBadgeDrawable(
                    context,
                    accentColor(context),
                    surfaceColor(context),
                    outlineColor(context),
                    overflow == null
            );
            row.getOverlay().add(badge);
            row.setTag(TAG_CHECK, badge);
            row.addOnAttachStateChangeListener(ROW_LIFECYCLE);
        }
        positionBadge(badge, row, overflow);
        badge.setChecked(checked);
        row.invalidate();
        recycler.invalidate();
    }

    private static void positionBadge(CheckBadgeDrawable badge, View row, View overflow) {
        if (row.getWidth() <= 0 || row.getHeight() <= 0) return;
        int size = Dimens.dp(row.getContext(), 22);
        int cx;
        int cy;
        if (overflow != null && overflow.getWidth() > 0 && overflow.getHeight() > 0) {
            float ox = overflow.getX();
            float oy = overflow.getY();
            View p = overflow.getParent() instanceof View ? (View) overflow.getParent() : null;
            while (p != null && p != row) {
                ox += p.getX();
                oy += p.getY();
                p = p.getParent() instanceof View ? (View) p.getParent() : null;
            }
            cx = Math.round(ox + overflow.getWidth() * 0.5f);
            cy = Math.round(oy + overflow.getHeight() * 0.5f);
        } else {
            cx = row.getWidth() - Dimens.dp(row.getContext(), 24);
            cy = row.getHeight() / 2;
        }
        int half = size / 2;
        badge.setBounds(cx - half, cy - half, cx - half + size, cy - half + size);
    }

    private static void restoreRow(View row) {
        row.removeOnAttachStateChangeListener(ROW_LIFECYCLE);
        Object existing = row.getTag(TAG_CHECK);
        if (existing instanceof Drawable) {
            row.getOverlay().remove((Drawable) existing);
            row.setTag(TAG_CHECK, null);
            row.invalidate();
        }
        Object overflow = row.getTag(TAG_OVERFLOW);
        if (overflow instanceof View) {
            ((View) overflow).setVisibility(View.VISIBLE);
            row.setTag(TAG_OVERFLOW, null);
        }
    }

    private static View findOverflowButton(ViewGroup row) {
        Context context = row.getContext();
        for (String name : OVERFLOW_IDS) {
            int id = context.getResources().getIdentifier(name, "id", context.getPackageName());
            if (id != 0) {
                View found = row.findViewById(id);
                if (found != null) return found;
            }
        }
        // Fallback: the rightmost clickable ImageButton / ImageView inside the row.
        View rightmost = null;
        float maxRight = -1f;
        List<View> queue = new ArrayList<>();
        queue.add(row);
        for (int i = 0; i < queue.size(); i++) {
            View current = queue.get(i);
            if (current != row && (current instanceof ImageButton || (current instanceof ImageView && current.isClickable()))) {
                float right = current.getX() + current.getWidth();
                if (right > maxRight && current.getWidth() > 0 && current.getWidth() <= Dimens.dp(context, 72)) {
                    maxRight = right;
                    rightmost = current;
                }
            }
            if (current instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) current;
                for (int c = 0; c < g.getChildCount(); c++) queue.add(g.getChildAt(c));
            }
        }
        return rightmost;
    }

    // endregion

    // region Floating bottom pill (above mini-player / bottom navigation bar, never overlaps top search)

    private void showActionBar() {
        if (actionBar != null) {
            actionBar.setVisibility(View.VISIBLE);
            return;
        }
        ViewGroup content = findOverlayHost(root);
        if (content == null) return;
        floatingParent = content;
        Context context = content.getContext();
        int accent = accentColor(context);
        int primary = ArsoundTheme.palette(context, "primary");
        int dialogBg = ArsoundTheme.palette(context, "dialog");

        LinearLayout bar = new LinearLayout(context);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        int hPad = Dimens.dp(context, 10);
        int vPad = Dimens.dp(context, 5);
        bar.setPadding(hPad, vPad, hPad, vPad);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Dimens.dp(context, 100));
        bg.setColor((dialogBg & 0x00ffffff) | 0xf2000000);
        bg.setStroke(Math.max(1, Dimens.dp(context, 1)), (accent & 0x00ffffff) | 0x66000000);
        bar.setBackground(bg);
        bar.setElevation(Dimens.dp(context, 6));

        TextView close = pillIconButton(context, "✕", 14, primary, accent, reorder::exitMode);
        bar.addView(close);

        countLabel = new TextView(context);
        countLabel.setTextColor(primary);
        countLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        countLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        countLabel.setPadding(Dimens.dp(context, 8), 0, Dimens.dp(context, 8), 0);
        bar.addView(countLabel);

        TextView more = pillIconButton(context, "⋮", 19, primary, accent, this::openActionsMenu);
        bar.addView(more);

        FrameLayout holder = new FrameLayout(context);
        holder.setClipChildren(false);
        holder.setClipToPadding(false);
        int shadow = Dimens.dp(context, 8);
        holder.setPadding(shadow, shadow, shadow, shadow);
        holder.addView(bar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(holder, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

        AboveBottomBar.attach(context, content, holder, bar);
        bar.setAlpha(0f);
        bar.setTranslationY(Dimens.dp(context, 12));
        bar.animate().alpha(1f).translationY(0f).setDuration(160).start();

        holder.setFocusable(true);
        holder.setFocusableInTouchMode(true);
        holder.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_BACK && active) {
                if (event.getAction() == KeyEvent.ACTION_UP) reorder.exitMode();
                return true;
            }
            return false;
        });
        holder.requestFocus();
        registerBackHandler(context);

        barHolder = holder;
        actionBar = bar;
    }

    private void hideActionBar() {
        unregisterBackHandler();
        FrameLayout holder = barHolder;
        LinearLayout bar = actionBar;
        ViewGroup parent = floatingParent;
        barHolder = null;
        actionBar = null;
        countLabel = null;
        floatingParent = null;
        if (holder != null && parent != null) {
            holder.setOnKeyListener(null);
            holder.clearFocus();
            if (bar != null) {
                for (int i = 0; i < bar.getChildCount(); i++) bar.getChildAt(i).setEnabled(false);
                bar.animate()
                        .alpha(0f)
                        .translationY(Dimens.dp(holder.getContext(), 12))
                        .setDuration(150)
                        .withEndAction(() -> parent.removeView(holder))
                        .start();
            } else {
                parent.removeView(holder);
            }
        }
    }

    private void registerBackHandler(Context context) {
        if (Build.VERSION.SDK_INT < 33) return;
        Activity activity = findActivity(context);
        if (activity == null) return;
        try {
            OnBackInvokedCallback cb = reorder::exitMode;
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_OVERLAY, cb);
            backActivity = activity;
            backInvokedCallback = cb;
        } catch (Exception ignored) {
        }
    }

    private void unregisterBackHandler() {
        if (Build.VERSION.SDK_INT >= 33 && backActivity != null && backInvokedCallback instanceof OnBackInvokedCallback) {
            try {
                backActivity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                        (OnBackInvokedCallback) backInvokedCallback);
            } catch (Exception ignored) {
            }
        }
        backActivity = null;
        backInvokedCallback = null;
    }

    private static Activity findActivity(Context context) {
        Context current = context;
        while (current instanceof ContextWrapper) {
            if (current instanceof Activity) return (Activity) current;
            current = ((ContextWrapper) current).getBaseContext();
        }
        return null;
    }

    private void updateCount() {
        if (countLabel != null) {
            countLabel.setText(String.valueOf(selectedUrns.size()));
        }
        reorder.onSelectionChanged();
    }

    private static TextView pillIconButton(Context context, String glyph, float sp, int ink, int accent, Runnable action) {
        TextView btn = new TextView(context);
        btn.setText(glyph);
        btn.setTextColor(ink);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btn.setGravity(Gravity.CENTER);
        int size = Dimens.dp(context, 34);
        btn.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(0x00000000);
        btn.setBackground(new RippleDrawable(ColorStateList.valueOf(Colors.withAlpha(accent, 0x44)), shape, null));
        btn.setOnClickListener(v -> action.run());
        return btn;
    }

    private static ViewGroup findOverlayHost(View view) {
        View current = view;
        FrameLayout best = null;
        while (current != null) {
            if (current instanceof FrameLayout && current.getId() == android.R.id.content) {
                return (FrameLayout) current;
            }
            if (current instanceof FrameLayout && !current.getClass().getName().contains("ComposeView")) {
                best = (FrameLayout) current;
            }
            current = current.getParent() instanceof View ? (View) current.getParent() : null;
        }
        return best;
    }

    // endregion

    // region Actions menu (Like all / Add all to playlist)

    private void openActionsMenu() {
        Context context = root.getContext();
        int count = selectedUrns.size();
        boolean offerUnlike = shouldOfferUnlike();
        CharSequence[] items = {
                offerUnlike
                        ? text("Убрать лайки (" + count + ")", "Remove likes (" + count + ")")
                        : text("Лайкнуть все (" + count + ")", "Like all (" + count + ")"),
                text("Добавить все в плейлист (" + count + ")", "Add all to playlist (" + count + ")"),
                text("Скачать выбранные (" + count + ")", "Download selected (" + count + ")"),
                recycler == null ? text("Выбрать просмотренные треки", "Select viewed tracks")
                        : text("Выбрать все треки", "Select all tracks"),
                text("Выйти из выбора", "Exit selection"),
        };
        new ArsoundDialog(context)
                .setTitle(text("Выбрано треков: " + count, "Selected tracks: " + count))
                .setItems(items, (dialog, which) -> {
                    if (which == 0) {
                        if (offerUnlike) unlikeAllSelected(context);
                        else likeAllSelected(context);
                    } else if (which == 1) pickPlaylistAndAdd(context);
                    else if (which == 2) downloadAllSelected(context);
                    else if (which == 3) selectAllTracks();
                    else if (which == 4) reorder.exitMode();
                })
                .show();
    }

    private boolean shouldOfferUnlike() {
        if (selectedUrns.isEmpty()) return false;
        List<String> remote = new ArrayList<>();
        for (Map.Entry<String, Object> entry : selectedUrns.entrySet()) {
            if (Urns.isLocalFile(entry.getValue())) {
                try {
                    java.io.File file = Urns.fileOf(entry.getValue());
                    if (file == null || !ImportedLikes.isLiked(file)) return false;
                } catch (Exception ex) {
                    return false;
                }
            } else if (entry.getKey().startsWith("soundcloud:tracks:")) {
                remote.add(entry.getKey());
            } else {
                return false;
            }
        }
        if (remote.isEmpty()) return true;
        try {
            Set<String> liked = SoundCloudLikes.alreadyLiked(remote);
            if (liked != null) return liked.size() == remote.size();
        } catch (Exception ex) {
            Logger.printInfo(() -> "Could not check liked status for selection: " + ex);
        }
        return isLikesScreen();
    }

    private boolean isLikesScreen() {
        try {
            Class<?> fmClass = Class.forName("androidx.fragment.app.FragmentManager", false,
                    root.getClass().getClassLoader());
            java.lang.reflect.Method find = fmClass.getMethod("findFragment", View.class);
            Object fragment = find.invoke(null, root);
            return fragment != null && fragment.getClass().getName().contains("TrackLikes");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void unlikeAllSelected(Context context) {
        if (selectedUrns.isEmpty()) {
            Toasts.showLong(context, text("Сначала выберите треки", "Select tracks first"));
            return;
        }
        Map<String, Object> urns = new LinkedHashMap<>(selectedUrns);
        if (urns.size() > 5) {
            int count = urns.size();
            new ArsoundDialog(context)
                    .setTitle(text("Убрать лайки у " + count + " треков?", "Remove likes from " + count + " tracks?"))
                    .setMessage(text("Выбранные треки будут удалены из «Ваших лайков».",
                            "The selected tracks will be removed from \"Your likes\"."))
                    .setPositiveButton(text("Убрать", "Remove"), (d, w) -> startUnlikeSelected(context, urns))
                    .setNegativeButton(text("Отмена", "Cancel"), null)
                    .show();
            return;
        }
        startUnlikeSelected(context, urns);
    }

    private void startUnlikeSelected(Context context, Map<String, Object> urns) {
        reorder.exitMode();
        Toasts.showLong(context, text("Убираю лайки: " + urns.size() + "…", "Removing likes: " + urns.size() + "…"));
        Context appContext = context.getApplicationContext();
        Utils.runOnBackgroundThread(() -> {
            int removed = 0;
            int failed = 0;
            boolean remoteNotReady = false;
            try {
                for (Map.Entry<String, Object> entry : urns.entrySet()) {
                    String urn = entry.getKey();
                    if (Urns.isLocalFile(entry.getValue())) {
                        java.io.File file = Urns.fileOf(entry.getValue());
                        if (file != null && ImportedLikes.setLiked(file, false)) removed++;
                        else failed++;
                    } else if (urn.startsWith("soundcloud:tracks:")) {
                        if (!SoundCloudLikes.isReady()) {
                            remoteNotReady = true;
                            failed++;
                            continue;
                        }
                        Throwable failure = SoundCloudLikes.unlike(urn);
                        if (failure == null) removed++;
                        else {
                            Logger.printInfo(() -> "Multi-select unlike failed for " + urn + ": " + failure);
                            failed++;
                        }
                        Thread.sleep(300);
                    } else {
                        failed++;
                    }
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception ex) {
                Logger.printException(() -> "Multi-select unlike failed", ex);
                Toasts.showLongOnMainThread(appContext,
                        text("Не удалось убрать лайки", "Could not remove likes"));
                return;
            }
            HeartRefresh.emitAgain();
            String msg;
            if (remoteNotReady && removed == 0) {
                msg = text("Сервис лайков ещё не готов, попробуйте чуть позже",
                        "Like service is not ready yet, try again shortly");
            } else if (failed == 0) {
                msg = text("Убрано из лайков: " + removed, "Removed from likes: " + removed);
            } else {
                msg = text("Убрано из лайков: " + removed + ", ошибок: " + failed,
                        "Removed from likes: " + removed + ", failed: " + failed);
            }
            Toasts.showLongOnMainThread(appContext, msg);
        });
    }

    private void downloadAllSelected(Context context) {
        if (selectedUrns.isEmpty()) {
            Toasts.showLong(context, text("Сначала выберите треки", "Select tracks first"));
            return;
        }
        List<String> ids = new ArrayList<>();
        int skippedLocal = 0;
        for (Map.Entry<String, Object> entry : selectedUrns.entrySet()) {
            if (Urns.isLocalFile(entry.getValue())) {
                skippedLocal++;
                continue;
            }
            String id = DownloadTrackPatch.parseTrackId(entry.getKey());
            if (id != null && !ids.contains(id)) ids.add(id);
        }
        reorder.exitMode();
        if (ids.isEmpty()) {
            Toasts.showLong(context, skippedLocal > 0
                    ? text("Выбранные треки уже локальные", "Selected tracks are already local")
                    : text("Нет треков для скачивания", "No tracks to download"));
            return;
        }
        DownloadPlaylistPatch.downloadSelectedTracks(context, ids);
    }

    private void selectAllTracks() {
        for (Object item : reorder.selectableItems()) {
            Object urn = trackUrn(item);
            if (urn != null) selectedUrns.putIfAbsent(String.valueOf(urn), urn);
        }
        if (recycler != null) syncVisibleRows();
        updateCount();
    }

    private void likeAllSelected(Context context) {
        if (selectedUrns.isEmpty()) {
            Toasts.showLong(context, text("Сначала выберите треки", "Select tracks first"));
            return;
        }
        Map<String, Object> urns = new LinkedHashMap<>(selectedUrns);
        int remoteCount = 0;
        for (String urn : urns.keySet()) {
            if (urn.startsWith("soundcloud:tracks:")) remoteCount++;
        }
        if (remoteCount > LikeQueueState.PER_DAY) {
            int count = remoteCount;
            new ArsoundDialog(context)
                    .setTitle(text("Лайкнуть " + count + " треков?", "Like " + count + " tracks?"))
                    .setMessage(text(
                            "SoundCloud ограничивает лайки (примерно " + LikeQueueState.PER_DAY + " в сутки) и при "
                                    + "превышении блокирует их на день. До " + LikeQueueState.PER_DAY
                                    + " треков пролайкаются сейчас, остальные — автоматически в следующие дни.",
                            "SoundCloud limits likes (about " + LikeQueueState.PER_DAY + " a day) and blocks liking "
                                    + "for a day when exceeded. Up to " + LikeQueueState.PER_DAY
                                    + " tracks will be liked now, the rest automatically on the following days."))
                    .setPositiveButton(text("В очередь", "Queue"), (d, w) -> startLikeSelected(context, urns))
                    .setNegativeButton(text("Отмена", "Cancel"), null)
                    .show();
            return;
        }
        startLikeSelected(context, urns);
    }

    private void startLikeSelected(Context context, Map<String, Object> urns) {
        reorder.exitMode();
        Toasts.showLong(context, text("Лайкаю треки: " + urns.size() + "…", "Liking " + urns.size() + " tracks…"));
        Context appContext = context.getApplicationContext();
        Utils.runOnBackgroundThread(() -> {
            int liked = 0;
            int already = 0;
            int failed = 0;
            int queued = 0;
            int remoteLikedNow = 0;
            boolean remoteNotReady = false;
            boolean alreadyQueued = false;
            try {
                List<String> remote = new ArrayList<>();
                for (Map.Entry<String, Object> entry : urns.entrySet()) {
                    String urn = entry.getKey();
                    if (Urns.isLocalFile(entry.getValue())) {
                        if (!ImportedLikes.isActive()) {
                            failed++;
                            continue;
                        }
                        java.io.File file = Urns.fileOf(entry.getValue());
                        if (file != null && ImportedLikes.likedFiles().contains(file)) already++;
                        else if (file != null && ImportedLikes.setLiked(file, true)) liked++;
                        else failed++;
                    } else if (urn.startsWith("soundcloud:tracks:")) {
                        remote.add(urn);
                    } else {
                        failed++;
                    }
                }
                if (!remote.isEmpty()) {
                    if (!SoundCloudLikes.isReady()) {
                        remoteNotReady = true;
                        failed += remote.size();
                    } else {
                        Set<String> existing = SoundCloudLikes.alreadyLiked(remote);
                        List<String> toLike = new ArrayList<>();
                        for (String urn : remote) {
                            if (existing != null && existing.contains(urn)) already++;
                            else toLike.add(urn);
                        }
                        if (!toLike.isEmpty()) {
                            queued = DailyLikeQueue.enqueue(toLike, existing == null ? Collections.emptySet() : existing);
                            if (queued == 0) {
                                if (DailyLikeQueue.hasQueue()) alreadyQueued = true;
                                else failed += toLike.size();
                            } else {
                                Set<String> ours = new LinkedHashSet<>(toLike);
                                int[] given = {0};
                                DailyLikeQueue.runBatch(urn -> {
                                    if (ours.contains(urn)) given[0]++;
                                });
                                remoteLikedNow = given[0];
                                liked += remoteLikedNow;
                            }
                        }
                    }
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception ex) {
                Logger.printException(() -> "Multi-select like failed", ex);
                Toasts.showLongOnMainThread(appContext,
                        text("Не удалось поставить лайки", "Could not like the tracks"));
                return;
            }
            HeartRefresh.emitAgain();
            int remaining = Math.max(0, queued - remoteLikedNow);
            String msg;
            if (remoteNotReady && liked == 0) {
                msg = text("Сервис лайков ещё не готов, попробуйте чуть позже",
                        "Like service is not ready yet, try again shortly");
            } else if (remaining > 0) {
                final boolean limit = DailyLikeQueue.limitReached();
                if (liked > 0) {
                    msg = text("Лайкнуто сейчас: " + liked + ". Ещё " + remaining + " в очереди"
                                    + (limit ? " — по " + LikeQueueState.PER_DAY + " в сутки" : ""),
                            "Liked now: " + liked + ". " + remaining + " more queued"
                                    + (limit ? " — " + LikeQueueState.PER_DAY + " a day" : ""));
                } else if (limit) {
                    msg = text("Дневной лимит (" + LikeQueueState.PER_DAY + "/сутки) уже выбран. "
                                    + remaining + " треков в очереди — пролайкаются позже",
                            "Daily limit (" + LikeQueueState.PER_DAY + "/day) reached. "
                                    + remaining + " tracks queued for later");
                } else {
                    // Not the limit: no network, or the like service is busy with another run.
                    msg = text("Сейчас лайкнуть не получилось (нет сети или сервис занят): "
                                    + remaining + " треков остались в очереди",
                            "Could not like now (offline or the service is busy): "
                                    + remaining + " tracks stay queued");
                }
            } else if (alreadyQueued && liked == 0) {
                msg = text("Эти треки уже в очереди лайков", "These tracks are already in the like queue");
            } else if (failed == 0) {
                msg = text("Лайкнуто: " + liked + (already > 0 ? " (уже в лайках: " + already + ")" : ""),
                        "Liked: " + liked + (already > 0 ? " (already liked: " + already + ")" : ""));
            } else {
                msg = text("Лайкнуто: " + liked + ", ошибок: " + failed,
                        "Liked: " + liked + ", failed: " + failed);
            }
            Toasts.showLongOnMainThread(appContext, msg);
        });
    }

    private static final class PlaylistChoice {
        final String urn;
        final String title;
        final int trackCount;
        final String artworkUrl;

        PlaylistChoice(String urn, String title, int trackCount, String artworkUrl) {
            this.urn = urn;
            this.title = title;
            this.trackCount = trackCount;
            this.artworkUrl = artworkUrl;
        }
    }

    private static void preloadPlaylists() {
        List<PlaylistChoice> fresh = freshCachedPlaylists();
        if (fresh != null || loadingPlaylists) return;
        loadingPlaylists = true;
        Utils.runOnBackgroundThread(() -> {
            try {
                fetchOwnPlaylists();
            } catch (Exception ex) {
                Logger.printInfo(() -> "Multi-select playlists preload failed: " + ex);
            } finally {
                loadingPlaylists = false;
            }
        });
    }

    private static List<PlaylistChoice> freshCachedPlaylists() {
        List<PlaylistChoice> list = cachedPlaylists;
        if (list != null && !list.isEmpty() && System.currentTimeMillis() - cachedPlaylistsAt < PLAYLIST_CACHE_MS) {
            return list;
        }
        return null;
    }

    private static List<PlaylistChoice> fetchOwnPlaylists() throws Exception {
        String[] me = DownloadTrackPatch.apiGet(API + "me");
        if (me[1] == null) {
            throw new IllegalStateException("GET /me failed: HTTP " + me[0]);
        }
        long userId = new JSONObject(me[1]).getLong("id");
        String[] resp = DownloadTrackPatch.apiGet(API + "users/" + userId + "/playlists_without_albums?limit=200");
        if (resp[1] == null) {
            throw new IllegalStateException("GET playlists failed: HTTP " + resp[0]);
        }
        JSONArray array = new JSONObject(resp[1]).optJSONArray("collection");
        List<PlaylistChoice> choices = new ArrayList<>();
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                JSONObject pl = array.optJSONObject(i);
                if (pl == null || !pl.has("id")) continue;
                String urn = "soundcloud:playlists:" + pl.getLong("id");
                if (LocalPlaylists.isLocal(urn)) continue;
                String art = pl.isNull("artwork_url") ? "" : pl.optString("artwork_url", "");
                if (art.isEmpty()) {
                    JSONArray tracks = pl.optJSONArray("tracks");
                    if (tracks != null) {
                        for (int t = 0; t < tracks.length(); t++) {
                            JSONObject tr = tracks.optJSONObject(t);
                            if (tr != null && !tr.isNull("artwork_url")) {
                                art = tr.optString("artwork_url", "");
                                if (!art.isEmpty()) break;
                            }
                        }
                    }
                }
                if (!art.isEmpty()) art = art.replace("-large.", "-t200x200.");
                choices.add(new PlaylistChoice(urn, pl.optString("title", "Playlist"),
                        pl.optInt("track_count", 0), art));
            }
        }
        cachedPlaylists = choices;
        cachedPlaylistsAt = System.currentTimeMillis();
        return choices;
    }

    private void pickPlaylistAndAdd(Context context) {
        if (selectedUrns.isEmpty()) {
            Toasts.showLong(context, text("Сначала выберите треки", "Select tracks first"));
            return;
        }
        List<Object> urns = new ArrayList<>(selectedUrns.values());
        List<PlaylistChoice> cached = freshCachedPlaylists();
        if (cached != null) {
            showPlaylistPicker(context, cached, urns);
            return;
        }
        Utils.runOnBackgroundThread(() -> {
            try {
                List<PlaylistChoice> choices = fetchOwnPlaylists();
                if (choices.isEmpty()) {
                    Toasts.showLongOnMainThread(context.getApplicationContext(),
                            text("Нет доступных плейлистов", "No playlists found"));
                    return;
                }
                Utils.runOnMainThread(() -> showPlaylistPicker(context, choices, urns));
            } catch (Exception ex) {
                Logger.printException(() -> "Multi-select playlists load failed", ex);
                Toasts.showLongOnMainThread(context.getApplicationContext(),
                        text("Не удалось загрузить плейлисты", "Could not load playlists"));
            }
        });
    }

    private void showPlaylistPicker(Context context, List<PlaylistChoice> choices, List<Object> urns) {
        int primary = ArsoundTheme.palette(context, "primary");
        int secondary = ArsoundTheme.palette(context, "secondary");
        int accent = accentColor(context);
        int cardBg = ArsoundTheme.palette(context, "dialog");

        LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setTag(ArsoundDialog.KEEP_COLORS);
        int listPadV = Dimens.dp(context, 4);
        list.setPadding(0, listPadV, 0, listPadV);

        Dialog[] dialogRef = new Dialog[1];
        int coverSize = Dimens.dp(context, 44);
        int corner = Dimens.dp(context, 8);
        int rowPadH = Dimens.dp(context, 8);
        int rowPadV = Dimens.dp(context, 7);

        for (PlaylistChoice choice : choices) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(rowPadH, rowPadV, rowPadH, rowPadV);
            GradientDrawable rowMask = new GradientDrawable();
            rowMask.setCornerRadius(Dimens.dp(context, 10));
            rowMask.setColor(0xFFFFFFFF);
            row.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(Colors.withAlpha(accent, 0x33)), null, rowMask));

            FrameLayout coverBox = new FrameLayout(context);
            GradientDrawable placeholderBg = new GradientDrawable();
            placeholderBg.setCornerRadius(corner);
            placeholderBg.setColor(cardBg);
            coverBox.setBackground(placeholderBg);
            coverBox.setClipToOutline(true);
            coverBox.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), corner);
                }
            });

            TextView note = new TextView(context);
            note.setText("♪");
            note.setTextColor(Colors.withAlpha(secondary, 0xAA));
            note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            note.setGravity(Gravity.CENTER);
            coverBox.addView(note, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            ImageView cover = new ImageView(context);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            coverBox.addView(cover, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            loadCover(cover, note, choice.artworkUrl);

            LinearLayout.LayoutParams coverLp = new LinearLayout.LayoutParams(coverSize, coverSize);
            coverLp.rightMargin = Dimens.dp(context, 12);
            row.addView(coverBox, coverLp);

            LinearLayout labels = new LinearLayout(context);
            labels.setOrientation(LinearLayout.VERTICAL);

            TextView title = new TextView(context);
            title.setText(choice.title);
            title.setTextColor(primary);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            labels.addView(title);

            TextView subtitle = new TextView(context);
            subtitle.setText(trackCountLabel(choice.trackCount));
            subtitle.setTextColor(secondary);
            subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            subtitle.setSingleLine(true);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            subLp.topMargin = Dimens.dp(context, 1);
            labels.addView(subtitle, subLp);

            row.addView(labels, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.setOnClickListener(v -> {
                if (dialogRef[0] != null) dialogRef[0].dismiss();
                reorder.exitMode();
                addTracksToPlaylist(context.getApplicationContext(), choice.urn, choice.title, urns);
            });
            list.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        dialogRef[0] = new ArsoundDialog(context)
                .setTitle(text("Добавить в плейлист (" + urns.size() + ")", "Add to playlist (" + urns.size() + ")"))
                .setView(list)
                .setNegativeButton(text("Отмена", "Cancel"), null)
                .show();
    }

    private static String trackCountLabel(int n) {
        int mod10 = n % 10;
        int mod100 = n % 100;
        String ru;
        if (mod10 == 1 && mod100 != 11) ru = n + " трек";
        else if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) ru = n + " трека";
        else ru = n + " треков";
        String en = n == 1 ? "1 track" : n + " tracks";
        return text(ru, en);
    }

    private static void loadCover(ImageView target, View placeholder, String url) {
        if (url == null || url.isEmpty()) return;
        Bitmap cached = COVER_CACHE.get(url);
        if (cached != null) {
            target.setImageBitmap(cached);
            placeholder.setVisibility(View.GONE);
            return;
        }
        target.setTag(url);
        Utils.runOnBackgroundThread(() -> {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                try (InputStream in = conn.getInputStream()) {
                    Bitmap bmp = decodeSmall(in);
                    if (bmp == null) return;
                    COVER_CACHE.put(url, bmp);
                    Utils.runOnMainThread(() -> {
                        if (url.equals(target.getTag())) {
                            target.setImageBitmap(bmp);
                            placeholder.setVisibility(View.GONE);
                        }
                    });
                } finally {
                    conn.disconnect();
                }
            } catch (Exception ignored) {
            } catch (OutOfMemoryError ignored) {
            }
        });
    }

    /** The most a cover takes in memory: the row shows it small, and 48 of them are kept. */
    private static final int COVER_SIDE = 256;
    private static final int COVER_MAX_BYTES = 8 * 1024 * 1024;

    /** Decodes a cover at no more than about {@link #COVER_SIDE}: a big picture never takes its full size in memory. */
    private static Bitmap decodeSmall(InputStream input) throws java.io.IOException {
        java.io.ByteArrayOutputStream collected = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        for (int read; (read = input.read(buffer)) > 0; ) {
            collected.write(buffer, 0, read);
            if (collected.size() > COVER_MAX_BYTES) throw new java.io.IOException("The cover is too big");
        }
        byte[] bytes = collected.toByteArray();
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        int sample = 1;
        // The long side is capped too: a picture of an extreme shape would otherwise decode whole.
        while (Math.min(bounds.outWidth, bounds.outHeight) / (sample * 2) >= COVER_SIDE
                || Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= COVER_SIDE * 4) {
            sample *= 2;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }

    private static void addTracksToPlaylist(Context appContext, String playlistUrnText, String playlistTitle,
                                            List<Object> trackUrns) {
        Utils.runOnBackgroundThread(() -> {
            try {
                List<Object> remoteUrns = new ArrayList<>();
                for (Object urn : trackUrns) {
                    if (!Urns.isLocalFile(urn) && String.valueOf(urn).startsWith("soundcloud:tracks:")) {
                        remoteUrns.add(urn);
                    }
                }
                if (remoteUrns.isEmpty()) {
                    Toasts.showLongOnMainThread(appContext, text(
                            "Локальные файлы нельзя добавить в плейлист SoundCloud",
                            "Local files cannot be added to a SoundCloud playlist"));
                    return;
                }
                PlaylistOps ops = PlaylistOps.current();
                if (ops == null) {
                    Toasts.showLongOnMainThread(appContext, text("Сервис плейлистов ещё не готов", "Playlist service not ready"));
                    return;
                }
                Object playlistUrn = ops.playlistUrn(playlistUrnText);
                List<Object> existing = ops.serverTracks(playlistUrn);
                if (existing == null) existing = new ArrayList<>();
                Set<Object> merged = new LinkedHashSet<>(existing);
                int before = merged.size();
                merged.addAll(remoteUrns);
                int added = merged.size() - before;
                Object completable = ops.editTracks(playlistUrn, merged);
                Throwable err = Rx.awaitCompletable(completable, 30, TimeUnit.SECONDS);
                if (err != null) throw new RuntimeException(err);
                ops.sync(playlistUrn);
                ops.notifyUpdated(playlistUrn);
                Toasts.showLongOnMainThread(appContext, text(
                        "Добавлено в «" + playlistTitle + "»: " + added,
                        "Added to \"" + playlistTitle + "\": " + added));
            } catch (Exception ex) {
                Logger.printException(() -> "Multi-select add to playlist failed", ex);
                Toasts.showLongOnMainThread(appContext,
                        text("Не удалось добавить треки в плейлист", "Could not add tracks to playlist"));
            }
        });
    }

    // endregion

    private static int accentColor(Context context) {
        return ArsoundTheme.palette(context, "special");
    }

    private static int surfaceColor(Context context) {
        return ArsoundTheme.palette(context, "surface");
    }

    private static int outlineColor(Context context) {
        return Colors.withAlpha(ArsoundTheme.palette(context, "secondary"), 0x77);
    }

    /**
     * Minimalist themed circular checkbox drawn in a row's {@link android.view.ViewOverlay} so it works on both
     * classic ViewGroups and Jetpack Compose {@code ComposeView} rows without calling {@code addView()}.
     */
    private static final class CheckBadgeDrawable extends Drawable {
        private final Paint backdropPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint checkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path checkPath = new Path();
        private final boolean drawBackdrop;
        private boolean checked;

        CheckBadgeDrawable(Context context, int accent, int surface, int outline, boolean drawBackdrop) {
            this.drawBackdrop = drawBackdrop;

            backdropPaint.setStyle(Paint.Style.FILL);
            backdropPaint.setColor(surface);

            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(Dimens.dpExact(context, 1.35f));
            ringPaint.setColor(outline);

            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(accent);

            checkPaint.setStyle(Paint.Style.STROKE);
            checkPaint.setStrokeWidth(Dimens.dpExact(context, 1.65f));
            checkPaint.setStrokeCap(Paint.Cap.ROUND);
            checkPaint.setStrokeJoin(Paint.Join.ROUND);
            checkPaint.setColor(Colors.ink(accent, 0.6, 0xFF000000, 0xFFFFFFFF));
        }

        void setChecked(boolean checked) {
            if (this.checked == checked) return;
            this.checked = checked;
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float r = Math.min(b.width(), b.height()) * 0.5f - ringPaint.getStrokeWidth();
            if (r <= 0) return;
            if (checked) {
                canvas.drawCircle(cx, cy, r + ringPaint.getStrokeWidth() * 0.5f, fillPaint);
                checkPath.reset();
                checkPath.moveTo(cx - r * 0.40f, cy + r * 0.02f);
                checkPath.lineTo(cx - r * 0.10f, cy + r * 0.32f);
                checkPath.lineTo(cx + r * 0.42f, cy - r * 0.28f);
                canvas.drawPath(checkPath, checkPaint);
            } else {
                // Tight surface fill strictly inside the ring hides Compose's ⋮ without any outer halo.
                if (drawBackdrop) canvas.drawCircle(cx, cy, r, backdropPaint);
                canvas.drawCircle(cx, cy, r, ringPaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            backdropPaint.setAlpha(alpha);
            ringPaint.setAlpha(alpha);
            fillPaint.setAlpha(alpha);
            checkPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            backdropPaint.setColorFilter(colorFilter);
            ringPaint.setColorFilter(colorFilter);
            fillPaint.setColorFilter(colorFilter);
            checkPaint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
