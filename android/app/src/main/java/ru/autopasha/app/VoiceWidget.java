package ru.autopasha.app;

import android.content.Context;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONObject;

/**
 * Виджет «Голос» (1.5.0, переделан в 1.8.0): Паша на морковном круге с
 * микрофоном. Касание — запись прямо в виджете (VoiceService): красный «стоп»
 * и тикающее время, второе касание — отправка, потом «взял». 2×1 — то же
 * одной таблеткой.
 */
public class VoiceWidget extends BaseWidget {
    static RemoteViews views(Context c, Look look, JSONObject s, int width, int height) {
        boolean wide = width >= 120;
        RemoteViews v = new RemoteViews(c.getPackageName(), wide ? R.layout.w_voice_w : R.layout.w_voice);
        String name = s == null ? "Паша" : s.optString("name", "Паша");
        int waiting = s == null ? 0 : s.optInt("waiting");

        String ph = VoiceService.phase(c);
        boolean rec = VoiceService.REC.equals(ph);
        boolean send = VoiceService.SEND.equals(ph);
        boolean ok = VoiceService.OK.equals(ph);
        boolean err = VoiceService.ERR.equals(ph);
        int mood = rec ? Art.LISTEN : ok ? Art.DONE : send ? Art.WORK : err ? Art.ASK : Art.NORMAL;
        v.setImageViewBitmap(R.id.v_face, Art.face(c, mood, wide ? 34 : 46, look.color(Look.ON_BRIGHT), Art.holidays()));

        if (wide) look.bg(v, android.R.id.background, Look.HERO);
        else look.bg(v, R.id.v_face, Look.HERO);
        look.bg(v, R.id.v_badge_mic, Look.BTN);
        look.tint(v, R.id.v_badge_mic, Look.BTN_TEXT);
        v.setViewVisibility(R.id.v_badge_mic, rec ? View.GONE : View.VISIBLE);
        v.setViewVisibility(R.id.v_rec, rec ? View.VISIBLE : View.GONE);

        String label = send ? "шлю…" : ok ? "взял ✓" : err ? "ещё раз" : wide ? "сказать" : Widgets.dative(name);
        v.setTextViewText(R.id.v_label, label);
        if (wide) look.text(v, R.id.v_label, Look.ON_BRIGHT);
        else {
            look.bg(v, R.id.v_label, Look.PAPER);
            look.text(v, R.id.v_label, Look.INK);
        }
        v.setViewVisibility(R.id.v_label, rec && !wide ? View.GONE : View.VISIBLE);
        v.setViewVisibility(R.id.v_chrono, rec ? View.VISIBLE : View.GONE);
        v.setChronometer(R.id.v_chrono, VoiceService.base(c), null, rec);
        if (wide) look.text(v, R.id.v_chrono, Look.ON_BRIGHT);

        if (!wide) {
            v.setViewVisibility(R.id.v_count, waiting > 0 && !rec ? View.VISIBLE : View.GONE);
            v.setTextViewText(R.id.v_count, waiting > 9 ? "9+" : String.valueOf(waiting));
            look.bg(v, R.id.v_count, Look.BTN);
            look.text(v, R.id.v_count, Look.BTN_TEXT);
        }
        v.setOnClickPendingIntent(android.R.id.background, err ? QuickActivity.open(c, true, 980) : VoiceService.toggle(c, 910));
        return v;
    }
}
