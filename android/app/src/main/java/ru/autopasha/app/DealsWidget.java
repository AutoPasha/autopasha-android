package ru.autopasha.app;

import android.content.Context;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Виджет «Дела» (1.8.0): плитка «дела» из кабинета — открытые дела кольцами
 * шагов. Сервер присылает их по порядку «ждут вас, потом идущие»
 * (`widgetDeals` в web/lib/app-widget-shape.ts).
 */
public class DealsWidget extends BaseWidget {
    private static final int[] ROW = {R.id.d_row0, R.id.d_row1, R.id.d_row2, R.id.d_row3, R.id.d_row4, R.id.d_row5};
    private static final int[] RING = {R.id.d_row0_ring, R.id.d_row1_ring, R.id.d_row2_ring, R.id.d_row3_ring, R.id.d_row4_ring, R.id.d_row5_ring};
    private static final int[] TEXT = {R.id.d_row0_t, R.id.d_row1_t, R.id.d_row2_t, R.id.d_row3_t, R.id.d_row4_t, R.id.d_row5_t};
    private static final int[] NUM = {R.id.d_row0_n, R.id.d_row1_n, R.id.d_row2_n, R.id.d_row3_n, R.id.d_row4_n, R.id.d_row5_n};

    static RemoteViews views(Context c, Look look, JSONObject s, int width, int height) {
        boolean small = width < 200;
        int layout = small ? R.layout.w_deals_s : height >= 220 ? R.layout.w_deals_l
            : height >= 140 ? R.layout.w_deals_t : R.layout.w_deals_m;
        int max = layout == R.layout.w_deals_l ? 6 : layout == R.layout.w_deals_t ? 3 : 2;
        RemoteViews v = new RemoteViews(c.getPackageName(), layout);
        look.bg(v, android.R.id.background, Look.PAPER);
        v.setOnClickPendingIntent(android.R.id.background, Widgets.open(c, "/app/work", 960));

        // Состояние от старой версии дел не несёт: это «ещё не знаем», а не «ноль».
        if (s != null && !s.has("deals")) s = null;
        JSONArray rows = Widgets.rows(s, "deals");
        int total = s == null ? 0 : Math.max(s.optInt("dealsTotal"), rows.length());
        String unit = Widgets.plural(total, "дело", "дела", "дел");
        v.setImageViewBitmap(R.id.d_num, Art.text(c, s == null ? "—" : String.valueOf(total), small ? 34 : 24, 100, 1, false));
        v.setContentDescription(R.id.d_num, total + " " + unit);
        v.setImageViewBitmap(R.id.d_title, Art.text(c, unit, small ? 13 : 16, 160, 1, false));
        v.setContentDescription(R.id.d_title, unit);
        look.tint(v, R.id.d_num, Look.INK);
        look.tint(v, R.id.d_title, Look.INK);

        if (small) {
            JSONObject first = rows.optJSONObject(0);
            v.setViewVisibility(R.id.d_ring, first == null ? View.GONE : View.VISIBLE);
            if (first != null) {
                v.setImageViewBitmap(R.id.d_ring, Art.ring(c, share(first), 30));
                look.tint(v, R.id.d_ring, Look.ACCENT);
            }
            v.setTextViewText(R.id.d_text, first != null ? Widgets.str(first, "title") : s == null ? "откройте приложение" : "всё доведено");
            v.setTextViewText(R.id.d_sub, first == null ? "" : sub(first));
            look.text(v, R.id.d_text, Look.INK);
            look.text(v, R.id.d_sub, Look.INK2);
            return v;
        }

        int more = total - Math.min(rows.length(), max);
        v.setTextViewText(R.id.d_more, more > 0 ? "и ещё " + more : "");
        look.text(v, R.id.d_more, Look.INK2);
        v.setViewVisibility(R.id.d_empty, rows.length() == 0 ? View.VISIBLE : View.GONE);
        v.setTextViewText(R.id.d_empty_t, s == null ? "Откройте приложение" : "Открытых дел нет: всё доведено");
        look.text(v, R.id.d_empty_t, Look.INK2);
        for (int i = 0; i < max; i++) {
            JSONObject r = rows.optJSONObject(i);
            v.setViewVisibility(ROW[i], r != null ? View.VISIBLE : rows.length() == 0 ? View.GONE : View.INVISIBLE);
            if (r == null) continue;
            v.setImageViewBitmap(RING[i], Art.ring(c, share(r), 24));
            look.tint(v, RING[i], Look.ACCENT);
            v.setTextViewText(TEXT[i], Widgets.str(r, "title"));
            look.text(v, TEXT[i], Look.INK);
            v.setTextViewText(NUM[i], r.optBoolean("waiting") ? "ждёт вас" : r.optInt("done") + "/" + r.optInt("total"));
            look.text(v, NUM[i], r.optBoolean("waiting") ? Look.ACCENT : Look.INK2);
            v.setOnClickPendingIntent(ROW[i], Widgets.open(c, Widgets.str(r, "url"), 961 + i));
        }
        return v;
    }

    private static float share(JSONObject d) {
        int total = d.optInt("total");
        return total <= 0 ? 0 : (float) d.optInt("done") / total;
    }

    private static String sub(JSONObject d) {
        if (d.optBoolean("waiting")) return "ждёт вас";
        int total = d.optInt("total");
        return total <= 0 ? "" : d.optInt("done") + " из " + total + " " + Widgets.plural(total, "шага", "шагов", "шагов");
    }
}
