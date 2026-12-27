package ru.autopasha.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * Волна громкости в шторке «Задача Паше» (1.6.0): столбики бегут справа
 * налево, как в диктофоне, — видно, что телефон правда слышит.
 */
public class LevelView extends View {
    private static final int BARS = 32;
    private final float[] levels = new float[BARS];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private int head;

    public LevelView(Context c, AttributeSet a) {
        super(c, a);
        paint.setColor(0xFFEE7A3B);
    }

    /** Новый уровень 0…1 — сдвигает волну на один столбик. */
    void push(float v) {
        levels[head] = Math.max(0.06f, Math.min(1f, v));
        head = (head + 1) % BARS;
        invalidate();
    }

    void clear() {
        for (int i = 0; i < BARS; i++) levels[i] = 0f;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float step = w / BARS;
        float bar = Math.max(2f, step * 0.55f);
        for (int i = 0; i < BARS; i++) {
            float v = levels[(head + i) % BARS];
            float bh = Math.max(bar, v * h);
            float x = i * step + (step - bar) / 2f;
            // Старые столбики бледнее: волна «уходит» влево.
            paint.setAlpha(90 + (165 * i) / BARS);
            r.set(x, (h - bh) / 2f, x + bar, (h + bh) / 2f);
            c.drawRoundRect(r, bar / 2f, bar / 2f, paint);
        }
    }
}
