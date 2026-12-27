package ru.autopasha.app;

import android.content.Context;
import android.widget.RemoteViews;

import org.json.JSONObject;

/**
 * Виджет «Написать Паше» (1.5.0 «Быстрые кнопки», переделан в 1.8.0): поле
 * ввода из кабинета на рабочем столе. Лицо — в чат, поле — шторка задачи
 * поверх стола, камера — последние фото, морковный круг — голос сразу.
 */
public class QuickWidget extends BaseWidget {
    static RemoteViews views(Context c, Look look, JSONObject s, int width, int height) {
        boolean full = width >= 200;
        RemoteViews v = new RemoteViews(c.getPackageName(), full ? R.layout.w_quick_m : R.layout.w_quick_s);
        look.bg(v, R.id.e_bar, Look.PAPER);
        look.bg(v, R.id.e_mic, Look.HERO);
        look.tint(v, R.id.e_mic, Look.ON_BRIGHT);
        Widgets.mic(c, v, R.id.e_mic, R.id.e_rec, 990);
        v.setOnClickPendingIntent(R.id.e_field, QuickActivity.open(c, false, 991));
        v.setOnClickPendingIntent(android.R.id.background, QuickActivity.open(c, false, 992));
        if (!full) {
            look.bg(v, R.id.e_field, Look.SOFT);
            look.tint(v, R.id.e_field, Look.INK);
            return v;
        }
        look.bg(v, R.id.e_field, Look.SOFT);
        look.text(v, R.id.e_field, Look.INK2);
        String line = Widgets.voiceLine(c);
        String name = s == null ? "Паша" : s.optString("name", "Паша");
        v.setTextViewText(R.id.e_field, line.isEmpty() ? "Написать " + Widgets.dative(name) : line);
        v.setImageViewBitmap(R.id.e_face, Art.face(c, Widgets.mood(c, s), 32, look.color(Look.ON_BRIGHT), false));
        look.bg(v, R.id.e_face, Look.HERO);
        v.setOnClickPendingIntent(R.id.e_face, Widgets.open(c, "/app/talk", 993));
        look.bg(v, R.id.e_photo, Look.SOFT);
        look.tint(v, R.id.e_photo, Look.INK);
        v.setOnClickPendingIntent(R.id.e_photo, Widgets.open(c, "/app/talk?photos=1", 994));
        return v;
    }
}
