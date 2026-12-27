package ru.autopasha.app;

import android.content.Context;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Виджет «Сейчас идёт» (1.5.0, переделан в 1.8.0): идущие сессии строками,
 * время тикает само (Chronometer). Пусто — спящее лицо и приглашение дать
 * задачу.
 */
public class SessionsWidget extends BaseWidget {
    private static final int[] ROW = {R.id.s_row0, R.id.s_row1, R.id.s_row2, R.id.s_row3};
    private static final int[] TEXT = {R.id.s_row0_t, R.id.s_row1_t, R.id.s_row2_t, R.id.s_row3_t};
    private static final int[] NOW = {R.id.s_row0_now, R.id.s_row1_now, R.id.s_row2_now, R.id.s_row3_now};
    private static final int[] TIME = {R.id.s_row0_time, R.id.s_row1_time, R.id.s_row2_time, R.id.s_row3_time};
    /** Дольше шести часов — опрос устарел или сессия зависла: часы не показываем. */
    private static final long MAX_RUN_MS = 6 * 3600_000L;

    static RemoteViews views(Context c, Look look, JSONObject s, int width, int height) {
        boolean small = width < 200;
        boolean large = !small && height >= 200;
        RemoteViews v = new RemoteViews(c.getPackageName(), small ? R.layout.w_sess_s : large ? R.layout.w_sess_l : R.layout.w_sess_m);
        look.bg(v, android.R.id.background, Look.PAPER);
        v.setOnClickPendingIntent(android.R.id.background, Widgets.open(c, "/app/sessions", 950));

        JSONArray rows = Widgets.rows(s, "live");
        int total = Math.max(s == null ? 0 : s.optInt("sessions"), rows.length());
        String name = s == null ? "Паша" : s.optString("name", "Паша");
        v.setImageViewBitmap(R.id.s_face, Art.face(c, total > 0 ? Art.WORK : Art.SLEEP, small ? 30 : 23, look.color(Look.ON_BRIGHT), false));
        look.bg(v, R.id.s_face, Look.HERO);

        if (small) {
            v.setImageViewBitmap(R.id.s_num, Art.text(c, String.valueOf(total), 32, 100, 1, false));
            v.setContentDescription(R.id.s_num, String.valueOf(total));
            look.tint(v, R.id.s_num, Look.INK);
            v.setTextViewText(R.id.s_unit, total == 1 ? "идёт" : "идут");
            look.text(v, R.id.s_unit, Look.INK);
            JSONObject first = rows.optJSONObject(0);
            v.setTextViewText(R.id.s_text, first != null ? Widgets.str(first, "title") : s == null ? "войдите в приложение" : name + " не занят");
            look.text(v, R.id.s_text, Look.INK2);
            return v;
        }

        v.setImageViewBitmap(R.id.s_title, Art.text(c, "сейчас", 16, 160, 1, false));
        v.setContentDescription(R.id.s_title, "сейчас идёт");
        look.tint(v, R.id.s_title, Look.INK);
        int shownMax = large ? 4 : 2;
        int more = total - Math.min(rows.length(), shownMax);
        v.setTextViewText(R.id.s_more, more > 0 ? "и ещё " + more : total > 0 ? total + " " + Widgets.plural(total, "идёт", "идут", "идут") : "");
        look.text(v, R.id.s_more, Look.INK2);
        v.setViewVisibility(R.id.s_empty, rows.length() == 0 ? View.VISIBLE : View.GONE);
        v.setTextViewText(R.id.s_empty_t, s == null ? "Войдите в приложение: здесь будет видно, над чем работает " + name
            : name + " сейчас не занят. Дайте задачу, и она появится здесь");
        look.text(v, R.id.s_empty_t, Look.INK2);

        long now = System.currentTimeMillis();
        long boot = SystemClock.elapsedRealtime();
        for (int i = 0; i < shownMax; i++) {
            JSONObject r = rows.optJSONObject(i);
            // Пустые строки остаются местом (invisible), иначе одна сессия растянулась бы на весь виджет.
            v.setViewVisibility(ROW[i], r != null ? View.VISIBLE : rows.length() == 0 ? View.GONE : View.INVISIBLE);
            if (r == null) continue;
            look.bg(v, ROW[i], Look.SOFT);
            v.setTextViewText(TEXT[i], Widgets.str(r, "title"));
            look.text(v, TEXT[i], Look.INK);
            String doing = Widgets.str(r, "now");
            v.setTextViewText(NOW[i], doing.isEmpty() ? "работает" : doing);
            look.text(v, NOW[i], Look.INK2);
            long started = r.optLong("startedAt");
            long ran = started > 0 ? now - started : -1;
            if (ran >= 0 && ran < MAX_RUN_MS) {
                v.setViewVisibility(TIME[i], View.VISIBLE);
                v.setChronometer(TIME[i], boot - ran, null, true);
                look.text(v, TIME[i], Look.ACCENT);
            } else {
                v.setViewVisibility(TIME[i], View.GONE);
            }
            v.setOnClickPendingIntent(ROW[i], Widgets.open(c, Widgets.str(r, "url"), 951 + i));
        }
        return v;
    }
}
