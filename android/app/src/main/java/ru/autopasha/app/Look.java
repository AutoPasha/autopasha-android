package ru.autopasha.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.widget.RemoteViews;

/**
 * Цвета виджетов (1.8.0). Владелец 26.12: «переделай виджет под новый дизайн
 * кабинета… адаптивные, чтоб под обои были».
 *
 * Три стиля на выбор: «как в кабинете» (морковный, жёлтый, бирюзовый нового
 * вида), «под обои» (те же роли в тонах Material You, Android 12+) и «стекло»
 * (кабинетные цвета с просветом обоев). Разметка покрашена кабинетными
 * цветами, а здесь роли перекрашиваются ссылкой на ресурс: тёмную тему и смену
 * обоев лаунчер подхватывает сам, без нашего обновления.
 */
final class Look {
    static final int CABINET = 0;
    static final int WALLPAPER = 1;
    static final int GLASS = 2;

    static final int HERO = 0;
    static final int PAPER = 1;
    static final int SOFT = 2;
    static final int DONE = 3;
    static final int TALK = 4;
    static final int BTN = 5;
    static final int BTN_TEXT = 6;
    static final int ON_BRIGHT = 7;
    static final int ON_BRIGHT2 = 8;
    static final int INK = 9;
    static final int INK2 = 10;
    static final int ACCENT = 11;

    private static final int[] CAB = {
        R.color.k_hero, R.color.k_paper, R.color.k_soft, R.color.k_done, R.color.k_talk, R.color.k_btn,
        R.color.k_btn_text, R.color.k_on_bright, R.color.k_on_bright2, R.color.k_ink, R.color.k_ink2, R.color.k_accent,
    };

    private static final String PREFS = "look";

    final Context c;
    final int style;

    Look(Context c, int style) {
        this.c = c;
        this.style = style == WALLPAPER && Build.VERSION.SDK_INT < 31 ? CABINET : style;
    }

    /** Стиль конкретного виджета; не выбирали — общий из экрана «Виджеты». */
    static Look of(Context c, int widgetId) {
        SharedPreferences p = prefs(c);
        return new Look(c, p.getInt("style_" + widgetId, common(c)));
    }

    static int common(Context c) {
        return prefs(c).getInt("style", CABINET);
    }

    /** Общий стиль меняется целиком: личные выборы виджетов забываются. */
    static void setCommon(Context c, int style) {
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor e = p.edit().clear();
        e.putInt("style", style).apply();
    }

    static void setFor(Context c, int widgetId, int style) {
        prefs(c).edit().putInt("style_" + widgetId, style).apply();
    }

    static void forget(Context c, int[] widgetIds) {
        SharedPreferences.Editor e = prefs(c).edit();
        for (int id : widgetIds) e.remove("style_" + id);
        e.apply();
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    int res(int role) {
        if (style == WALLPAPER && Build.VERSION.SDK_INT >= 31) {
            switch (role) {
                case HERO: return R.color.wd_hero;
                case PAPER: return R.color.wd_paper;
                case SOFT: return R.color.wd_soft;
                case DONE: return R.color.wd_done;
                case TALK: return R.color.wd_talk;
                case BTN: return R.color.wd_btn;
                case BTN_TEXT: return R.color.wd_btn_text;
                case ON_BRIGHT: return R.color.wd_on_bright;
                case ON_BRIGHT2: return R.color.wd_on_bright2;
                case INK: return R.color.wd_ink;
                case INK2: return R.color.wd_ink2;
                default: return R.color.wd_accent;
            }
        }
        if (style == GLASS) {
            switch (role) {
                case HERO: return R.color.g_hero;
                case PAPER: return R.color.g_paper;
                case SOFT: return R.color.g_soft;
                case DONE: return R.color.g_done;
                case TALK: return R.color.g_talk;
                default: return CAB[role];
            }
        }
        return CAB[role];
    }

    int color(int role) {
        return c.getColor(res(role));
    }

    /** Цвет плитки: фон-заготовка в разметке, оттенок — ролью. */
    void bg(RemoteViews v, int id, int role) {
        if (Build.VERSION.SDK_INT >= 31) v.setColorStateList(id, "setBackgroundTintList", res(role));
    }

    void text(RemoteViews v, int id, int role) {
        Widgets.tint(c, v, id, "setTextColor", res(role));
    }

    /** Значок или картинка-буквы: белая заготовка, цвет — ролью. */
    void tint(RemoteViews v, int id, int role) {
        Widgets.tint(c, v, id, "setColorFilter", res(role));
    }
}
