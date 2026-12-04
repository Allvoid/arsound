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
public final class DragReorder implements SelectionController {
    private static final int TAG_WIGGLE = 0x7f_ad_50_01;
    static final int TAG_MULTISELECT_INSTALLED = 0x7f_ad_50_21;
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
    private boolean reportedAdapterError;
    private View draggedView;
    private Drawable draggedOriginalBg;
    private float downX;
    private float downY;
    private View downChild;
    private Object downItem;
    private boolean suppressGesture;
    private boolean scrolled;
    private ViewTreeObserver.OnGlobalLayoutListener layoutListener;
    private ViewTreeObserver.OnPreDrawListener dragCleanupListener;
    private final List<ObjectAnimator> wiggles = new ArrayList<>();
    private final GestureDetector gestures;
    /** {@code UniflowAdapter.h}, resolved before a touch listener is installed. */
    private Field itemsField;
    private Method notifyMoved;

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
                View child = downChild;
                if (dragging || scrolled || child == null || !recycler.isShown()) return;
                Object item = itemForView(child);
                if (item != downItem || item == null) return;
                suppressGesture = true;
                UniversalMultiSelect.cancelChildTouch(recycler, child, event);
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
    @Override
    public void exitMode() {
        finishDrag();
        stop();
    }

    /** Returns the adapter item currently bound to {@code child}, or null. */
    @Override
    public Object itemForView(View child) {
        return child == null || child.getParent() != recycler ? null : itemAt(position(child));
    }

    @Override
    public List<Object> selectableItems() {
        return movableItems();
    }

    /** Snapshot of all movable adapter items in current order. */
    List<Object> movableItems() {
        List<Object> result = new ArrayList<>();
        try {
            for (Object item : items()) {
                if (item != null && movable.test(item)) result.add(item);
            }
        } catch (Exception ex) {
            reportAdapterError(ex);
        }
        return result;
    }

    public void install() throws Exception {
        Object previous = recycler.getTag(TAG_MULTISELECT_INSTALLED);
        if (previous instanceof DragReorder) return;
        Class<?> adapterType = Class.forName("com.soundcloud.android.uniflow.android.UniflowAdapter", false, loader);
        itemsField = adapterType.getDeclaredField(ITEMS_FIELD);
        itemsField.setAccessible(true);
        notifyMoved = adapterType.getMethod(NOTIFY_MOVED_METHOD, int.class, int.class);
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
            if (method.getName().equals("onTouchEvent")) {
                MotionEvent event = (MotionEvent) args[0];
                if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                    clearGesture();
                }
                return null;
            }
            if (method.getName().equals("d") && Boolean.TRUE.equals(args[0])) scrolled = true;
            return defaultValue(method);
        });
        Field listeners = recyclerType.getDeclaredField("o0");
        listeners.setAccessible(true);
        //noinspection unchecked
        ((List<Object>) listeners.get(recycler)).add(0, listener);
        if (previous instanceof UniversalMultiSelect) ((UniversalMultiSelect) previous).exitMode();
        recycler.setTag(TAG_MULTISELECT_INSTALLED, this);

        // The observer of an attached view belongs to the whole window and keeps its listeners until the
        // window is gone, so this one is taken off when the list detaches (and put back if it returns).
        layoutListener = () -> {
            if (active) {
                if (modeHost == null) wiggleChildren();
                else modeHost.onLayoutUpdated();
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
                clearGesture();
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
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                if (dragging) finishDrag();
                clearGesture();
                downX = event.getX();
                downY = event.getY();
                downChild = childUnder(downX, downY);
                Object item = itemForView(downChild);
                if (item != null && movable.test(item)) downItem = item;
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
        if (!dragging) gestures.onTouchEvent(event);
        if (action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL) return suppressGesture && !dragging;

        boolean consumed = suppressGesture && !dragging;
        if (dragging) {
            finishDrag();
        } else if (active && !consumed && action == MotionEvent.ACTION_UP) {
            if (modeHost != null && downItem != null) {
                if (!scrolled && downChild == childUnder(event.getX(), event.getY()) && downItem == itemForView(downChild)) {
                    modeHost.onRowTapped(downChild, downItem);
                }
                consumed = true;
            } else if (modeHost == null && !scrolled
                    && event.getEventTime() - event.getDownTime() < ViewConfiguration.getLongPressTimeout()) {
                stop();
                consumed = true;
            }
        }
        clearGesture();
        return consumed;
    }

    private void clearGesture() {
        downChild = null;
        downItem = null;
        suppressGesture = false;
    }

    private Object itemAt(int position) {
        try {
            List<Object> items = items();
            return position >= 0 && position < items.size() ? items.get(position) : null;
        } catch (Exception ex) {
            reportAdapterError(ex);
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
            reportAdapterError(ex);
            return -1;
        }
    }

    private Object adapter() throws Exception {
        return recycler.getClass().getMethod("getAdapter").invoke(recycler);
    }

    private List<Object> items() throws Exception {
        Object adapter = adapter();
        //noinspection unchecked
        return (List<Object>) itemsField.get(adapter);
    }

    private boolean isMovableAt(int position) {
        try {
            List<Object> items = items();
            return position >= 0 && position < items.size() && movable.test(items.get(position));
        } catch (Exception ex) {
            reportAdapterError(ex);
            return false;
        }
    }

    private void reportAdapterError(Exception error) {
        if (reportedAdapterError) return;
        reportedAdapterError = true;
        Logger.printException(() -> "Playlist reorder could not read the current row", error);
    }

    private boolean isMovable(View child) {
        return isMovableAt(position(child));
    }

    private boolean canMove(int from, int to) {
        try {
            List<Object> rows = items();
            if (from < 0 || from >= rows.size() || to < 0 || to >= rows.size()) return false;
            Object picked = rows.get(from);
            Object target = rows.get(to);
            if (!movable.test(picked) || !movable.test(target)) return false;
            allowedMoves.put(moveKey(from, to), new PendingMove(picked, target));
            return true;
        } catch (Exception ex) {
            reportAdapterError(ex);
            return false;
        }
    }

    // The adapter may replace the list between the check and the move. Match the row objects by
    // identity so that two occurrences of the same track cannot be mistaken for each other.
    private final java.util.Map<Long, PendingMove> allowedMoves = new java.util.HashMap<>();

    private static long moveKey(int from, int to) {
        return ((long) from << 32) | (to & 0xFFFFFFFFL);
    }

    private static final class PendingMove {
        final Object picked;
        final Object target;

        PendingMove(Object picked, Object target) {
            this.picked = picked;
            this.target = target;
        }
    }

    private static int rowIndex(List<Object> rows, Object item, int hint) {
        if (hint >= 0 && hint < rows.size() && rows.get(hint) == item) return hint;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i) == item) return i;
        }
        return -1;
    }

    /**
     * Moves exactly what the list reports: the adapter positions of the dragged and the target rows.
     * The data and the notification must always match, otherwise RecyclerView crashes with
     * "Inconsistency detected" on the next layout.
     */
    private void move(int from, int to) {
        try {
            List<Object> items = items();
            PendingMove move = allowedMoves.get(moveKey(from, to));
            allowedMoves.clear();
            if (move == null) return;
            int currentFrom = rowIndex(items, move.picked, from);
            int currentTo = rowIndex(items, move.target, to);
            if (currentFrom < 0 || currentTo < 0 || currentFrom == currentTo) return;
            items.add(currentTo, items.remove(currentFrom));
            try {
                notifyMoved.invoke(adapter(), currentFrom, currentTo);
            } catch (Exception ex) {
                items.add(currentFrom, items.remove(currentTo));
                reportAdapterError(ex);
                return;
            }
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
        allowedMoves.clear();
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
        if (active && modeHost == null) wiggleChildren();
    }

    private void start(View initialChild, Object initialItem) {
        active = true;
        if (modeHost == null) wiggleChildren();
        else modeHost.onModeStarted(initialChild, initialItem);
    }

    private void stop() {
        if (!active) return;
        active = false;
        for (ObjectAnimator animator : wiggles) animator.cancel();
        wiggles.clear();
        for (int i = 0; i < recycler.getChildCount(); i++) {
            View child = recycler.getChildAt(i);
            if (child.getTag(TAG_WIGGLE) != null) {
                child.setRotation(0f);
                child.setTag(TAG_WIGGLE, null);
            }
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
