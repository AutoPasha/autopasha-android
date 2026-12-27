package ru.autopasha.app;

import android.content.Context;
import android.widget.RemoteViews;

import org.json.JSONObject;

/**
 * Виджет «Паша» (с 1.3.0, переделан в 1.8.0 под кабинет «Паша в центре»).
 *
 * 2×2 — реплика, лицо и микрофон; 4×2 — лицо, реплика, «голосом» и «задача»;
 * 4×4 — стол из кабинета: Паша в центре и плитки «ждут вас», «готово», «идут»,
 * «дела». Лицо говорит о деле: спит, слушает, спрашивает, работает.
 */
public class PashaWidget extends BaseWidget {
    static RemoteViews views(Context c, Look look, JSONObject s, int width, int height) {
        boolean large = height >= 200;
        boolean medium = !large && width >= 200;
        RemoteViews v = new RemoteViews(c.getPackageName(),
            large ? R.layout.w_pasha_l : medium ? R.layout.w_pasha_m : R.layout.w_pasha_s);
        look.bg(v, android.R.id.background, large ? Look.SOFT : Look.HERO);
        v.setOnClickPendingIntent(android.R.id.background, Widgets.open(c, "/app/talk", 901));

        String line = Widgets.voiceLine(c);
        String headline = !line.isEmpty() ? line
            : s == null ? "Откройте приложение и войдите" : Widgets.str(s, "headline");
        int waiting = s == null ? 0 : s.optInt("waiting");
        int sessions = s == null ? 0 : s.optInt("sessions");
        if (headline.isEmpty()) headline = "на связи";
        v.setTextViewText(R.id.p_say, headline);
        look.bg(v, R.id.p_say, Look.PAPER);
        look.text(v, R.id.p_say, Look.INK);
        v.setOnClickPendingIntent(R.id.p_say, Widgets.open(c, waiting > 0 && line.isEmpty() ? "/app/queue" : "/app/talk", 906));

        float faceW = large ? 124 : medium ? 82 : 68;
        v.setImageViewBitmap(R.id.p_face, Art.face(c, Widgets.mood(c, s), faceW, look.color(Look.ON_BRIGHT), Art.holidays()));

        String sub = s == null ? ""
            : waiting > 0 ? waiting + " " + Widgets.plural(waiting, "ждёт", "ждут", "ждут") + " вас"
                + (sessions > 0 ? " · " + sessions + " " + Widgets.plural(sessions, "идёт", "идут", "идут") : "")
            : sessions > 0 ? sessions + " " + Widgets.plural(sessions, "работа идёт", "работы идут", "работ идут")
            : Widgets.str(s, "name").isEmpty() ? "ничего не ждёт" : "никто не ждёт";

        if (medium) {
            v.setTextViewText(R.id.p_sub, sub);
            look.text(v, R.id.p_sub, Look.ON_BRIGHT);
            look.bg(v, R.id.p_talk, Look.BTN);
            look.text(v, R.id.p_talk_t, Look.BTN_TEXT);
            look.tint(v, R.id.p_talk_i, Look.BTN_TEXT);
            look.bg(v, R.id.p_task, Look.PAPER);
            look.text(v, R.id.p_task_t, Look.INK);
            look.tint(v, R.id.p_task_i, Look.INK);
            Widgets.mic(c, v, R.id.p_talk, R.id.p_stop, 905);
        } else {
            look.bg(v, R.id.p_mic, Look.BTN);
            look.tint(v, R.id.p_mic, Look.BTN_TEXT);
            Widgets.mic(c, v, R.id.p_mic, R.id.p_rec, 905);
        }
        if (!large) {
            if (medium) v.setOnClickPendingIntent(R.id.p_task, QuickActivity.open(c, false, 902));
            else {
                look.tint(v, R.id.p_tail, Look.PAPER);
            }
            return v;
        }

        look.bg(v, R.id.p_hero, Look.HERO);
        look.tint(v, R.id.p_tail, Look.PAPER);
        v.setTextViewText(R.id.p_sub, sub);
        look.text(v, R.id.p_sub, Look.ON_BRIGHT);
        look.bg(v, R.id.p_task, Look.PAPER);
        look.tint(v, R.id.p_task, Look.INK);
        v.setOnClickPendingIntent(R.id.p_task, QuickActivity.open(c, false, 902));

        JSONObject week = s == null ? null : s.optJSONObject("week");
        JSONObject live = Widgets.rows(s, "live").optJSONObject(0);
        JSONObject deal = Widgets.rows(s, "deals").optJSONObject(0);
        int done = week == null ? 0 : week.optInt("done");
        int deals = s == null ? 0 : s.optInt("dealsTotal");
        boolean noDeals = s != null && !s.has("deals");
        String top = Widgets.str(s, "top");
        if (top.isEmpty()) top = Widgets.str(Widgets.rows(s, "waits").optJSONObject(0), "title");

        tile(c, look, v, R.id.p_wait, R.id.p_wait_n, R.id.p_wait_l, R.id.p_wait_t, Look.PAPER, waiting, "ждут вас",
            waiting > 0 ? top : "всё отвечено", waiting > 0 ? Look.ACCENT : Look.INK, Look.INK);
        v.setOnClickPendingIntent(R.id.p_wait, Widgets.open(c, "/app/queue", 903));
        tile(c, look, v, R.id.p_done, R.id.p_done_n, R.id.p_done_l, R.id.p_done_t, Look.DONE, done, "готово",
            Widgets.str(week, "last").isEmpty() ? "за неделю" : Widgets.str(week, "last"), Look.ON_BRIGHT, Look.ON_BRIGHT);
        v.setOnClickPendingIntent(R.id.p_done, Widgets.open(c, "/app/work?view=done", 907));
        tile(c, look, v, R.id.p_run, R.id.p_run_n, R.id.p_run_l, R.id.p_run_t, Look.TALK, sessions, Widgets.plural(sessions, "идёт", "идут", "идут"),
            live == null ? "сейчас тихо" : Widgets.str(live, "title"), Look.ON_BRIGHT, Look.ON_BRIGHT);
        v.setOnClickPendingIntent(R.id.p_run, Widgets.open(c, "/app/sessions", 904));
        tile(c, look, v, R.id.p_deal, R.id.p_deal_n, R.id.p_deal_l, R.id.p_deal_t, Look.PAPER, deals, Widgets.plural(deals, "дело", "дела", "дел"),
            deal != null ? Widgets.str(deal, "title") : noDeals ? "обновляю…" : "открытых нет", Look.INK, Look.INK);
        v.setOnClickPendingIntent(R.id.p_deal, Widgets.open(c, "/app/work", 908));
        return v;
    }

    private static void tile(Context c, Look look, RemoteViews v, int box, int num, int label, int line, int bg, int value,
                             String unit, String text, int numColor, int textColor) {
        look.bg(v, box, bg);
        v.setImageViewBitmap(num, Art.text(c, String.valueOf(value), 24, 90, 1, false));
        v.setContentDescription(num, value + " " + unit);
        look.tint(v, num, numColor);
        v.setTextViewText(label, unit);
        look.text(v, label, textColor);
        v.setTextViewText(line, text);
        look.text(v, line, textColor);
    }
}
