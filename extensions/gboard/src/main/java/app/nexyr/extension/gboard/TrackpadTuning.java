package app.nexyr.extension.gboard;

import android.content.res.Resources;
import android.graphics.PointF;
import android.util.DisplayMetrics;
import android.view.MotionEvent;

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
     * Finger travel, in mm, that opens the trackpad from a swipe on the space bar (or delete, arrows),
     * with no waiting time. 0: Gboard's own rule (keep moving for about 150 ms).
     */
    private static int activationDistanceMm() {
        return 0;
    }

    /** Patched at the start of Gboard's factory for double flags. */
    public static double doubleFlag(String name, double value) {
        if (name == null || !name.startsWith("free_cursor_")) return value;
        switch (name) {
            case "free_cursor_horizontal_distance_mm_per_step":
            case "free_cursor_vertical_distance_mm_per_step": {
                int speed = speedPercent();
                return speed > 0 ? value * 100.0 / speed : value;
            }
            case "free_cursor_horizontal_distance_mm_for_first_step":
            case "free_cursor_vertical_distance_mm_for_first_step":
                return value * startPercent() / 100.0;
            default:
                return value;
        }
    }

    /** Patched at the start of Gboard's factory for long flags. */
    public static long longFlag(String name, long value) {
        if (name == null || !name.startsWith("free_cursor_trigger_maintenance_duration")) return value;
        // The swipe's waiting time (base, extra per recent tap, extra cap): none when distance decides.
        return activationDistanceMm() > 0 ? 0 : value;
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
