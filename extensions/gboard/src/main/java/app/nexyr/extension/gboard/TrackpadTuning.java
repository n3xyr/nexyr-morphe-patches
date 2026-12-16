package app.nexyr.extension.gboard;

/**
 * Trackpad sensitivity: changes the defaults of Gboard's trackpad flags as Gboard defines them.
 * The patch replaces speedPercent and startPercent with the values picked in its options.
 */
@SuppressWarnings("unused")
public final class TrackpadTuning {
    private TrackpadTuning() {
    }

    /** Cursor speed, in percent of Gboard's: the finger moves farther for each cursor step below 100. */
    private static int speedPercent() {
        return 100;
    }

    /** Finger travel before the cursor starts moving and before a swipe opens the trackpad, in percent of Gboard's. */
    private static int startPercent() {
        return 100;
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
        if ("free_cursor_trigger_maintenance_duration_millisec".equals(name)) {
            return value * startPercent() / 100;
        }
        return value;
    }
}
