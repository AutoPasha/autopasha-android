package ru.autopasha.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.TrafficStats;
import android.os.Process;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * Сколько трафика тратит само приложение — по дням (с 1.3.0).
 *
 * Владелец 05.12: «АвтоПаша съедает шесть гигабайт трафика за день». Android
 * считает байты по uid приложения (`TrafficStats`, сюда входит и WebView
 * кабинета: сеть WebView идёт из процесса приложения). Счётчик системы
 * копится с загрузки телефона, поэтому храним прошлое показание и раскладываем
 * прирост по дням. Кабинет показывает итог строкой в «Уведомлениях»
 * (`AutoPashaApp.traffic()` → `components/push.tsx`).
 */
final class Traffic {
    private static final String PREFS = "traffic";
    private static final int KEEP_DAYS = 14;

    private Traffic() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String day(Date d) {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d);
    }

    private static long now() {
        int uid = Process.myUid();
        long rx = TrafficStats.getUidRxBytes(uid);
        long tx = TrafficStats.getUidTxBytes(uid);
        if (rx == TrafficStats.UNSUPPORTED || tx == TrafficStats.UNSUPPORTED) return -1;
        return rx + tx;
    }

    /** Добавить прирост с прошлого показания к сегодняшнему дню. */
    static synchronized void record(Context c) {
        long cur = now();
        if (cur < 0) return;
        SharedPreferences p = prefs(c);
        long last = p.getLong("last", -1);
        // Телефон перезагрузился — счётчик системы начался с нуля.
        long delta = last < 0 ? 0 : cur >= last ? cur - last : cur;
        String key = "d:" + day(new Date());
        SharedPreferences.Editor e = p.edit().putLong("last", cur);
        if (delta > 0) e.putLong(key, p.getLong(key, 0) + delta);
        // Старше двух недель не держим.
        Calendar old = Calendar.getInstance();
        old.add(Calendar.DAY_OF_YEAR, -KEEP_DAYS);
        String floor = "d:" + day(old.getTime());
        for (String k : p.getAll().keySet()) {
            if (k.startsWith("d:") && k.compareTo(floor) < 0) e.remove(k);
        }
        e.apply();
    }

    /** `{version, today, week, days:[{day, bytes}]}` за 7 дней, новые первыми. */
    static String json(Context c) {
        record(c);
        SharedPreferences p = prefs(c);
        JSONObject o = new JSONObject();
        try {
            JSONArray days = new JSONArray();
            long week = 0;
            Calendar cal = Calendar.getInstance();
            for (int i = 0; i < 7; i++) {
                String d = day(cal.getTime());
                long b = p.getLong("d:" + d, 0);
                week += b;
                days.put(new JSONObject().put("day", d).put("bytes", b));
                cal.add(Calendar.DAY_OF_YEAR, -1);
            }
            o.put("version", Notes.version(c));
            o.put("today", days.getJSONObject(0).getLong("bytes"));
            o.put("week", week);
            o.put("days", days);
        } catch (Exception ignored) {
        }
        return o.toString();
    }
}
