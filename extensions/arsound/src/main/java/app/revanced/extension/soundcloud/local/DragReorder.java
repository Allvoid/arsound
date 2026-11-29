package app.revanced.extension.soundcloud.local;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

import app.revanced.extension.shared.Logger;

/**
 * Drag to rearrange rows of a SoundCloud list: a long press starts the rearrange mode, the rows wiggle
 * and the pressed one follows the finger. Another long press drags another row, a tap ends the mode.
 * <p>
 * The drag itself reuses SoundCloud's own play queue drag helper. Obfuscated names of this app version:
 * {@code RecyclerView.N(View)} getChildViewHolder, {@code RecyclerView.c0} item touch listeners,
 * {@code OnItemTouchListener.a(MotionEvent)} onInterceptTouchEvent, {@code ItemTouchHelper.h} attach,
 * {@code ItemTouchHelper.r} startDrag, {@code Adapter.m(II)} notifyItemMoved (as called by {@code AdapterListUpdateCallback.e}, onMoved), {@code UniflowAdapter.h} items.
 */
public final class DragReorder {
    private static final int TAG_WIGGLE = 0x7f_ad_50_01;
    /** The shrunk names of this app version, see the class comment. */
    private static final String ITEMS_FIELD = "h";
    private static final String NOTIFY_MOVED_METHOD = "m";
    private static final String START_DRAG_METHOD = "r";

    /** Optional host for multi-select mode layered on top of drag-to-reorder. */
    interface ModeHost {
        void onModeStarted(View initialChild, Object initialItem);

        void onModeStopped();

        void onLayoutUpdated();

        /** @return true if the tap was consumed (e.g. toggled selection); false to exit rearrange mode. */
        boolean onRowTapped(View child, Object item);
    }

    private final ViewGroup recycler;
    private final Predicate<Object> movable;
    private final Consumer<List<Object>> saver;
    /** Called once when a drag ends, with the rows in their final order. */
    private Consumer<List<Object>> dropped;
    private ModeHost modeHost;
    private final ClassLoader loader;
    private final int touchSlop;
    private Object touchHelper;
    private boolean active;
    private boolean dragging;
    private View draggedView;
    private Drawable draggedOriginalBg;
    private float downX;
    private float downY;
    private View downChild;
    private boolean scrolled;
    private ViewTreeObserver.OnGlobalLayoutListener layoutListener;
    private ViewTreeObserver.OnPreDrawListener dragCleanupListener;
    private final List<ObjectAnimator> wiggles = new ArrayList<>();
    private final GestureDetector gestures;
    /** {@code UniflowAdapter.h}, found at the first use. */
    private Field itemsField;

    /**
     * @param recycler The RecyclerView of a {@code UniflowAdapter} list.
     * @param movable  Which rows can be dragged and dropped onto.
     * @param saver    Saves the rows in their new order. Called at every step of a drag.
     */
    public DragReorder(ViewGroup recycler, Predicate<Object> movable, Consumer<List<Object>> saver) {
        this.recycler = recycler;
        this.movable = movable;
        this.saver = saver;
        this.loader = recycler.getClass().getClassLoader();
        this.touchSlop = ViewConfiguration.get(recycler.getContext()).getScaledTouchSlop();
        this.gestures = new GestureDetector(recycler.getContext(), new GestureDetector.SimpleOnGestureListener() {
            @Override
            public void onLongPress(MotionEvent event) {
                if (dragging || event.getPointerCount() > 1) return;
                View child = childUnder(event.getX(), event.getY());
                if (child == null || !isMovable(child)) return;
                Object item = itemAt(position(child));
                if (!active) start(child, item);
                startDrag(child);
            }
        });
    }

    public DragReorder onDropped(Consumer<List<Object>> dropped) {
        this.dropped = dropped;
        return this;
    }

    DragReorder withModeHost(ModeHost host) {
        this.modeHost = host;
        return this;
    }

    /** Exits rearrange / multi-select mode cleanly. */
    void exitMode() {
        finishDrag();
        stop();
    }

    /** Returns the adapter item currently bound to {@code child}, or null. */
    Object itemForView(View child) {
        return itemAt(position(child));
    }

    /** Snapshot of all movable adapter items in current order. */
    List<Object> movableItems() {
        List<Object> result = new ArrayList<>();
        try {
            for (Object item : items()) {
                if (item != null && movable.test(item)) result.add(item);
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    public void install() throws Exception {
        Class<?> hostType = Class.forName(
                "com.soundcloud.android.libs.recyclerviewutils.touchhelpers.ItemDragCallback$DragHost", false, loader);
        // The host's three methods have obfuscated names that change between versions; their signatures tell
        // them apart: can (from, to) move, (from, to) moved, and the drop.
        Object host = Proxy.newProxyInstance(loader, new Class<?>[]{hostType}, (proxy, method, args) -> {
            if (method.getDeclaringClass() != hostType) return defaultValue(method);
            int count = method.getParameterTypes().length;
            if (count == 2 && method.getReturnType() == boolean.class) {
                return canMove((Integer) args[0], (Integer) args[1]);
            }
            if (count == 2) {
                move((Integer) args[0], (Integer) args[1]);
                return null;
            }
            if (count == 0) {
                finishDrag();
                save();
                if (dropped != null) {
                    try {
                        dropped.accept(items());
                    } catch (Exception ex) {
                        Logger.printException(() -> "Could not finish the move", ex);
                    }
                }
                return null;
            }
            return defaultValue(method);
        });
        Object callback = Class.forName(
                        "com.soundcloud.android.libs.recyclerviewutils.touchhelpers.ItemDragCallback", false, loader)
                .getConstructor(Context.class, hostType)
                .newInstance(recycler.getContext(), host);
        Class<?> callbackType = Class.forName("androidx.recyclerview.widget.ItemTouchHelper$Callback", false, loader);
        Class<?> helperType = Class.forName("androidx.recyclerview.widget.ItemTouchHelper", false, loader);
        Class<?> recyclerType = Class.forName("androidx.recyclerview.widget.RecyclerView", false, loader);
        touchHelper = helperType.getConstructor(callbackType).newInstance(callback);
        helperType.getMethod("h", recyclerType).invoke(touchHelper, recycler);

        Class<?> listenerType = Class.forName("androidx.recyclerview.widget.RecyclerView$OnItemTouchListener", false, loader);
        Object listener = Proxy.newProxyInstance(loader, new Class<?>[]{listenerType}, (proxy, method, args) -> {
            if (method.getName().equals("a") && args != null && args.length == 1 && args[0] instanceof MotionEvent) {
                return intercept((MotionEvent) args[0]);
            }
            if (method.getName().equals("onTouchEvent")) return null;
            return defaultValue(method);
        });
        Field listeners = recyclerType.getDeclaredField("c0");
        listeners.setAccessible(true);
        //noinspection unchecked
        ((List<Object>) listeners.get(recycler)).add(0, listener);

        // The observer of an attached view belongs to the whole window and keeps its listeners until the
        // window is gone, so this one is taken off when the list detaches (and put back if it returns).
        layoutListener = () -> {
            if (active) {
                wiggleChildren();
                if (modeHost != null) modeHost.onLayoutUpdated();
            }
        };
        // Strip the opaque surface background & elevation SoundCloud's ItemDragCallback puts on dragged rows so the
        // wallpaper stays visible and no recycled row can ever stay highlighted.
        dragCleanupListener = () -> {
            if (dragging && draggedView != null) {
                if (draggedView.getBackground() != draggedOriginalBg) draggedView.setBackground(draggedOriginalBg);
                if (draggedView.getElevation() != 0f) draggedView.setElevation(0f);
                if (draggedView.getRotation() != 0f) draggedView.setRotation(0f);
                if (draggedView.getScaleX() != 1.02f) {
                    draggedView.setScaleX(1.02f);
                    draggedView.setScaleY(1.02f);
                }
            }
            return true;
        };
        recycler.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View view) {
                ViewTreeObserver observer = view.getViewTreeObserver();
                if (!observer.isAlive()) return;
                observer.removeOnGlobalLayoutListener(layoutListener);
                observer.addOnGlobalLayoutListener(layoutListener);
                observer.removeOnPreDrawListener(dragCleanupListener);
                observer.addOnPreDrawListener(dragCleanupListener);
            }

            @Override
            public void onViewDetachedFromWindow(View view) {
                finishDrag();
                stop();
                ViewTreeObserver observer = view.getViewTreeObserver();
                if (observer.isAlive()) {
                    observer.removeOnGlobalLayoutListener(layoutListener);
                    observer.removeOnPreDrawListener(dragCleanupListener);
                }
            }
        });
        recycler.getViewTreeObserver().addOnGlobalLayoutListener(layoutListener);
        recycler.getViewTreeObserver().addOnPreDrawListener(dragCleanupListener);
        Logger.printDebug(() -> "Rearranging ready");
    }

    private static Object defaultValue(Method method) {
        if (method.getName().equals("toString")) return "ArsoundDragReorder";
        Class<?> type = method.getReturnType();
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        return null;
    }

    /**
     * Long presses start drag (and enter rearrange/multi-select mode). A quick tap (without scrolling) either toggles
     * selection when a {@link ModeHost} is present or exits rearrange mode.
     */
    private boolean intercept(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            // If the previous long-press ended without moving the row, ItemTouchHelper consumed ACTION_UP and
            // never called onDrop(), leaving dragging=true. A fresh ACTION_DOWN always starts a new gesture.
            if (dragging) finishDrag();
            downX = event.getX();
            downY = event.getY();
            downChild = childUnder(downX, downY);
            scrolled = false;
        } else if (action == MotionEvent.ACTION_MOVE && !scrolled) {
            float dy = Math.abs(event.getY() - downY);
            float slop = active ? touchSlop * 1.5f : touchSlop;
            if (dy > slop) scrolled = true;
        }
        if (!dragging) {
            gestures.onTouchEvent(event);
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            View pressed = downChild;
            downChild = null;
            if (dragging) {
                finishDrag();
                return false;
            }
            if (active && action == MotionEvent.ACTION_UP) {
                if (modeHost != null) {
                    if (!scrolled) {
                        View child = childUnder(event.getX(), event.getY());
                        if (child == null) child = pressed;
                        if (child != null && isMovable(child)) {
                            Object item = itemAt(position(child));
                            modeHost.onRowTapped(child, item);
                        }
                    }
                    // Always consume ACTION_UP in multi-select mode so a tap (even with slight horizontal drift)
                    // can never leak into ComposeView's Modifier.clickable and start playing a track.
                    return true;
                }
                if (!scrolled && event.getEventTime() - event.getDownTime() < ViewConfiguration.getLongPressTimeout()) {
                    stop();
                    return true;
                }
            }
        }
        return false;
    }

    private Object itemAt(int position) {
        try {
            List<Object> items = items();
            return position >= 0 && position < items.size() ? items.get(position) : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private View childUnder(float x, float y) {
        for (int i = recycler.getChildCount() - 1; i >= 0; i--) {
            View child = recycler.getChildAt(i);
            float left = child.getLeft() + child.getTranslationX();
            float right = child.getRight() + child.getTranslationX();
            float top = child.getTop() + child.getTranslationY();
            float bottom = child.getBottom() + child.getTranslationY();
            if (x >= left && x <= right && y >= top && y <= bottom) {
                return child;
            }
        }
        return null;
    }

    private Object viewHolder(View child) throws Exception {
        return recycler.getClass().getMethod("N", View.class).invoke(recycler, child);
    }

    private int position(View child) {
        try {
            Object holder = viewHolder(child);
            return (Integer) holder.getClass().getMethod("getBindingAdapterPosition").invoke(holder);
        } catch (Exception ex) {
            return -1;
        }
    }

    private Object adapter() throws Exception {
        return recycler.getClass().getMethod("getAdapter").invoke(recycler);
    }

    private List<Object> items() throws Exception {
        Object adapter = adapter();
        if (itemsField == null) {
            Class<?> type = Class.forName("com.soundcloud.android.uniflow.android.UniflowAdapter", false, loader);
            Field field = type.getDeclaredField(ITEMS_FIELD);
            field.setAccessible(true);
            itemsField = field;
        }
        //noinspection unchecked
        return (List<Object>) itemsField.get(adapter);
    }

    private boolean isMovableAt(int position) {
        try {
            List<Object> items = items();
            return position >= 0 && position < items.size() && movable.test(items.get(position));
        } catch (Exception ex) {
            return false;
        }
    }

    private boolean isMovable(View child) {
        return isMovableAt(position(child));
    }

    private boolean canMove(int from, int to) {
        return isMovableAt(from) && isMovableAt(to);
    }

    /**
     * Moves exactly what the list reports: the adapter positions of the dragged and the target rows.
     * The data and the notification must always match, otherwise RecyclerView crashes with
     * "Inconsistency detected" on the next layout.
     */
    private void move(int from, int to) {
        try {
            List<Object> items = items();
            if (from < 0 || to < 0 || from >= items.size() || to >= items.size()) return;
            items.add(to, items.remove(from));
            Object adapter = adapter();
            adapter.getClass().getMethod(NOTIFY_MOVED_METHOD, int.class, int.class).invoke(adapter, from, to);
            // SoundCloud may deliver a fresh list at any moment (like counts, sync) and diffs it against
            // the adapter. Saving at every step keeps that list in the order on screen, otherwise the
            // diff moves rows back under the finger and RecyclerView becomes inconsistent.
            save();
        } catch (Exception ex) {
            Logger.printException(() -> "Could not move row", ex);
        }
    }

    private void save() {
        try {
            saver.accept(items());
        } catch (Exception ex) {
            Logger.printException(() -> "Could not save the order", ex);
        }
    }

    private void startDrag(View child) {
        if (dragging) return;
        try {
            Object holder = viewHolder(child);
            Class<?> holderType = Class.forName("androidx.recyclerview.widget.RecyclerView$ViewHolder", false, loader);
            dragging = true;
            draggedView = child;
            draggedOriginalBg = child.getBackground();
            Object running = child.getTag(TAG_WIGGLE);
            if (running instanceof ObjectAnimator) {
                ((ObjectAnimator) running).cancel();
                wiggles.remove(running);
                child.setTag(TAG_WIGGLE, null);
            }
            child.setRotation(0f);
            child.setElevation(0f);
            child.setScaleX(1.02f);
            child.setScaleY(1.02f);
            touchHelper.getClass().getMethod(START_DRAG_METHOD, holderType).invoke(touchHelper, holder);
            child.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        } catch (Exception ex) {
            dragging = false;
            draggedView = null;
            draggedOriginalBg = null;
            Logger.printException(() -> "Could not start dragging", ex);
        }
    }

    private void finishDrag() {
        dragging = false;
        if (draggedView != null) {
            draggedView.setBackground(draggedOriginalBg);
            draggedView.setElevation(0f);
            draggedView.setScaleX(1f);
            draggedView.setScaleY(1f);
            draggedView = null;
            draggedOriginalBg = null;
        }
        // Clear any lingering highlight/scale left on recycled rows by ItemDragCallback.
        for (int i = 0; i < recycler.getChildCount(); i++) {
            View child = recycler.getChildAt(i);
            if (child.getElevation() != 0f) child.setElevation(0f);
            if (child.getScaleX() != 1f) {
                child.setScaleX(1f);
                child.setScaleY(1f);
            }
        }
        if (active) wiggleChildren();
    }

    private void start(View initialChild, Object initialItem) {
        active = true;
        wiggleChildren();
        if (modeHost != null) modeHost.onModeStarted(initialChild, initialItem);
    }

    private void stop() {
        if (!active) return;
        active = false;
        for (ObjectAnimator animator : wiggles) animator.cancel();
        wiggles.clear();
        for (int i = 0; i < recycler.getChildCount(); i++) {
            View child = recycler.getChildAt(i);
            child.animate().rotation(0f).scaleX(1f).scaleY(1f).setDuration(140).start();
            child.setElevation(0f);
            child.setTag(TAG_WIGGLE, null);
        }
        if (modeHost != null) modeHost.onModeStopped();
    }

    private void wiggleChildren() {
        for (int i = 0; i < recycler.getChildCount(); i++) {
            View child = recycler.getChildAt(i);
            if (dragging && child == draggedView) continue;
            Object running = child.getTag(TAG_WIGGLE);
            if (!isMovable(child)) {
                // A row reused for one that does not move (a suggested track) keeps no wiggle of its former self.
                if (running instanceof ObjectAnimator) {
                    ((ObjectAnimator) running).cancel();
                    wiggles.remove(running);
                    child.setTag(TAG_WIGGLE, null);
                }
                child.setRotation(0);
                continue;
            }
            if (running instanceof ObjectAnimator && ((ObjectAnimator) running).isRunning()) continue;
            float angle = (i % 2 == 0) ? 0.8f : -0.8f;
            ObjectAnimator animator = ObjectAnimator.ofFloat(child, View.ROTATION, -angle, angle);
            animator.setDuration(120 + (i % 3) * 15L);
            animator.setRepeatMode(ValueAnimator.REVERSE);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.start();
            child.setTag(TAG_WIGGLE, animator);
            wiggles.add(animator);
        }
    }
}
