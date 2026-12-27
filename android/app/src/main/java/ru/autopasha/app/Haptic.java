package ru.autopasha.app;

import android.content.Context;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.HapticFeedbackConstants;
import android.view.View;

/**
 * Отклик пальцу. 1.6.0 — тик на отправке задачи с рабочего стола; 1.7.0 —
 * весь кабинет (Владелец 10.12, пункт 11): отправка, запись голоса, ответ
 * кнопкой, переключение вкладок.
 *
 * В окне — View.performHapticFeedback: он сам слушается системной настройки
 * «Виброотклик» и на хороших моторах даёт чёткий щелчок, а не жужжание.
 * Константы CONFIRM/REJECT/GESTURE_* появились в Android 11, TOGGLE_ON — в 14;
 * на старых берём ближайшие. Без окна (виджет, шторка) — Vibrator с
 * готовыми эффектами. https://developer.android.com/develop/ui/views/haptics/haptic-feedback
 */
final class Haptic {
    private Haptic() {
    }

    static void tick(Context c) {
        predefined(c, Build.VERSION.SDK_INT >= 29 ? VibrationEffect.EFFECT_TICK : -1, 18);
    }

    static void confirm(Context c) {
        predefined(c, Build.VERSION.SDK_INT >= 29 ? VibrationEffect.EFFECT_CLICK : -1, 24);
    }

    private static void predefined(Context c, int effect, int ms) {
        try {
            Vibrator v = c.getSystemService(Vibrator.class);
            if (v == null || !v.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= 29 && effect >= 0) v.vibrate(VibrationEffect.createPredefined(effect));
            else if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(ms, 120));
            else v.vibrate(ms);
        } catch (Exception ignored) {
            // Без вибрации тоже всё работает.
        }
    }

    /**
     * Отклик по слову страницы (`AutoPashaApp.haptic('send')`): tick — лёгкий
     * щелчок (вкладка, кнопка), send/confirm — ушло, reject — не вышло,
     * start/stop — запись голоса, toggle — переключатель, long — долгое нажатие.
     */
    static void perform(View v, String kind) {
        if (v == null) return;
        int k;
        boolean r = Build.VERSION.SDK_INT >= 30;
        switch (kind == null ? "" : kind) {
            case "send":
            case "confirm":
                k = r ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.VIRTUAL_KEY;
                break;
            case "reject":
                k = r ? HapticFeedbackConstants.REJECT : HapticFeedbackConstants.LONG_PRESS;
                break;
            case "start":
                k = r ? HapticFeedbackConstants.GESTURE_START : HapticFeedbackConstants.VIRTUAL_KEY;
                break;
            case "stop":
                k = r ? HapticFeedbackConstants.GESTURE_END : HapticFeedbackConstants.VIRTUAL_KEY;
                break;
            case "toggle":
                k = Build.VERSION.SDK_INT >= 34 ? HapticFeedbackConstants.TOGGLE_ON : HapticFeedbackConstants.VIRTUAL_KEY;
                break;
            case "long":
                k = HapticFeedbackConstants.LONG_PRESS;
                break;
            default:
                k = Build.VERSION.SDK_INT >= 27 ? HapticFeedbackConstants.KEYBOARD_TAP : HapticFeedbackConstants.VIRTUAL_KEY;
        }
        v.performHapticFeedback(k);
    }
}
