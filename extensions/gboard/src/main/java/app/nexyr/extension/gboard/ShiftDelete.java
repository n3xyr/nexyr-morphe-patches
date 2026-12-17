package app.nexyr.extension.gboard;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.InputConnection;

import java.lang.ref.WeakReference;

/**
 * Shift + delete deletes a word: while a finger holds Shift on the letters keyboard, pressing
 * delete deletes the word before the cursor (or the selection) instead of one letter, and keeps
 * deleting words while held.
 *
 * Gboard gets Shift only once another key than delete goes down, or when Shift is lifted (a tap):
 * when Shift only served to delete words, Gboard never sees it and its Shift stays as it was.
 * The delete finger is never given to Gboard.
 */
@SuppressWarnings("unused")
public final class ShiftDelete {
    private static final String TAG = "NexyrShiftDelete";
    private static final long REPEAT_DELAY_MS = 400;
    private static final long REPEAT_INTERVAL_MS = 150;
    /** Characters looked at before the cursor to find the word. */
    private static final int LOOK_BEHIND = 256;
    private static final String[] SHIFT_KEYS = {"key_pos_shift", "key_pos_shift_right"};

    /** The finger on Shift, not given to Gboard yet, or -1. */
    private static int heldShiftId = -1;
    /** Shift served to delete words: Gboard will not get it, unless another key goes down. */
    private static boolean shiftUsed;
    private static int deletePointerId = -1;

    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static WeakReference<View> repeatView = new WeakReference<>(null);
    private static final Runnable repeat = new Runnable() {
        @Override
        public void run() {
            View view = repeatView.get();
            if (deletePointerId == -1 || view == null) return;
            deleteWord();
            handler.postDelayed(this, REPEAT_INTERVAL_MS);
        }
    };

    private ShiftDelete() {
    }

    /** 1 once the patch is applied. */
    static int applied() {
        return 0;
    }

    static boolean enabled() {
        return applied() != 0 && NexyrSettings.getBool(NexyrSettings.SHIFT_DELETE, true);
    }

    /**
     * Patched at the start of the keyboard views' touch dispatch. Returns the event the keyboard
     * should get: the same one, a copy without some fingers, or null to skip it.
     */
    public static MotionEvent onKeyboardTouch(View keyboard, MotionEvent event) {
        if (Touches.injecting || keyboard == null || event == null) return event;
        try {
            NexyrSettings.from(keyboard);
            return touch(keyboard, event);
        } catch (Throwable t) {
            Log.e(TAG, "touch failed", t);
            reset();
            return event;
        }
    }

    private static MotionEvent touch(View keyboard, MotionEvent event) {
        int action = event.getActionMasked();
        int index = event.getActionIndex();
        if (action == MotionEvent.ACTION_DOWN) reset();
        if (heldShiftId == -1 && deletePointerId == -1 && !enabled()) return event;

        if (Touches.goesDown(event)) {
            int id = event.getPointerId(index);
            float x = event.getRawX(index);
            float y = event.getRawY(index);
            if (heldShiftId == -1 && Touches.keyAt(keyboard, x, y, SHIFT_KEYS) != null) {
                // Held back until we know what Shift is for.
                heldShiftId = id;
                shiftUsed = false;
                return Touches.remove(event, id);
            }
            if (heldShiftId != -1 && deletePointerId == -1 && Touches.keyAt(keyboard, x, y, "key_pos_del") != null) {
                deletePointerId = id;
                shiftUsed = true;
                Log.d(TAG, "Shift + delete: deleting a word");
                deleteWord();
                repeatView = new WeakReference<>(keyboard);
                handler.postDelayed(repeat, REPEAT_DELAY_MS);
            } else if (heldShiftId != -1 && id != deletePointerId) {
                // Another key with Shift: Gboard gets Shift first, as if it had seen it all along.
                giveShift(keyboard, event);
            }
        }

        MotionEvent out = event;
        if (deletePointerId != -1) {
            boolean lifted = Touches.lifts(out, deletePointerId) || out.findPointerIndex(deletePointerId) < 0;
            out = Touches.remove(out, deletePointerId);
            if (lifted) stopDeleting();
        }
        if (out != null && heldShiftId != -1) {
            if (Touches.lifts(out, heldShiftId)) {
                int id = heldShiftId;
                if (!shiftUsed) {
                    // A tap on Shift: Gboard gets it whole.
                    giveShift(keyboard, out);
                    return out;
                }
                heldShiftId = -1;
                out = Touches.remove(out, id);
            } else {
                out = Touches.remove(out, heldShiftId);
            }
        }
        return out;
    }

    /** Gboard gets the Shift finger going down now, before event. */
    private static void giveShift(View keyboard, MotionEvent event) {
        int id = heldShiftId;
        heldShiftId = -1;
        shiftUsed = false;
        MotionEvent down = Touches.only(event, id, MotionEvent.ACTION_DOWN);
        if (down != null) Touches.inject(keyboard, down);
    }

    private static void stopDeleting() {
        deletePointerId = -1;
        handler.removeCallbacks(repeat);
    }

    private static void reset() {
        stopDeleting();
        heldShiftId = -1;
        shiftUsed = false;
    }

    private static void deleteWord() {
        InputConnection ic = NexyrSettings.connection();
        if (ic == null) return;
        ic.beginBatchEdit();
        try {
            ic.finishComposingText();
            CharSequence selected = ic.getSelectedText(0);
            if (selected != null && selected.length() > 0) {
                ic.commitText("", 1);
                return;
            }
            int length = wordLength(ic.getTextBeforeCursor(LOOK_BEHIND, 0));
            if (length > 0) ic.deleteSurroundingText(length, 0);
        } finally {
            ic.endBatchEdit();
        }
    }

    /**
     * Length of what Ctrl + Backspace deletes at the end of text: the spaces before the cursor, then
     * the word before them (letters, digits, '_'), or else a run of the same other character.
     */
    static int wordLength(CharSequence text) {
        if (text == null) return 0;
        int end = text.length();
        int i = end;
        while (i > 0 && Character.isWhitespace(Character.codePointBefore(text, i)) && text.charAt(i - 1) != '\n') {
            i -= Character.charCount(Character.codePointBefore(text, i));
        }
        if (i == 0) return end;
        int last = Character.codePointBefore(text, i);
        if (last == '\n') {
            // A line break alone, when nothing but spaces follows it.
            return i == end ? 1 : end - i;
        }
        if (isWordChar(last)) {
            while (i > 0 && isWordChar(Character.codePointBefore(text, i))) {
                i -= Character.charCount(Character.codePointBefore(text, i));
            }
        } else {
            while (i > 0 && Character.codePointBefore(text, i) == last) {
                i -= Character.charCount(last);
            }
        }
        return end - i;
    }

    private static boolean isWordChar(int c) {
        return Character.isLetterOrDigit(c) || c == '_' || Character.getType(c) == Character.NON_SPACING_MARK;
    }
}
