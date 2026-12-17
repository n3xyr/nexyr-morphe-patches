package app.nexyr.extension.gboard;

import android.content.Context;
import android.content.ContextWrapper;
import android.inputmethodservice.InputMethodService;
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
 * The delete finger is taken out of the keyboard's touches, so Gboard deletes nothing itself, and
 * Shift's release then reaches Gboard as a cancel, not a tap on Shift (an uppercase letter next).
 */
@SuppressWarnings("unused")
public final class ShiftDelete {
    private static final String TAG = "NexyrShiftDelete";
    private static final long REPEAT_DELAY_MS = 400;
    private static final long REPEAT_INTERVAL_MS = 150;
    /** Characters looked at before the cursor to find the word. */
    private static final int LOOK_BEHIND = 256;

    private static int shiftPointerId = -1;
    private static int deletePointerId = -1;
    /** Shift was held to delete words: its release is not a tap on Shift. */
    private static boolean shiftUsed;

    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static WeakReference<View> repeatView = new WeakReference<>(null);
    private static final Runnable repeat = new Runnable() {
        @Override
        public void run() {
            View view = repeatView.get();
            if (deletePointerId == -1 || view == null) return;
            deleteWord(view);
            handler.postDelayed(this, REPEAT_INTERVAL_MS);
        }
    };

    private ShiftDelete() {
    }

    /**
     * Patched at the start of the keyboard views' touch dispatch. Returns the event the keyboard
     * should get: the same one, a copy without the delete finger, or null to skip it.
     */
    public static MotionEvent onKeyboardTouch(View keyboard, MotionEvent event) {
        try {
            return touch(keyboard, event);
        } catch (Throwable t) {
            Log.e(TAG, "touch failed", t);
            reset();
            return event;
        }
    }

    private static MotionEvent touch(View keyboard, MotionEvent event) {
        if (keyboard == null || event == null) return event;
        int action = event.getActionMasked();
        int index = event.getActionIndex();
        if (action == MotionEvent.ACTION_DOWN) reset();

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            String key = keyAt(keyboard, event.getRawX(index), event.getRawY(index));
            int id = event.getPointerId(index);
            if ("key_pos_shift".equals(key) || "key_pos_shift_right".equals(key)) {
                shiftPointerId = id;
                shiftUsed = false;
            } else if ("key_pos_del".equals(key) && deletePointerId == -1
                    && shiftPointerId != -1 && event.findPointerIndex(shiftPointerId) >= 0) {
                deletePointerId = id;
                shiftUsed = true;
                Log.d(TAG, "Shift + delete: deleting a word");
                deleteWord(keyboard);
                repeatView = new WeakReference<>(keyboard);
                handler.postDelayed(repeat, REPEAT_DELAY_MS);
            }
        }

        MotionEvent out = event;
        if (deletePointerId != -1) {
            int deleteIndex = event.findPointerIndex(deletePointerId);
            if (deleteIndex < 0) {
                stopDeleting();
            } else {
                boolean lifted = action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP
                        || (action == MotionEvent.ACTION_POINTER_UP && index == deleteIndex);
                out = withoutDelete(event, deleteIndex);
                if (lifted) stopDeleting();
            }
        }

        if (out != null && shiftPointerId != -1) {
            int shiftIndex = out.findPointerIndex(shiftPointerId);
            int outAction = out.getActionMasked();
            boolean shiftLifted = shiftIndex >= 0 && (outAction == MotionEvent.ACTION_UP
                    || outAction == MotionEvent.ACTION_CANCEL
                    || (outAction == MotionEvent.ACTION_POINTER_UP && out.getActionIndex() == shiftIndex));
            if (shiftLifted) {
                if (shiftUsed && outAction == MotionEvent.ACTION_UP) {
                    int[] all = new int[out.getPointerCount()];
                    for (int i = 0; i < all.length; i++) all[i] = i;
                    out = TrackpadShiftSelect.copy(out, all, MotionEvent.ACTION_CANCEL);
                }
                shiftPointerId = -1;
                shiftUsed = false;
            }
        }
        return out;
    }

    /** The event without the delete finger, as the rest of the keyboard should see it. */
    private static MotionEvent withoutDelete(MotionEvent event, int deleteIndex) {
        int others = event.getPointerCount() - 1;
        if (others == 0) return null;
        int action = event.getActionMasked();
        int index = event.getActionIndex();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                if (index == deleteIndex) return TrackpadShiftSelect.without(event, deletePointerId, MotionEvent.ACTION_MOVE, -1);
                return others == 1
                        ? TrackpadShiftSelect.without(event, deletePointerId, MotionEvent.ACTION_DOWN, -1)
                        : TrackpadShiftSelect.without(event, deletePointerId, MotionEvent.ACTION_POINTER_DOWN, index);
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                if (index == deleteIndex) return TrackpadShiftSelect.without(event, deletePointerId, MotionEvent.ACTION_MOVE, -1);
                return others == 1
                        ? TrackpadShiftSelect.without(event, deletePointerId, MotionEvent.ACTION_UP, -1)
                        : TrackpadShiftSelect.without(event, deletePointerId, MotionEvent.ACTION_POINTER_UP, index);
            case MotionEvent.ACTION_CANCEL:
                return TrackpadShiftSelect.without(event, deletePointerId, MotionEvent.ACTION_CANCEL, -1);
            default:
                return TrackpadShiftSelect.without(event, deletePointerId, action, -1);
        }
    }

    private static void stopDeleting() {
        deletePointerId = -1;
        handler.removeCallbacks(repeat);
    }

    private static void reset() {
        stopDeleting();
        shiftPointerId = -1;
        shiftUsed = false;
    }

    /** The name of the Shift or delete key under the screen point, or null. */
    private static String keyAt(View keyboard, float rawX, float rawY) {
        for (String name : new String[] {"key_pos_shift", "key_pos_shift_right", "key_pos_del"}) {
            View key = findKey(keyboard, name);
            if (key == null || !key.isShown() || key.getWidth() == 0) continue;
            int[] location = new int[2];
            key.getLocationOnScreen(location);
            if (rawX >= location[0] && rawX < location[0] + key.getWidth()
                    && rawY >= location[1] && rawY < location[1] + key.getHeight()) {
                return name;
            }
        }
        return null;
    }

    private static View findKey(View keyboard, String name) {
        Context context = keyboard.getContext();
        int id = context.getResources().getIdentifier(name, "id", context.getPackageName());
        if (id == 0) id = context.getResources().getIdentifier(name, "id", "com.google.android.inputmethod.latin");
        return id == 0 ? null : keyboard.findViewById(id);
    }

    private static void deleteWord(View keyboard) {
        InputConnection ic = inputConnection(keyboard);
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

    private static InputConnection inputConnection(View view) {
        for (Context c = view.getContext(); c instanceof ContextWrapper; c = ((ContextWrapper) c).getBaseContext()) {
            if (c instanceof InputMethodService) return ((InputMethodService) c).getCurrentInputConnection();
        }
        return null;
    }
}
