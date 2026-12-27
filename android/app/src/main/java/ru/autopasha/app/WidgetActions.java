package ru.autopasha.app;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONObject;

/**
 * Нажатия внутри виджетов, которые не открывают приложение (1.6.0).
 *
 * Сейчас одно: ответ на вопрос кнопкой варианта в «Ждут вас». Касание сразу
 * меняет карточку на «Отправляю…», ответ уходит в `/api/cabinet/app-answer`,
 * карточка становится «Ответили: …» с галочкой, а через пару секунд свежий
 * опрос убирает вопрос и подтягивает следующий. Не ушло — кнопки остаются, и
 * под вопросом видно почему.
 *
 * Состояние ответа — в `prefs` «answer», его читает `WaitsWidget`: виджет без
 * состояния, и перерисовать карточку правильно после перетаскивания или
 * смены размера можно только по записанному.
 */
public class WidgetActions extends BroadcastReceiver {
    static final String ANSWER = "ru.autopasha.app.WIDGET_ANSWER";

    static final String SEND = "send";
    static final String OK = "ok";
    static final String ERR = "err";

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("answer", Context.MODE_PRIVATE);
    }

    /** Кнопка варианта: код запроса свой у каждой, иначе система склеит их в одну. */
    static PendingIntent answer(Context c, String id, String option, int code) {
        Intent i = new Intent(c, WidgetActions.class).setAction(ANSWER)
            .putExtra("id", id)
            .putExtra("option", option);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return PendingIntent.getBroadcast(c, code, i, flags);
    }

    /** Что сейчас с ответом на вопрос `id`: null — ничего не нажимали. */
    static JSONObject state(Context c, String id) {
        SharedPreferences p = prefs(c);
        if (id == null || !id.equals(p.getString("id", null))) return null;
        long age = System.currentTimeMillis() - p.getLong("at", 0);
        String phase = p.getString("phase", "");
        // Опрос завис или телефон уснул: «отправляю» дольше минуты — уже неправда.
        if (SEND.equals(phase) && age > 60_000L) return null;
        try {
            return new JSONObject()
                .put("phase", phase)
                .put("option", p.getString("option", ""))
                .put("msg", p.getString("msg", ""));
        } catch (Exception e) {
            return null;
        }
    }

    private static void set(Context c, String id, String option, String phase, String msg) {
        prefs(c).edit()
            .putString("id", id)
            .putString("option", option)
            .putString("phase", phase)
            .putString("msg", msg == null ? "" : msg)
            .putLong("at", System.currentTimeMillis())
            .apply();
        Widgets.refreshAll(c);
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        if (!ANSWER.equals(intent.getAction())) return;
        String id = intent.getStringExtra("id");
        String option = intent.getStringExtra("option");
        if (id == null || option == null) return;
        JSONObject now = state(c, id);
        if (now != null && (SEND.equals(now.optString("phase")) || OK.equals(now.optString("phase")))) return;

        Context app = c.getApplicationContext();
        set(app, id, option, SEND, "");
        PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                JSONObject body = new JSONObject().put("id", id).put("option", option);
                Api.Reply r = Api.postJson(app, "/api/cabinet/app-answer", body);
                if (r.ok()) {
                    set(app, id, option, OK, "");
                    Haptic.tick(app);
                    // Галочка видна пару секунд, потом свежее состояние уберёт
                    // отвеченный вопрос и поднимет следующий.
                    Thread.sleep(1800);
                    try {
                        Notes.poll(app);
                    } catch (Exception ignored) {
                        NotesJob.soon(app);
                    }
                } else {
                    set(app, id, option, ERR, r.error());
                }
            } catch (Exception e) {
                set(app, id, option, ERR, "Не ушло, попробуйте ещё");
            } finally {
                pending.finish();
            }
        }, "widget-answer").start();
    }
}
