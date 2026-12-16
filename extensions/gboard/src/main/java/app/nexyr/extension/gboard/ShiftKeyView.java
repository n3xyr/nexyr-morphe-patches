package app.nexyr.extension.gboard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * The Shift key drawn over Gboard's trackpad, where Shift sits on the letters keyboard: left end
 * of the third of four rows, one and a half keys wide. It covers the whole trackpad but only draws
 * the key, and never takes touches: TrackpadShiftSelect reads them from the trackpad's own handler.
 */
final class ShiftKeyView extends View {
    private static final float ROWS = 4f;
    private static final float KEYS_PER_ROW = 10f;
    private static final float WIDTH_IN_KEYS = 1.5f;

    TrackpadShiftSelect.Host host;

    private final float density;
    private final Paint keyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF key = new RectF();
    private final Path arrow = new Path();
    private final int[] location = new int[2];
    private int color = Color.WHITE;
    private boolean shiftPressed;

    ShiftKeyView(Context context, TrackpadShiftSelect.Host host) {
        super(context);
        this.host = host;
        density = context.getResources().getDisplayMetrics().density;
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        arrowPaint.setStrokeJoin(Paint.Join.ROUND);
        arrowPaint.setStrokeWidth(1.8f * density);
        updatePaints();
    }

    void setColor(int color) {
        this.color = color;
        updatePaints();
        invalidate();
    }

    void setShiftPressed(boolean pressed) {
        if (shiftPressed == pressed) return;
        shiftPressed = pressed;
        updatePaints();
        invalidate();
    }

    /** Whether the screen point is on the key. */
    boolean contains(float rawX, float rawY) {
        computeKey();
        getLocationOnScreen(location);
        float sx = getWidth() == 0 ? 1f : getScaleX();
        float sy = getHeight() == 0 ? 1f : getScaleY();
        float x = (rawX - location[0]) / sx;
        float y = (rawY - location[1]) / sy;
        return key.contains(x, y);
    }

    private void updatePaints() {
        int rgb = color & 0x00FFFFFF;
        keyPaint.setColor((shiftPressed ? 0x55000000 : 0x22000000) | rgb);
        arrowPaint.setColor(0xFF000000 | rgb);
        arrowPaint.setStyle(shiftPressed ? Paint.Style.FILL_AND_STROKE : Paint.Style.STROKE);
    }

    private void computeKey() {
        float w = getWidth();
        float h = getHeight();
        float rowHeight = h / ROWS;
        float gap = 3f * density;
        key.set(gap, 2 * rowHeight + gap, w * WIDTH_IN_KEYS / KEYS_PER_ROW - gap, 3 * rowHeight - gap);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        computeKey();
        if (key.width() <= 0 || key.height() <= 0) return;
        float radius = 8f * density;
        canvas.drawRoundRect(key, radius, radius, keyPaint);

        // Shift arrow: a triangle head on a square stem.
        float size = Math.min(key.width(), key.height()) * 0.42f;
        float cx = key.centerX();
        float top = key.centerY() - size / 2f;
        float headBottom = top + size * 0.55f;
        float stem = size * 0.22f;
        float bottom = top + size;
        arrow.reset();
        arrow.moveTo(cx, top);
        arrow.lineTo(cx + size / 2f, headBottom);
        arrow.lineTo(cx + stem, headBottom);
        arrow.lineTo(cx + stem, bottom);
        arrow.lineTo(cx - stem, bottom);
        arrow.lineTo(cx - stem, headBottom);
        arrow.lineTo(cx - size / 2f, headBottom);
        arrow.close();
        canvas.drawPath(arrow, arrowPaint);
    }
}
