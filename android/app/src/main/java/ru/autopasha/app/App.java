package ru.autopasha.app;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Process;
import android.os.SystemClock;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewStartUpConfig;
import androidx.webkit.WebViewStartUpResult;
import androidx.webkit.WebViewStartupException;
import androidx.webkit.WebViewOutcomeReceiver;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.concurrent.Executors;

/**
 * Быстрый старт (1.7.0, Владелец 10.12, пункт 8: «нажал иконку — уже кабинет»).
 *
 * 1. Движок WebView начинает подниматься в фоне с первой миллисекунды жизни
 *    процесса (WebViewCompat.startUpWebView, androidx.webkit 1.16+), пока
 *    система создаёт окно. Раньше вся загрузка Chromium шла на главном потоке
 *    в момент `new WebView()` и держала заставку.
 *    https://developer.android.com/reference/androidx/webkit/WebViewCompat#startUpWebView
 * 2. Профиль запуска (src/main/baseline-prof.txt + profileinstaller): код
 *    приложения компилируется заранее и при установке APK с сайта.
 * 3. Заставка держится до первой отрисовки кабинета, а не до пустого окна.
 *
 * И замер: сколько прошло от запуска процесса до первой отрисовки страницы.
 * Последние 10 запусков — в «Настройки → Приложение» кабинета
 * (`AutoPashaApp.startup()`), чтобы цифру было видно на живом телефоне.
 */
public class App extends Application {
    private static final String PREFS = "startup";
    /** Время запуска процесса по uptimeMillis; -1 — уже посчитали этот запуск. */
    private static volatile long processStart = -1;
    private static volatile long engineUiMs = -1;

    @Override
    public void onCreate() {
        super.onCreate();
        processStart = Process.getStartUptimeMillis();
        warmWebView(this);
    }

    private static void warmWebView(Context c) {
        try {
            WebViewStartUpConfig cfg = new WebViewStartUpConfig.Builder(Executors.newSingleThreadExecutor()).build();
            WebViewCompat.startUpWebView(c, cfg, new WebViewOutcomeReceiver<WebViewStartUpResult, WebViewStartupException>() {
                @Override
                public void onResult(WebViewStartUpResult r) {
                    Long ui = r.getTotalTimeInUiThreadMillis();
                    engineUiMs = ui == null ? -1 : ui;
                }

                @Override
                public void onError(WebViewStartupException e) {
                    // Старый WebView без фонового старта: окно поднимет его как раньше.
                }
            });
        } catch (Throwable ignored) {
            // То же: фоновый старт — ускорение, а не условие работы.
        }
    }

    private static volatile String kind = "cold";

    /**
     * Окно создано. Если процесс поднялся давно (его будил опрос уведомлений
     * или очередь без сети) или жив с прошлого раза, считаем от создания окна:
     * человек ждал только это.
     */
    static void windowCreated() {
        long now = SystemClock.uptimeMillis();
        if (processStart < 0 || now - processStart > 5000) {
            processStart = now;
            kind = "warm";
        }
    }

    /** Первая отрисовка кабинета: записать, сколько ждал человек. Считается один раз на процесс. */
    static void firstPaint(Context c) {
        long start = processStart;
        if (start < 0) return;
        processStart = -1;
        long ms = SystemClock.uptimeMillis() - start;
        if (ms <= 0 || ms > 120_000) return;
        try {
            SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            JSONArray old = new JSONArray(p.getString("last", "[]"));
            JSONArray now = new JSONArray();
            for (int i = Math.max(0, old.length() - 9); i < old.length(); i++) now.put(old.get(i));
            now.put(new JSONObject().put("ms", ms).put("at", System.currentTimeMillis())
                .put("engine", engineUiMs).put("kind", kind).put("v", Notes.version(c)));
            p.edit().putString("last", now.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** {"last":[{ms,at,engine,v}…],"median":840} — для страницы настроек. */
    static String stats(Context c) {
        try {
            JSONArray last = new JSONArray(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("last", "[]"));
            long[] ms = new long[last.length()];
            for (int i = 0; i < ms.length; i++) ms[i] = last.getJSONObject(i).optLong("ms");
            Arrays.sort(ms);
            JSONObject o = new JSONObject().put("last", last);
            if (ms.length > 0) o.put("median", ms[ms.length / 2]);
            return o.toString();
        } catch (Exception e) {
            return "{\"last\":[]}";
        }
    }
}
