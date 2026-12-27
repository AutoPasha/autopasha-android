package ru.autopasha.app;

import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.SparseArray;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.PathInterpolator;
import android.webkit.WebBackForwardList;
import android.webkit.WebView;
import android.widget.ImageView;
import android.window.BackEvent;
import android.window.OnBackAnimationCallback;

/**
 * «Назад» жестом с превью предыдущего экрана (1.7.0).
 *
 * Android 14+ отдаёт приложению ход жеста (OnBackAnimationCallback): пока палец
 * тянет от края, страница кабинета уменьшается и отъезжает к краю, а под ней
 * виден снимок экрана, куда вернёмся. Отпустил — страница уходит, WebView
 * делает goBack, кабинет доигрывает свой переход. Передумал — страница
 * возвращается на место. Так Material 3 советует делать «назад» внутри
 * приложения: https://developer.android.com/design/ui/mobile/guides/patterns/predictive-back
 *
 * Снимки: WebView не хранит картинки прошлых страниц, поэтому снимаем сами —
 * через 0,7 и 2,5 с после прихода на страницу, в половину размера, RGB_565,
 * последние {@link #KEEP} страниц истории (около 1,5 МБ каждая).
 */
final class BackPreview {
    private static final int KEEP = 6;
    private static final PathInterpolator EASE = new PathInterpolator(0.1f, 0.1f, 0f, 1f);

    private final WebView web;
    private final ImageView under;
    private final SparseArray<Bitmap> shots = new SparseArray<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final float dp;
    private Object callback;
    private float lastProgress;

    BackPreview(WebView web, ImageView under) {
        this.web = web;
        this.under = under;
        this.dp = web.getResources().getDisplayMetrics().density;
        under.setScaleType(ImageView.ScaleType.FIT_START);
        under.setVisibility(View.GONE);
    }

    /** Страница сменилась: снять её чуть позже, когда дорисуется. */
    void arrived() {
        main.removeCallbacksAndMessages(null);
        main.postDelayed(this::snap, 700);
        main.postDelayed(this::snap, 2500);
    }

    private void snap() {
        try {
            if (web.getWidth() == 0 || web.getHeight() == 0) return;
            WebBackForwardList list = web.copyBackForwardList();
            int idx = list.getCurrentIndex();
            Bitmap b = Bitmap.createBitmap(web.getWidth() / 2, web.getHeight() / 2, Bitmap.Config.RGB_565);
            Canvas c = new Canvas(b);
            c.scale(0.5f, 0.5f);
            c.translate(-web.getScrollX(), -web.getScrollY());
            web.draw(c);
            shots.put(idx, b);
            // Старый снимок не recycle(): он может сейчас лежать под страницей; заберёт сборщик.
            for (int i = shots.size() - 1; i >= 0; i--) {
                int k = shots.keyAt(i);
                if (k < idx - KEEP || k > idx) {
                    shots.removeAt(i);
                }
            }
        } catch (Throwable ignored) {
            // Нет снимка — жест всё равно работает, под страницей будет фон.
        }
    }

    /** Обработчик жеста для Android 14+; на 13 — обычный OnBackInvokedCallback снаружи. */
    Object callback(Runnable goBack) {
        if (Build.VERSION.SDK_INT < 34) return null;
        if (callback != null) return callback;
        callback = new OnBackAnimationCallback() {
            @Override
            public void onBackStarted(BackEvent e) {
                lastProgress = 0;
                Bitmap prev = null;
                try {
                    prev = shots.get(web.copyBackForwardList().getCurrentIndex() - 1);
                } catch (Throwable ignored) {
                }
                if (prev != null && !prev.isRecycled()) {
                    under.setImageBitmap(prev);
                    under.setVisibility(View.VISIBLE);
                }
                web.setClipToOutline(true);
                web.setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View v, Outline o) {
                        o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), 28 * dp * Math.min(1f, lastProgress * 4));
                    }
                });
                web.performHapticFeedback(HapticFeedbackConstants.GESTURE_START);
            }

            @Override
            public void onBackProgressed(BackEvent e) {
                float p = EASE.getInterpolation(e.getProgress());
                lastProgress = p;
                apply(p, e.getSwipeEdge() == BackEvent.EDGE_LEFT ? 1 : -1);
            }

            @Override
            public void onBackInvoked() {
                web.performHapticFeedback(HapticFeedbackConstants.GESTURE_END);
                goBack.run();
                settle(true);
            }

            @Override
            public void onBackCancelled() {
                settle(false);
            }
        };
        return callback;
    }

    /** Масштаб до 90% и сдвиг к краю, с которого тянут, — как в системном «назад». */
    private void apply(float p, int dir) {
        float scale = 1f - 0.1f * p;
        web.setScaleX(scale);
        web.setScaleY(scale);
        web.setTranslationX(dir * p * (web.getWidth() * 0.05f + 8 * dp));
        web.setAlpha(1f - 0.15f * p);
        web.invalidateOutline();
    }

    private void settle(boolean gone) {
        final float sx = web.getScaleX(), tx = web.getTranslationX(), a = web.getAlpha();
        ValueAnimator va = ValueAnimator.ofFloat(0f, 1f).setDuration(gone ? 160 : 220);
        va.setInterpolator(EASE);
        va.addUpdateListener(an -> {
            float t = (float) an.getAnimatedValue();
            web.setScaleX(sx + (1f - sx) * t);
            web.setScaleY(sx + (1f - sx) * t);
            web.setTranslationX(tx * (1f - t));
            web.setAlpha(a + (1f - a) * t);
            lastProgress = lastProgress * (1f - t);
            web.invalidateOutline();
        });
        va.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator an) {
                web.setClipToOutline(false);
                under.setVisibility(View.GONE);
                under.setImageDrawable(null);
            }
        });
        va.start();
    }

    void release() {
        main.removeCallbacksAndMessages(null);
        shots.clear();
    }
}
