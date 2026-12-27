package ru.autopasha.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.DisplayMetrics;

import java.util.Calendar;

/**
 * Рисунки виджетов (1.8.0): лицо Паши, буквы шрифтом кабинета, кольца и
 * столбики. RemoteViews не берёт свои шрифты и не умеет рисовать, поэтому
 * всё это — картинки. Буквы, кольца и столбики белые: цвет им даёт стиль
 * виджета (Look.tint), и тёмная тема переключается без перерисовки.
 */
final class Art {
    static final int NORMAL = 0;
    static final int WORK = 1;
    static final int ASK = 2;
    static final int SLEEP = 3;
    static final int LISTEN = 4;
    static final int DONE = 5;

    private static Typeface head;

    private Art() {
    }

    private static float dp(Context c) {
        return c.getResources().getDisplayMetrics().density;
    }

    static Typeface head(Context c) {
        if (head == null) {
            head = Build.VERSION.SDK_INT >= 26 ? c.getResources().getFont(R.font.unbounded_800) : Typeface.DEFAULT_BOLD;
        }
        return head;
    }

    private static Bitmap blank(Context c, int w, int h) {
        DisplayMetrics m = c.getResources().getDisplayMetrics();
        Bitmap b = Bitmap.createBitmap(Math.max(1, w), Math.max(1, h), Bitmap.Config.ARGB_8888);
        b.setDensity(m.densityDpi);
        return b;
    }

    /** Заголовок или число шрифтом Unbounded, белым; не влезло — многоточие. */
    static Bitmap text(Context c, String s, float sizeDp, float maxWidthDp, int maxLines, boolean center) {
        float d = dp(c);
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        p.setTypeface(head(c));
        p.setTextSize(sizeDp * d);
        p.setColor(Color.WHITE);
        p.setLetterSpacing(-0.02f);
        String t = s == null || s.isEmpty() ? " " : s;
        int max = Math.max(1, Math.round(maxWidthDp * d));
        int width = Math.min(max, (int) Math.ceil(Layout.getDesiredWidth(t, p)) + 1);
        StaticLayout l = StaticLayout.Builder.obtain(t, 0, t.length(), p, width)
            .setAlignment(center ? Layout.Alignment.ALIGN_CENTER : Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(0, 1.04f)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setEllipsizedWidth(width)
            .setMaxLines(maxLines)
            .build();
        Bitmap b = blank(c, width, l.getHeight());
        l.draw(new Canvas(b));
        return b;
    }

    /** Колпак — с декабря по старый Новый год, как у Паши в кабинете. */
    static boolean holidays() {
        Calendar now = Calendar.getInstance();
        int m = now.get(Calendar.MONTH);
        return m == Calendar.DECEMBER || (m == Calendar.JANUARY && now.get(Calendar.DAY_OF_MONTH) <= 14);
    }

    /**
     * Лицо Паши из кабинета (components/pc/face.tsx): два высоких глаза,
     * румянец и рот, без головы — прямо на плитке. Настроение говорит о деле:
     * спит, слушает, ждёт ответа, работает, сделал.
     */
    static Bitmap face(Context c, int mood, float widthDp, int ink, boolean hat) {
        int w = Math.round(widthDp * dp(c));
        float top = hat ? w * 0.2f : 0;
        int h = Math.round(w * 0.62f + top);
        Bitmap b = blank(c, w, h);
        Canvas cv = new Canvas(b);
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeWidth(w * 0.035f);
        line.setColor(ink);
        fill.setColor(ink);

        float ex = w * 0.135f, cx = w / 2f, ey = top + w * 0.22f;
        float rx = w * 0.075f, ry = w * 0.155f;
        for (int side = -1; side <= 1; side += 2) {
            float x = cx + side * (ex + rx * 0.3f) * 1.0f + side * w * 0.04f;
            if (mood == SLEEP) {
                cv.drawArc(new RectF(x - rx * 1.2f, ey - ry * 0.5f, x + rx * 1.2f, ey + ry * 0.5f), 20, 140, false, line);
            } else if (mood == DONE) {
                cv.drawArc(new RectF(x - rx * 1.2f, ey - ry * 0.4f, x + rx * 1.2f, ey + ry * 0.8f), 200, 140, false, line);
            } else {
                cv.drawOval(new RectF(x - rx, ey - ry, x + rx, ey + ry), fill);
                Paint white = new Paint(Paint.ANTI_ALIAS_FLAG);
                white.setColor(Color.WHITE);
                float gx = x + (mood == WORK ? rx * 0.3f : -rx * 0.05f);
                cv.drawCircle(gx, ey - ry * (mood == WORK ? 0.1f : 0.45f), rx * 0.42f, white);
            }
        }
        Paint cheek = new Paint(Paint.ANTI_ALIAS_FLAG);
        cheek.setColor(0xCCFF8A8A);
        float cy = top + w * 0.41f;
        for (int side = -1; side <= 1; side += 2) {
            float x = cx + side * w * 0.36f;
            cv.drawOval(new RectF(x - w * 0.085f, cy - w * 0.042f, x + w * 0.085f, cy + w * 0.042f), cheek);
        }
        float my = top + w * 0.46f;
        if (mood == ASK) {
            cv.drawCircle(cx, my + w * 0.02f, w * 0.038f, fill);
        } else if (mood == LISTEN) {
            cv.drawOval(new RectF(cx - w * 0.055f, my - w * 0.03f, cx + w * 0.055f, my + w * 0.09f), fill);
        } else if (mood == WORK || mood == SLEEP) {
            cv.drawLine(cx - w * 0.045f, my + w * 0.02f, cx + w * 0.045f, my + w * 0.02f, line);
        } else {
            float r = mood == DONE ? w * 0.1f : w * 0.075f;
            cv.drawArc(new RectF(cx - r, my - r * 0.9f, cx + r, my + r * 0.7f), 25, 130, false, line);
        }
        if (hat) drawHat(cv, w, cx, top);
        return b;
    }

    private static void drawHat(Canvas cv, int w, float cx, float top) {
        Paint red = new Paint(Paint.ANTI_ALIAS_FLAG);
        red.setColor(0xFFC92A1E);
        Paint white = new Paint(Paint.ANTI_ALIAS_FLAG);
        white.setColor(0xFFFFFAF3);
        float base = top + w * 0.01f;
        Path p = new Path();
        p.moveTo(cx - w * 0.17f, base);
        p.cubicTo(cx - w * 0.12f, base - w * 0.2f, cx + w * 0.08f, base - w * 0.25f, cx + w * 0.19f, base - w * 0.13f);
        p.lineTo(cx + w * 0.14f, base);
        p.close();
        cv.drawPath(p, red);
        cv.drawRoundRect(new RectF(cx - w * 0.2f, base - w * 0.025f, cx + w * 0.18f, base + w * 0.045f), w * 0.035f, w * 0.035f, white);
        cv.drawCircle(cx + w * 0.2f, base - w * 0.125f, w * 0.045f, white);
    }

    /** Ход дела кольцом, как на плитке «дела» в кабинете; белым. */
    static Bitmap ring(Context c, float frac, float sizeDp) {
        int s = Math.round(sizeDp * dp(c));
        Bitmap b = blank(c, s, s);
        Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(s * 0.17f);
        float in = s * 0.085f;
        RectF r = new RectF(in, in, s - in, s - in);
        p.setColor(0x45FFFFFF);
        cv.drawOval(r, p);
        p.setColor(Color.WHITE);
        p.setStrokeCap(Paint.Cap.ROUND);
        cv.drawArc(r, -90, 360 * Math.max(0.04f, Math.min(1f, frac)), false, p);
        return b;
    }

    /** Семь дней столбиками, сегодняшний плотный; белым. */
    static Bitmap bars(Context c, int[] days, float widthDp, float heightDp) {
        int w = Math.round(widthDp * dp(c)), h = Math.round(heightDp * dp(c));
        Bitmap b = blank(c, w, h);
        Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int max = 1;
        for (int d : days) max = Math.max(max, d);
        float gap = w * 0.045f;
        float bw = (w - gap * (days.length - 1)) / days.length;
        for (int i = 0; i < days.length; i++) {
            p.setColor(i == days.length - 1 ? Color.WHITE : 0x66FFFFFF);
            float bh = days[i] <= 0 ? bw * 0.35f : Math.max(bw * 0.7f, (float) h * days[i] / max);
            float x = i * (bw + gap);
            float r = Math.min(bw, bh) / 2f;
            cv.drawRoundRect(new RectF(x, h - bh, x + bw, h), r, r, p);
        }
        return b;
    }

    /** Значок-лицо на морковном круге — аватар Паши в уведомлениях. */
    static Bitmap avatar(Context c) {
        int s = Math.round(64 * dp(c));
        Bitmap b = blank(c, s, s);
        Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(c.getColor(R.color.k_hero));
        cv.drawOval(new RectF(0, 0, s, s), p);
        Bitmap f = face(c, NORMAL, 44, c.getColor(R.color.k_on_bright), false);
        cv.drawBitmap(f, null, new RectF(s * 0.14f, s * 0.26f, s * 0.86f, s * 0.26f + s * 0.72f * f.getHeight() / f.getWidth()), p);
        return b;
    }
}
