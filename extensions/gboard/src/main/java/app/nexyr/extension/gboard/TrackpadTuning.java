package app.nexyr.extension.gboard;

import android.content.res.Resources;
import android.graphics.PointF;
import android.util.DisplayMetrics;
import android.view.MotionEvent;
import android.util.Log;
import android.view.View;

/**
 * Trackpad sensitivity: changes the defaults of Gboard's trackpad flags as Gboard defines them, and
 * opens the trackpad from a swipe by distance instead of time. The patch replaces the *Percent and
 * activationDistanceMm methods with the values picked in its options.
 */
@SuppressWarnings("unused")
public final class TrackpadTuning {
    private TrackpadTuning() {
    }

    /** Cursor speed, in percent of Gboard's: the finger moves farther for each cursor step below 100. */
    private static int speedPercent() {
        return 100;
    }

    /** Finger travel before the cursor starts moving, in percent of Gboard's. */
    private static int startPercent() {
        return 100;
    }

    /**
     * 1: the cursor follows the finger: same speed whatever the finger's, no movement lost between
     * steps, diagonal moves kept, no snapping at word ends, a thin edge area.
     */
    private static int linear() {
        return 0;
    }

    /** Finger travel for one cursor step, in pixels, as the factory gave it (0: not known yet). */
    private static float stepPxX;
    private static float stepPxY;

    /**
     * Finger travel, in mm, that opens the trackpad from a swipe on the space bar (or delete, arrows),
     * with no waiting time. 0: Gboard's own rule (keep moving for about 150 ms).
     */
    private static int activationDistanceMm() {
        return 0;
    }

    /** 1: a swipe from any key but Shift opens the trackpad, not only from the space bar and arrows. */
    private static int anyKey() {
        return 0;
    }

    /**
     * Patched after the swipe trigger checks the key the finger went down on: whether a swipe from it
     * opens the trackpad. Shift stays out, to be held while the other finger swipes.
     */
    public static boolean startKey(boolean gboardAllows, View key) {
        if (gboardAllows) return true;
        try {
            if (anyKey() == 0 || key == null) return false;
            String name = key.getId() == View.NO_ID ? "no id" : key.getResources().getResourceEntryName(key.getId());
            boolean shift = name != null && name.contains("shift");
            Log.d(TrackpadShiftSelect.TAG, "swipe start key " + name + (shift ? ": not a start key" : ""));
            return !shift;
        } catch (Throwable t) {
            return true;
        }
    }

    /** Patched at the start of Gboard's factory for double flags. */
    public static double doubleFlag(String name, double value) {
        if (name == null || !name.startsWith("free_cursor_")) return value;
        boolean linear = linear() != 0;
        switch (name) {
            case "free_cursor_horizontal_distance_mm_per_step":
            case "free_cursor_vertical_distance_mm_per_step":
                value = perStep(value);
                if (name.startsWith("free_cursor_horizontal")) stepPxX = mmToPx(value);
                else stepPxY = mmToPx(value);
                return value;
            case "free_cursor_horizontal_distance_mm_for_first_step":
            case "free_cursor_vertical_distance_mm_for_first_step":
                // Linear: the first step as long as the others, scaled by the start distance.
                return (linear ? perStep(value) : value) * startPercent() / 100.0;
            case "free_cursor_advanced_max_speed_factor":
                return linear ? 1.0 : value; // 1: no acceleration.
            case "free_cursor_horizontal_move_decay_factor":
            case "free_cursor_vertical_move_decay_factor":
                return linear ? 0.0 : value; // 0: movement short of a step is kept, not faded.
            case "free_cursor_vertical_move_reduction_angle_degrees":
                return linear ? 0.0 : value; // 0: a diagonal move also moves the cursor up or down.
            case "free_cursor_screen_edge_area_thickness_mm":
                return linear ? Math.min(value, 3.0) : value; // The cursor scrolls by itself only at the edge.
            default:
                return value;
        }
    }

    private static double perStep(double value) {
        int speed = speedPercent();
        return speed > 0 ? value * 100.0 / speed : value;
    }

    private static float mmToPx(double mm) {
        DisplayMetrics metrics = Resources.getSystem().getDisplayMetrics();
        return (float) (mm * metrics.xdpi / 25.4);
    }

    /** Patched at the start of Gboard's factory for long flags. */
    public static long longFlag(String name, long value) {
        if (name == null || !name.startsWith("free_cursor_")) return value;
        if (name.startsWith("free_cursor_trigger_maintenance_duration")) {
            // The swipe's waiting time (base, extra per recent tap, extra cap): none when distance decides.
            return activationDistanceMm() > 0 ? 0 : value;
        }
        if (name.equals("free_cursor_horizontal_snap_count")) {
            return linear() != 0 ? 0 : value; // 0: no stop at word ends.
        }
        return value;
    }

    /**
     * Patched where the trackpad moved the cursor by steps along an axis: Gboard drops the finger's
     * movement left over after these steps. Returns what the next move starts from: that leftover
     * when linear, else 0 as Gboard does.
     */
    public static float leftoverX(float moved, int steps) {
        return leftover(moved, steps, stepPxX);
    }

    public static float leftoverY(float moved, int steps) {
        return leftover(moved, steps, stepPxY);
    }

    private static float leftover(float moved, int steps, float stepPx) {
        if (linear() == 0 || stepPx <= 0) return 0f;
        float left = moved - steps * stepPx;
        // Never more than one step either way (a step Gboard skipped, at the edge, is not owed).
        return Math.max(-stepPx, Math.min(stepPx, left));
    }

    /**
     * Patched at the start of the swipe trigger's idle state. Gboard arms the trigger only for the
     * first finger down (ACTION_DOWN); a finger that lands on the space bar while another one already
     * holds Shift comes as ACTION_POINTER_DOWN: it gets the same, as a DOWN of that finger alone.
     */
    public static MotionEvent triggerDownEvent(MotionEvent event) {
        try {
            if (event != null && event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) {
                Log.d(TrackpadShiftSelect.TAG, "swipe trigger: " + TrackpadShiftSelect.describe(event));
                return onlyPointer(event, event.getActionIndex(), MotionEvent.ACTION_DOWN);
            }
        } catch (Throwable ignored) {
        }
        return event;
    }

    /**
     * Patched at the start of the armed swipe trigger. It reads the finger it follows at the
     * action index, which is that finger only when it is alone: with another finger down, it gets
     * the event of its finger alone.
     */
    public static MotionEvent triggerEvent(MotionEvent event, int pointerId) {
        try {
            if (event == null || event.getPointerCount() < 2) return event;
            int index = event.findPointerIndex(pointerId);
            if (index < 0) return event;
            int action = event.getActionMasked();
            boolean ownAction = event.getActionIndex() == index;
            int single;
            if (action == MotionEvent.ACTION_CANCEL) {
                single = MotionEvent.ACTION_CANCEL;
            } else if (ownAction && (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP)) {
                single = MotionEvent.ACTION_UP;
            } else if (ownAction && (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_DOWN)) {
                single = MotionEvent.ACTION_DOWN;
            } else {
                single = MotionEvent.ACTION_MOVE;
            }
            return onlyPointer(event, index, single);
        } catch (Throwable t) {
            return event;
        }
    }

    private static MotionEvent onlyPointer(MotionEvent event, int index, int action) {
        return TrackpadShiftSelect.copy(event, new int[] {index}, action);
    }

    /**
     * Patched at the start of the swipe trigger's touch handling: true while the finger, since it
     * went down at start, has not gone the activation distance (the trigger then waits).
     */
    public static boolean swipeTooShort(PointF start, MotionEvent event) {
        try {
            int mm = activationDistanceMm();
            if (mm <= 0 || start == null || event == null) return false;
            if (event.getActionMasked() != MotionEvent.ACTION_MOVE) return false;
            int index = event.getActionIndex();
            float dx = event.getX(index) - start.x;
            float dy = event.getY(index) - start.y;
            DisplayMetrics metrics = Resources.getSystem().getDisplayMetrics();
            float pxPerMm = (metrics.xdpi > 0 ? metrics.xdpi : metrics.densityDpi) / 25.4f;
            return Math.hypot(dx, dy) < mm * pxPerMm;
        } catch (Throwable t) {
            return false;
        }
    }
}
