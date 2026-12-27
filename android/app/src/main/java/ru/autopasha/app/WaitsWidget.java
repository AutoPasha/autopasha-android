package ru.autopasha.app;

import android.content.Context;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Виджет «Ждут вас» (1.5.0, переделан в 1.8.0): морковная плитка из кабинета.
 * Первый вопрос — карточкой, и если у него 2–3 коротких варианта, отвечают
 * кнопкой прямо отсюда (`WidgetActions`). 4×4 — ещё два вопроса под ним.
 * Порядок тот же `byShame`, что в кабинете: самое дорогое сверху.
 */
public class WaitsWidget extends BaseWidget {
    private static final int[] BTN = {R.id.q_b0, R.id.q_b1, R.id.q_b2};

    static RemoteViews views(Context c, Look look, JSONObject s, int width, int height) {
        boolean small = width < 200;
        int layout = small ? R.layout.w_waits_s : height >= 240 ? R.layout.w_waits_l
            : height >= 140 ? R.layout.w_waits_t : R.layout.w_waits_m;
        RemoteViews v = new RemoteViews(c.getPackageName(), layout);
        look.bg(v, android.R.id.background, Look.HERO);
        v.setOnClickPendingIntent(android.R.id.background, Widgets.open(c, "/app/queue", 920));

        JSONArray rows = Widgets.rows(s, "waits");
        int waiting = s == null ? 0 : s.optInt("waiting");
        JSONObject first = rows.optJSONObject(0);
        boolean empty = waiting == 0 || first == null;
        String title = s == null ? "войдите" : waiting == 1 ? "ждёт вас" : "ждут вас";
        v.setImageViewBitmap(R.id.q_num, Art.text(c, s == null ? "—" : String.valueOf(waiting), small ? 40 : 24, 120, 1, false));
        v.setContentDescription(R.id.q_num, waiting + " " + title);
        v.setImageViewBitmap(R.id.q_title, Art.text(c, title, small ? 13 : 16, 200, 1, false));
        v.setContentDescription(R.id.q_title, title);
        look.tint(v, R.id.q_num, Look.ON_BRIGHT);
        look.tint(v, R.id.q_title, Look.ON_BRIGHT);

        String name = s == null ? "Паша" : s.optString("name", "Паша");
        v.setImageViewBitmap(R.id.q_face, Art.face(c, s == null ? Art.SLEEP : Art.DONE, small ? 70 : 90,
            look.color(Look.ON_BRIGHT), Art.holidays()));

        if (small) {
            v.setViewVisibility(R.id.q_face, empty ? View.VISIBLE : View.GONE);
            v.setViewVisibility(R.id.q_gap, empty ? View.GONE : View.VISIBLE);
            v.setTextViewText(R.id.q_text, s == null ? "войдите в приложение" : empty ? "никто не ждёт" : Widgets.str(first, "title"));
            look.text(v, R.id.q_text, Look.ON_BRIGHT);
            if (!empty) v.setOnClickPendingIntent(android.R.id.background, Widgets.open(c, Widgets.str(first, "url"), 921));
            return v;
        }

        v.setViewVisibility(R.id.q_empty, empty ? View.VISIBLE : View.GONE);
        v.setViewVisibility(R.id.q_card, empty ? View.GONE : View.VISIBLE);
        look.text(v, R.id.q_more, Look.ON_BRIGHT);
        boolean large = layout == R.layout.w_waits_l;
        // Карточка с кнопками выше обычной — тогда третьей строке места нет.
        int extra = first != null && first.optJSONObject("ask") != null ? 2 : 3;
        if (large) {
            for (int i = 1; i <= 3; i++) row(c, look, v, rows, i, empty || i > extra);
        }
        if (empty) {
            v.setTextViewText(R.id.q_more, "");
            v.setTextViewText(R.id.q_empty_t, s == null ? "Войдите в приложение" : "Никто не ждёт: " + name + " на своём ходу");
            look.text(v, R.id.q_empty_t, Look.ON_BRIGHT);
            return v;
        }

        look.bg(v, R.id.q_card, Look.PAPER);
        v.setTextViewText(R.id.q_text, Widgets.str(first, "title"));
        look.text(v, R.id.q_text, Look.INK);
        v.setOnClickPendingIntent(R.id.q_card, Widgets.open(c, Widgets.str(first, "url"), 930));
        String age = Widgets.ago(first.optLong("since"), System.currentTimeMillis());
        int more = waiting - (large ? Math.min(1 + extra, rows.length()) : 1);
        v.setTextViewText(R.id.q_more, more > 0 ? "и ещё " + more : age.isEmpty() ? "" : "ждёт " + age);
        ask(c, look, v, first);
        return v;
    }

    private static void row(Context c, Look look, RemoteViews v, JSONArray rows, int i, boolean empty) {
        int box = i == 1 ? R.id.q_row1 : i == 2 ? R.id.q_row2 : R.id.q_row3;
        int text = i == 1 ? R.id.q_row1_t : i == 2 ? R.id.q_row2_t : R.id.q_row3_t;
        int age = i == 1 ? R.id.q_row1_age : i == 2 ? R.id.q_row2_age : R.id.q_row3_age;
        JSONObject r = empty ? null : rows.optJSONObject(i);
        v.setViewVisibility(box, r == null ? View.GONE : View.VISIBLE);
        if (r == null) return;
        look.bg(v, box, Look.PAPER);
        v.setTextViewText(text, Widgets.str(r, "title"));
        v.setTextViewText(age, Widgets.ago(r.optLong("since"), System.currentTimeMillis()));
        look.text(v, text, Look.INK);
        look.text(v, age, Look.INK2);
        v.setOnClickPendingIntent(box, Widgets.open(c, Widgets.str(r, "url"), 931 + i));
    }

    /**
     * Кнопки ответа (1.6.0). Только если сервер прислал `ask` — простой вопрос
     * с 2–3 короткими вариантами (`widgetAsk` в web/lib/app-widget-shape.ts).
     * Состояние нажатия — из `WidgetActions.state`.
     */
    private static void ask(Context c, Look look, RemoteViews v, JSONObject w) {
        JSONObject ask = w.optJSONObject("ask");
        JSONArray opts = ask == null ? null : ask.optJSONArray("options");
        if (opts == null || opts.length() < 2) {
            v.setViewVisibility(R.id.q_btns, View.GONE);
            v.setViewVisibility(R.id.q_state, View.GONE);
            return;
        }
        String id = ask.optString("id");
        JSONObject st = WidgetActions.state(c, id);
        String phase = st == null ? "" : st.optString("phase");
        boolean busy = WidgetActions.SEND.equals(phase) || WidgetActions.OK.equals(phase);
        boolean err = WidgetActions.ERR.equals(phase);
        v.setViewVisibility(R.id.q_btns, busy ? View.GONE : View.VISIBLE);
        v.setViewVisibility(R.id.q_state, busy || err ? View.VISIBLE : View.GONE);
        if (busy || err) {
            boolean ok = WidgetActions.OK.equals(phase);
            v.setViewVisibility(R.id.q_spin, WidgetActions.SEND.equals(phase) ? View.VISIBLE : View.GONE);
            v.setViewVisibility(R.id.q_ok, ok ? View.VISIBLE : View.GONE);
            look.tint(v, R.id.q_ok, Look.ACCENT);
            String opt = st.optString("option");
            v.setTextViewText(R.id.q_msg, err ? st.optString("msg") : ok ? "Ответили: «" + opt + "»" : "Отправляю «" + opt + "»…");
            look.text(v, R.id.q_msg, Look.INK);
        }
        for (int i = 0; i < BTN.length; i++) {
            JSONObject o = i < opts.length() ? opts.optJSONObject(i) : null;
            v.setViewVisibility(BTN[i], o == null ? View.GONE : View.VISIBLE);
            if (o == null) continue;
            String label = o.optString("label");
            v.setTextViewText(BTN[i], label);
            // Три варианта в ряд: мельче и в две строки, чтобы не резать слова.
            v.setTextViewTextSize(BTN[i], TypedValue.COMPLEX_UNIT_SP, opts.length() > 2 ? 11.5f : 12.5f);
            look.bg(v, BTN[i], i == 0 ? Look.BTN : Look.SOFT);
            look.text(v, BTN[i], i == 0 ? Look.BTN_TEXT : Look.INK);
            v.setOnClickPendingIntent(BTN[i], WidgetActions.answer(c, id, label, 940 + i));
        }
    }
}
