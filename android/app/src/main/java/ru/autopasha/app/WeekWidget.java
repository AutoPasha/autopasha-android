package ru.autopasha.app;

import android.content.Context;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Виджет «Готово за неделю» (1.5.0 «Неделя», переделан в 1.8.0): жёлтая плитка
 * «готово» из кабинета, число и столбики по дням.
 */
public class WeekWidget extends BaseWidget {
    static RemoteViews views(Context c, Look look, JSONObject s, int width, int height) {
        boolean wide = width >= 200;
        RemoteViews v = new RemoteViews(c.getPackageName(), wide ? R.layout.w_week_m : R.layout.w_week_s);
        look.bg(v, android.R.id.background, Look.DONE);
        v.setOnClickPendingIntent(android.R.id.background, Widgets.open(c, "/app/work?view=done", 970));

        JSONObject week = s == null ? null : s.optJSONObject("week");
        int done = week == null ? 0 : week.optInt("done");
        int[] days = new int[7];
        JSONArray a = week == null ? null : week.optJSONArray("days");
        for (int i = 0; a != null && i < Math.min(7, a.length()); i++) days[i] = a.optInt(i);

        v.setImageViewBitmap(R.id.k_num, Art.text(c, s == null ? "—" : String.valueOf(done), 38, 130, 1, false));
        v.setContentDescription(R.id.k_num, done + " готово за неделю");
        v.setImageViewBitmap(R.id.k_title, Art.text(c, s == null ? "войдите" : wide ? "готово за неделю" : "готово", wide ? 12 : 14, 200, 1, false));
        v.setContentDescription(R.id.k_title, "готово за неделю");
        look.tint(v, R.id.k_num, Look.ON_BRIGHT);
        look.tint(v, R.id.k_title, Look.ON_BRIGHT);
        v.setImageViewBitmap(R.id.k_bars, Art.bars(c, days, wide ? 108 : 120, 44));
        look.tint(v, R.id.k_bars, Look.ON_BRIGHT);
        if (wide) {
            String last = Widgets.str(week, "last");
            v.setTextViewText(R.id.k_last, last.isEmpty() ? "за семь дней" : last);
            look.text(v, R.id.k_last, Look.ON_BRIGHT);
        }
        return v;
    }
}
