package app.revanced.extension.soundcloud.local;

import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import app.revanced.extension.shared.Logger;

/**
 * Select-only multi-select for any vertical SoundCloud track {@code RecyclerView} outside playlists
 * (artist profile tracks, search results, feed/stream, history, likes search, recently played, etc.).
 * <p>
 * Long-pressing any track row cancels the row's click (so it never starts playing), starts the same
 * {@link PlaylistMultiSelect} checkboxes + floating bottom pill as playlists.
 */
public final class UniversalMultiSelect implements SelectionController {
    private static final String RECYCLER_CLASS = "androidx.recyclerview.widget.RecyclerView";
    private static final String LISTENER_CLASS = "androidx.recyclerview.widget.RecyclerView$OnItemTouchListener";
    private static final String UNIFLOW_ADAPTER = "com.soundcloud.android.uniflow.android.UniflowAdapter";
    private static final String LIST_ADAPTER = "androidx.recyclerview.widget.ListAdapter";
    private static final String CONCAT_ADAPTER = "androidx.recyclerview.widget.ConcatAdapter";
    private static final String[] SKIP_ADAPTERS = {
            "DefaultPlayQueueAdapter",
            "PlaylistCollectionAdapter",
            "PlaylistCollectionSearchAdapter",
            "CountryAdapter",
            "GenreTagsAdapter",
            "PlaylistTagsAdapter",
            "EditPlaylistDetailsTagsAdapter",
            "SuggestionsAdapter",
    };

    private final ViewGroup recycler;
    private final ClassLoader loader;
    private final int touchSlop;
    private final GestureDetector gestures;
    private final PlaylistMultiSelect host;

    private boolean active;
    private boolean scrolled;
    /** True from onLongPress until ACTION_UP/CANCEL: intercepts and swallows the rest of the gesture so the row never clicks. */
    private boolean suppressGesture;
    private float downX;
    private float downY;
    private View downChild;
    private Object downUrn;
    private ViewTreeObserver.OnGlobalLayoutListener layoutListener;

    private UniversalMultiSelect(View root, ViewGroup recycler) {
        this.recycler = recycler;
        this.loader = recycler.getClass().getClassLoader();
        this.touchSlop = ViewConfiguration.get(recycler.getContext()).getScaledTouchSlop();
        this.host = new PlaylistMultiSelect(root, recycler, this);
        this.gestures = new GestureDetector(recycler.getContext(), new GestureDetector.SimpleOnGestureListener() {
            @Override
            public void onLongPress(MotionEvent event) {
                View child = downChild;
                if (scrolled || child == null || !recycler.isShown()) return;
                Object item = itemForView(child);
                if (!sameTrack(item)) return;
                suppressGesture = true;
                cancelChildTouch(recycler, child, event);
                if (!active) {
                    active = true;
                    host.onModeStarted(child, item);
                    child.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                } else {
                    host.onRowTapped(child, item);
                    child.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                }
            }
        });
    }

    static void cancelChildTouch(ViewGroup parent, View child, MotionEvent event) {
        MotionEvent cancel = MotionEvent.obtain(event);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        cancel.offsetLocation(parent.getScrollX() - child.getX(), parent.getScrollY() - child.getY());
        try {
            child.dispatchTouchEvent(cancel);
        } finally {
            cancel.recycle();
        }
    }

    /**
     * Scans a fragment's root view for vertical track {@code RecyclerView}s and attaches select-only
     * multi-select to each one that does not already have {@link DragReorder}.
     */
    public static void attach(View root) {
        if (root == null) return;
        Runnable scan = () -> scanTree(root, root);
        root.post(scan);
        root.postDelayed(scan, 450);
    }

    private static void scanTree(View root, View node) {
        if (node == null) return;
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            if (isRecyclerView(group)) {
                tryInstall(root, group);
                return;
            }
            for (int i = 0; i < group.getChildCount(); i++) {
                scanTree(root, group.getChildAt(i));
            }
        }
    }

    private static void tryInstall(View root, ViewGroup recycler) {
        if (recycler.getTag(DragReorder.TAG_MULTISELECT_INSTALLED) != null) return;
        try {
            Object adapter = adapterOf(recycler);
            if (adapter != null && isSkippedAdapter(adapter)) return;
            if (!isVertical(recycler)) return;
            new UniversalMultiSelect(root, recycler).install();
        } catch (Exception ex) {
            Logger.printInfo(() -> "UniversalMultiSelect skipped: " + ex);
        }
    }

    private static boolean isSkippedAdapter(Object adapter) {
        String name = adapter.getClass().getSimpleName();
        for (String skip : SKIP_ADAPTERS) {
            if (name.equals(skip)) return true;
        }
        return false;
    }

    private void install() throws Exception {
        Class<?> recyclerType = Class.forName(RECYCLER_CLASS, false, loader);
        Class<?> listenerType = Class.forName(LISTENER_CLASS, false, loader);
        Object listener = Proxy.newProxyInstance(loader, new Class<?>[]{listenerType}, (proxy, method, args) -> {
            if (method.getName().equals("a") && args != null && args.length == 1 && args[0] instanceof MotionEvent) {
                return recycler.getTag(DragReorder.TAG_MULTISELECT_INSTALLED) == this
                        && intercept((MotionEvent) args[0]);
            }
            if (method.getName().equals("onTouchEvent") && args != null && args.length == 1 && args[0] instanceof MotionEvent) {
                int action = ((MotionEvent) args[0]).getActionMasked();
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    clearGesture();
                }
                return null;
            }
            if (method.getName().equals("d")) {
                if (Boolean.TRUE.equals(args[0])) scrolled = true;
                return null;
            }
            if (method.getName().equals("toString")) return "ArsoundUniversalMultiSelect";
            if (method.getName().equals("equals")) return proxy == args[0];
            if (method.getName().equals("hashCode")) return System.identityHashCode(proxy);
            return defaultValue(method.getReturnType());
        });
        Field listeners = recyclerType.getDeclaredField("o0");
        listeners.setAccessible(true);
        //noinspection unchecked
        ((List<Object>) listeners.get(recycler)).add(0, listener);
        recycler.setTag(DragReorder.TAG_MULTISELECT_INSTALLED, this);

        layoutListener = () -> {
            if (active) host.onLayoutUpdated();
        };
        recycler.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View view) {
                ViewTreeObserver observer = view.getViewTreeObserver();
                if (!observer.isAlive()) return;
                observer.removeOnGlobalLayoutListener(layoutListener);
                observer.addOnGlobalLayoutListener(layoutListener);
            }

            @Override
            public void onViewDetachedFromWindow(View view) {
                ViewTreeObserver observer = view.getViewTreeObserver();
                if (observer.isAlive()) observer.removeOnGlobalLayoutListener(layoutListener);
                if (active) exitMode();
            }
        });
        if (recycler.isAttachedToWindow()) {
            ViewTreeObserver observer = recycler.getViewTreeObserver();
            if (observer.isAlive()) observer.addOnGlobalLayoutListener(layoutListener);
        }
    }

    private boolean intercept(MotionEvent event) {
        int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                clearGesture();
                downX = event.getX();
                downY = event.getY();
                downChild = childUnder(downX, downY);
                if (downChild != null) downUrn = PlaylistMultiSelect.extractTrackUrn(itemForView(downChild));
                scrolled = false;
                break;
            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_UP:
                if (Math.hypot(event.getX() - downX, event.getY() - downY) > touchSlop) scrolled = true;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                scrolled = true;
                break;
        }
        gestures.onTouchEvent(event);
        if (action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL) return suppressGesture;

        boolean consumed = suppressGesture;
        if (!consumed && active && action == MotionEvent.ACTION_UP && downUrn != null) {
            if (!scrolled && downChild == childUnder(event.getX(), event.getY())) {
                Object item = itemForView(downChild);
                if (sameTrack(item)) host.onRowTapped(downChild, item);
            }
            // A gesture begun on a track belongs to selection even if the row moved or was rebound.
            consumed = true;
        }
        clearGesture();
        return consumed;
    }

    private boolean sameTrack(Object item) {
        Object urn = PlaylistMultiSelect.extractTrackUrn(item);
        return downUrn != null && urn != null && String.valueOf(downUrn).equals(String.valueOf(urn));
    }

    private void clearGesture() {
        suppressGesture = false;
        downChild = null;
        downUrn = null;
    }

    @Override
    public void exitMode() {
        if (!active) return;
        active = false;
        host.onModeStopped();
    }

    @Override
    public Object itemForView(View child) {
        if (child == null || child.getParent() != recycler) return null;
        try {
            Object holder = recycler.getClass().getMethod("N", View.class).invoke(recycler, child);
            if (holder == null) return null;
            Object bindingAdapter = holder.getClass().getMethod("getBindingAdapter").invoke(holder);
            if (bindingAdapter != null) {
                if (isSkippedAdapter(bindingAdapter)) return null;
                int pos = (Integer) holder.getClass().getMethod("getBindingAdapterPosition").invoke(holder);
                if (pos >= 0) {
                    List<Object> items = adapterItems(bindingAdapter);
                    if (pos < items.size()) return items.get(pos);
                }
            }
            int pos = (Integer) holder.getClass().getMethod("getAbsoluteAdapterPosition").invoke(holder);
            if (pos < 0) return null;
            Object adapter = adapterOf(recycler);
            if (adapter == null || isSkippedAdapter(adapter)) return null;
            List<Object> all = adapterItems(adapter);
            return pos < all.size() ? all.get(pos) : null;
        } catch (Exception ex) {
            return null;
        }
    }

    @Override
    public List<Object> selectableItems() {
        List<Object> result = new ArrayList<>();
        for (Object item : adapterItems(adapterOf(recycler))) {
            if (PlaylistMultiSelect.extractTrackUrn(item) != null) result.add(item);
        }
        return result;
    }

    private View childUnder(float x, float y) {
        for (int i = recycler.getChildCount() - 1; i >= 0; i--) {
            View child = recycler.getChildAt(i);
            float tx = child.getTranslationX();
            float ty = child.getTranslationY();
            if (x >= child.getLeft() + tx && x <= child.getRight() + tx
                    && y >= child.getTop() + ty && y <= child.getBottom() + ty) {
                return child;
            }
        }
        return null;
    }

    private static Object adapterOf(ViewGroup recycler) {
        try {
            return recycler.getClass().getMethod("getAdapter").invoke(recycler);
        } catch (Exception ex) {
            return null;
        }
    }

    private static boolean isVertical(ViewGroup recycler) {
        try {
            Object lm = recycler.getClass().getMethod("getLayoutManager").invoke(recycler);
            if (lm == null) return true;
            Method canScrollV = lm.getClass().getMethod("canScrollVertically");
            return Boolean.TRUE.equals(canScrollV.invoke(lm));
        } catch (Exception ex) {
            return true;
        }
    }

    private static boolean isRecyclerView(View view) {
        Class<?> cls = view.getClass();
        while (cls != null && cls != Object.class) {
            if (cls.getName().equals(RECYCLER_CLASS)) return true;
            cls = cls.getSuperclass();
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> adapterItems(Object adapter) {
        if (adapter == null) return Collections.emptyList();
        try {
            ClassLoader cl = adapter.getClass().getClassLoader();
            Class<?> uniflow = tryLoad(UNIFLOW_ADAPTER, cl);
            if (uniflow != null && uniflow.isInstance(adapter)) {
                Field h = uniflow.getDeclaredField("h");
                h.setAccessible(true);
                Object list = h.get(adapter);
                if (list instanceof List) return (List<Object>) list;
            }
            Class<?> listAdapter = tryLoad(LIST_ADAPTER, cl);
            if (listAdapter != null && listAdapter.isInstance(adapter)) {
                Field d = listAdapter.getDeclaredField("d");
                d.setAccessible(true);
                Object differ = d.get(adapter);
                if (differ != null) {
                    Field f = differ.getClass().getDeclaredField("f");
                    f.setAccessible(true);
                    Object list = f.get(differ);
                    if (list instanceof List) return (List<Object>) list;
                }
            }
            Class<?> concat = tryLoad(CONCAT_ADAPTER, cl);
            if (concat != null && concat.isInstance(adapter)) {
                List<Object> merged = new ArrayList<>();
                Field ctrlField = concat.getDeclaredField("d");
                ctrlField.setAccessible(true);
                Object controller = ctrlField.get(adapter);
                if (controller != null) {
                    Class<?> adapterBase = tryLoad("androidx.recyclerview.widget.RecyclerView$Adapter", cl);
                    for (Field cf : controller.getClass().getDeclaredFields()) {
                        if (Modifier.isStatic(cf.getModifiers()) || !List.class.isAssignableFrom(cf.getType())) continue;
                        cf.setAccessible(true);
                        Object listObj = cf.get(controller);
                        if (!(listObj instanceof List)) continue;
                        for (Object wrapper : (List<?>) listObj) {
                            if (wrapper == null) continue;
                            for (Field wf : wrapper.getClass().getDeclaredFields()) {
                                if (!Modifier.isStatic(wf.getModifiers()) && adapterBase != null
                                        && adapterBase.isAssignableFrom(wf.getType())) {
                                    wf.setAccessible(true);
                                    Object childAdapter = wf.get(wrapper);
                                    if (childAdapter != null) merged.addAll(adapterItems(childAdapter));
                                    break;
                                }
                            }
                        }
                        if (!merged.isEmpty()) break;
                    }
                }
                return merged;
            }
            for (Field f : adapter.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (List.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    Object val = f.get(adapter);
                    if (val instanceof List && !((List<?>) val).isEmpty()) {
                        return (List<Object>) val;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return Collections.emptyList();
    }

    private static Class<?> tryLoad(String name, ClassLoader loader) {
        try {
            return Class.forName(name, false, loader);
        } catch (ClassNotFoundException ignored) {
            return null;
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }
}
