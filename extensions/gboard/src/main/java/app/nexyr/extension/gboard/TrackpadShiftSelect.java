package app.nexyr.extension.gboard;

import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Hold Shift with one finger while the other moves the cursor on Gboard's trackpad to select text.
 *
 * Gboard's trackpad (FreeCursorKeyboard) already selects text in its own "Select" mode: it sends a
 * shift key down to the app and every arrow key it sends after that extends the selection. The
 * patch gives FreeCursorKeyboard the {@link Host} interface to turn that mode on and off, and this
 * class drives it from a Shift key drawn over the trackpad.
 *
 * The trackpad moves the cursor by the average motion of all fingers down, so the finger on Shift
 * is taken out of every touch event before the trackpad sees it.
 */
@SuppressWarnings("unused")
public final class TrackpadShiftSelect {

    /** Added to FreeCursorKeyboard by the patch. */
    public interface Host {
        /** true: start Gboard's selection mode (shift down); false: end it (shift up). */
        void nexyrSetShiftSelecting(boolean selecting);
    }

    /** Tag of the trackpad body's background FrameLayout (the header's tags end in ".pseudo-header"). */
    private static final String BODY_TAG = ".keyboard-free-cursor-bg";
    private static final String LABEL_TAG = ".keyboard-free-cursor-label";

    private static final List<WeakReference<ShiftKeyView>> views = new ArrayList<>();

    /** Pointer id of the finger on Shift, or -1. */
    private static int shiftPointerId = -1;
    private static ShiftKeyView activeView;
    /** The trackpad just opened: a finger already down may be on Shift. */
    private static boolean adoptPending;

    private TrackpadShiftSelect() {
    }

    /** Patched at the start of FreeCursorKeyboard's view setup, for its header and body views. */
    public static void onKeyboardView(Object keyboard, View keyboardView) {
        try {
            if (!(keyboard instanceof Host) || keyboardView == null) return;
            View body = keyboardView.findViewWithTag(BODY_TAG);
            if (!(body instanceof FrameLayout)) return;
            FrameLayout frame = (FrameLayout) body;
            for (int i = 0; i < frame.getChildCount(); i++) {
                View child = frame.getChildAt(i);
                if (child instanceof ShiftKeyView) {
                    ((ShiftKeyView) child).host = (Host) keyboard;
                    return;
                }
            }
            ShiftKeyView shift = new ShiftKeyView(frame.getContext(), (Host) keyboard);
            View label = keyboardView.findViewWithTag(LABEL_TAG);
            if (label instanceof android.widget.TextView) {
                shift.setColor(((android.widget.TextView) label).getCurrentTextColor());
            }
            frame.addView(shift, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            synchronized (views) {
                views.add(new WeakReference<>(shift));
            }
        } catch (Throwable ignored) {
            // Never break the keyboard: without the Shift key the trackpad works as before.
        }
    }

    /** Patched at the start of FreeCursorKeyboard's activation (the trackpad opens). */
    public static void onTrackpadOpened() {
        releaseShift(false);
        // A finger may already be on Shift: pressed on the letters keyboard before the space bar.
        adoptPending = true;
    }

    /** Patched at the start of FreeCursorKeyboard's deactivation (the trackpad closes). */
    public static void onTrackpadClosed() {
        // Gboard ends its selection mode itself when the trackpad closes.
        releaseShift(false);
        adoptPending = false;
    }

    /**
     * Patched at the start of the trackpad's touch handlers. Returns the event the trackpad should
     * see: the same one, a copy without the finger on Shift, or null to skip it.
     */
    public static MotionEvent filterMotionEvent(MotionEvent event) {
        try {
            return filter(event);
        } catch (Throwable t) {
            return event;
        }
    }

    private static MotionEvent filter(MotionEvent event) {
        if (event == null) return null;
        int action = event.getActionMasked();
        int index = event.getActionIndex();

        if (shiftPointerId == -1 && adoptPending && event.getPointerCount() > 1) {
            adoptHeldShift(event, action, index);
        }

        if (shiftPointerId == -1) {
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                ShiftKeyView view = visibleViewAt(event.getRawX(index), event.getRawY(index), false);
                if (view != null) {
                    pressShift(view, event.getPointerId(index));
                    // The Shift finger going down is not a trackpad event.
                    return event.getPointerCount() > 1 ? without(event, shiftPointerId, MotionEvent.ACTION_MOVE, -1) : null;
                }
            }
            return event;
        }

        int shiftIndex = event.findPointerIndex(shiftPointerId);
        if (shiftIndex < 0) {
            // The stream lost our pointer (new gesture): let it through unchanged.
            releaseShift(true);
            return event;
        }
        int others = event.getPointerCount() - 1;

        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                if (index == shiftIndex) return others > 0 ? without(event, shiftPointerId, MotionEvent.ACTION_MOVE, -1) : null;
                // Another finger joins: for the trackpad it is the first one if Shift was alone.
                return others == 1
                        ? without(event, shiftPointerId, MotionEvent.ACTION_DOWN, -1)
                        : without(event, shiftPointerId, MotionEvent.ACTION_POINTER_DOWN, index);
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                if (index == shiftIndex) {
                    releaseShift(true);
                    return others > 0 ? without(event, shiftPointerId, MotionEvent.ACTION_MOVE, -1) : null;
                }
                return others == 1
                        ? without(event, shiftPointerId, MotionEvent.ACTION_UP, -1)
                        : without(event, shiftPointerId, MotionEvent.ACTION_POINTER_UP, index);
            case MotionEvent.ACTION_CANCEL:
                releaseShift(true);
                return others > 0 ? without(event, shiftPointerId, MotionEvent.ACTION_CANCEL, -1) : null;
            default: // MOVE and the rest
                return others > 0 ? without(event, shiftPointerId, action, -1) : null;
        }
    }

    /**
     * Shift held down on the letters keyboard before the trackpad opened: that finger is already in
     * the trackpad's touch events, without a DOWN of its own. Looked for once the Shift key is laid out.
     */
    private static void adoptHeldShift(MotionEvent event, int action, int index) {
        boolean ready = false;
        synchronized (views) {
            for (WeakReference<ShiftKeyView> ref : views) {
                ShiftKeyView view = ref.get();
                if (view != null && view.isAttachedToWindow() && view.isShown() && view.getWidth() > 0) ready = true;
            }
        }
        if (!ready) return; // Try again with the next event.
        adoptPending = false;
        boolean pointerChange = action != MotionEvent.ACTION_MOVE;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (pointerChange && i == index) continue;
            ShiftKeyView view = visibleViewAt(event.getRawX(i), event.getRawY(i), true);
            if (view != null) {
                pressShift(view, event.getPointerId(i));
                return;
            }
        }
    }

    private static void pressShift(ShiftKeyView view, int pointerId) {
        shiftPointerId = pointerId;
        activeView = view;
        view.setShiftPressed(true);
        if (view.host != null) view.host.nexyrSetShiftSelecting(true);
    }

    private static void releaseShift(boolean endSelectionMode) {
        ShiftKeyView view = activeView;
        activeView = null;
        if (shiftPointerId == -1) return;
        shiftPointerId = -1;
        if (view != null) {
            view.setShiftPressed(false);
            if (endSelectionMode && view.host != null) view.host.nexyrSetShiftSelecting(false);
        }
    }

    private static ShiftKeyView visibleViewAt(float rawX, float rawY, boolean lenient) {
        synchronized (views) {
            Iterator<WeakReference<ShiftKeyView>> it = views.iterator();
            while (it.hasNext()) {
                ShiftKeyView view = it.next().get();
                if (view == null) {
                    it.remove();
                    continue;
                }
                if (view.isAttachedToWindow() && view.isShown() && view.contains(rawX, rawY, lenient)) return view;
            }
        }
        return null;
    }

    /**
     * A copy of event without pointer removedId, as action. For POINTER_DOWN/UP, actionIndex is the
     * index in event of the pointer the action is about.
     */
    private static MotionEvent without(MotionEvent event, int removedId, int action, int actionIndex) {
        int count = event.getPointerCount();
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[count - 1];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count - 1];
        int newActionIndex = 0;
        int j = 0;
        for (int i = 0; i < count; i++) {
            if (event.getPointerId(i) == removedId) continue;
            if (i == actionIndex) newActionIndex = j;
            props[j] = new MotionEvent.PointerProperties();
            event.getPointerProperties(i, props[j]);
            coords[j] = new MotionEvent.PointerCoords();
            event.getPointerCoords(i, coords[j]);
            j++;
        }
        int fullAction = action;
        if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) {
            fullAction = action | (newActionIndex << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
        }
        // getPointerCoords gives the view's coordinates, which the trackpad reads with getX/getY.
        return MotionEvent.obtain(event.getDownTime(), event.getEventTime(), fullAction,
                count - 1, props, coords, event.getMetaState(), event.getButtonState(),
                event.getXPrecision(), event.getYPrecision(), event.getDeviceId(), event.getEdgeFlags(),
                event.getSource(), event.getFlags());
    }
}
