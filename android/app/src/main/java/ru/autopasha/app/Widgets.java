package ru.autopasha.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.util.ArrayMap;
import android.util.SizeF;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Map;

/**
 * Общее у всех виджетов рабочего стола (1.5.0, переделаны в 1.8.0).
 *
 * Виджетов семь, опрос один: состояние приезжает с уведомлениями
 * (`Notes.poll`, `/api/cabinet/app-notes?widget=1`, сборка —
 * web/lib/app-widget.ts) и лежит здесь одной строкой JSON. Каждый виджет
 * рисует из неё своё, своих запросов у них нет, `updatePeriodMillis` у всех
 * ноль — телефон ради виджетов не просыпается.
 *
 * 1.8.0: вид нового кабинета (Look), у каждого виджета несколько разметок под
 * размеры — на Android 12+ лаунчер сам берёт подходящую при растягивании
 * (RemoteViews по SizeF, developer.android.com/develop/ui/views/appwidgets/layouts).
 *
 * Владелец 05.12: «виджетов побольше разных и удобных и красивых».
 */
final class Widgets {
    private static final String PREFS = "widget";

    interface Painter {
        /** `width`, `height` — размер разметки в dp. */
        RemoteViews paint(Context c, Look look, JSONObject state, int width, int height);
    }

    /** Вид виджета: кто рисует, под какие размеры и что показать в списке. */
    static final class Kind {
        final Class<?> cls;
        final Painter painter;
        /** Размеры разметок в dp, от меньшего к большему. */
        final int[][] sizes;
        final int[] preview;
        final int label;
        final int about;

        Kind(Class<?> cls, Painter painter, int[][] sizes, int[] preview, int label, int about) {
            this.cls = cls;
            this.painter = painter;
            this.sizes = sizes;
            this.preview = preview;
            this.label = label;
            this.about = about;
        }
    }

    static final Kind[] KINDS = {
        new Kind(PashaWidget.class, PashaWidget::views, new int[][]{{110, 100}, {250, 100}, {250, 260}}, new int[]{320, 300},
            R.string.widget_name, R.string.widget_desc),
        new Kind(WaitsWidget.class, WaitsWidget::views, new int[][]{{110, 100}, {250, 100}, {250, 150}, {250, 260}}, new int[]{320, 200},
            R.string.widget_waits_name, R.string.widget_waits_desc),
        new Kind(SessionsWidget.class, SessionsWidget::views, new int[][]{{110, 100}, {250, 100}, {250, 240}}, new int[]{320, 170},
            R.string.widget_sessions_name, R.string.widget_sessions_desc),
        new Kind(DealsWidget.class, DealsWidget::views, new int[][]{{110, 100}, {250, 100}, {250, 150}, {250, 240}}, new int[]{320, 260},
            R.string.widget_deals_name, R.string.widget_deals_desc),
        new Kind(WeekWidget.class, WeekWidget::views, new int[][]{{110, 100}, {250, 100}}, new int[]{160, 160},
            R.string.widget_week_name, R.string.widget_week_desc),
        new Kind(VoiceWidget.class, VoiceWidget::views, new int[][]{{40, 40}, {130, 40}}, new int[]{90, 90},
            R.string.widget_voice_name, R.string.widget_voice_desc),
        new Kind(QuickWidget.class, QuickWidget::views, new int[][]{{110, 40}, {250, 40}}, new int[]{320, 80},
            R.string.widget_quick_name, R.string.widget_quick_desc),
    };

    private Widgets() {
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static void save(Context c, JSONObject w) {
        prefs(c).edit().putString("state", w.toString()).apply();
    }

    /** Последнее состояние или null, если человек ещё не входил. */
    static JSONObject state(Context c) {
        try {
            String raw = prefs(c).getString("state", null);
            return raw == null ? null : new JSONObject(raw);
        } catch (Exception e) {
            return null;
        }
    }

    static Kind kind(Class<?> cls) {
        for (Kind k : KINDS) if (k.cls == cls) return k;
        return null;
    }

    /** Стоит ли на экране хоть один виджет — тогда опрос просит состояние. */
    static boolean any(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        if (m == null) return false;
        for (Kind k : KINDS) if (m.getAppWidgetIds(new ComponentName(c, k.cls)).length > 0) return true;
        return false;
    }

    /** Перерисовать все стоящие виджеты из сохранённого состояния. */
    static void refreshAll(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        if (m == null) return;
        for (Kind k : KINDS) {
            int[] ids = m.getAppWidgetIds(new ComponentName(c, k.cls));
            if (ids.length > 0) update(c, m, ids, k.cls);
        }
    }

    static void update(Context c, AppWidgetManager m, int[] ids, Class<?> cls) {
        Kind k = kind(cls);
        if (k == null) return;
        JSONObject s = state(c);
        for (int id : ids) {
            m.updateAppWidget(id, build(c, k, Look.of(c, id), s, option(m, id, AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH),
                option(m, id, AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)));
        }
    }

    /**
     * Android 12+ — все разметки разом, выбирает лаунчер. Раньше — одна, по
     * размеру, который он назвал (в портрете высота — MAX_HEIGHT).
     */
    static RemoteViews build(Context c, Kind k, Look look, JSONObject s, int width, int height) {
        if (Build.VERSION.SDK_INT >= 31) {
            Map<SizeF, RemoteViews> all = new ArrayMap<>();
            for (int[] size : k.sizes) all.put(new SizeF(size[0], size[1]), k.painter.paint(c, look, s, size[0], size[1]));
            return new RemoteViews(all);
        }
        int[] best = best(k, width, height);
        return k.painter.paint(c, look, s, best[0], best[1]);
    }

    static int[] best(Kind k, int width, int height) {
        if (width <= 0 || height <= 0) return k.sizes[Math.min(1, k.sizes.length - 1)];
        int[] best = k.sizes[0];
        for (int[] size : k.sizes) if (size[0] <= width + 10 && size[1] <= height + 10) best = size;
        return best;
    }

    private static int option(AppWidgetManager m, int id, String key) {
        try {
            return m.getAppWidgetOptions(id).getInt(key, 0);
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * Нажатие на виджете: открыть адрес кабинета в окне приложения. Код
     * запроса у каждого нажатия свой, иначе система склеит PendingIntent'ы и
     * все кнопки поведут в одно место. Адреса только свои, с `/app`.
     */
    static PendingIntent open(Context c, String path, int code) {
        if (path == null || !path.startsWith("/app")) path = "/app";
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://" + LauncherActivity.HOST + path), c, LauncherActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return PendingIntent.getActivity(c, code, i, flags);
    }

    /** Имя сотрудника из последнего состояния; до входа — «Паша». */
    static String name(Context c) {
        JSONObject s = state(c);
        String n = s == null ? "" : s.optString("name", "");
        return n.isEmpty() ? "Паша" : n;
    }

    /** «Паша» → «Паше», «Ирида» → «Ириде», «Мария» → «Марии»; незнакомое окончание — как есть. */
    static String dative(String name) {
        if (name == null || name.isEmpty()) return "Паше";
        if (name.endsWith("ия")) return name.substring(0, name.length() - 1) + "и";
        if (name.endsWith("а") || name.endsWith("я")) return name.substring(0, name.length() - 1) + "е";
        return name;
    }

    /**
     * Пример состояния для превью в списке виджетов и на экране «Виджеты»
     * (1.6.0). Владелец 05.12: «при добавлении виджетов там тупа иконки, а у норм
     * приложений показывает виджет».
     */
    static JSONObject demo() {
        long now = System.currentTimeMillis();
        try {
            JSONArray waits = new JSONArray()
                .put(new JSONObject().put("title", "Выкладываем новую версию сайта сегодня?").put("url", "/app/queue").put("since", now - 40 * 60_000L).put("tone", "hot")
                    .put("ask", new JSONObject().put("id", "demo").put("options", new JSONArray()
                        .put(new JSONObject().put("label", "Да, выкладывай").put("decision", "approved"))
                        .put(new JSONObject().put("label", "Завтра").put("decision", "declined")))))
                .put(new JSONObject().put("title", "Доступ к почте продаж").put("url", "/app/queue").put("since", now - 3 * 3600_000L).put("tone", "warn"))
                .put(new JSONObject().put("title", "Какую картинку берём для статьи").put("url", "/app/queue").put("since", now - 26 * 3600_000L).put("tone", "hot"));
            JSONArray live = new JSONArray()
                .put(new JSONObject().put("title", "Лендинг для кофейни").put("url", "/app/sessions").put("startedAt", now - 23 * 60_000L).put("now", "правит"))
                .put(new JSONObject().put("title", "Ответы лидам с сайта").put("url", "/app/sessions").put("startedAt", now - 4 * 60_000L).put("now", "пишет в чат"));
            JSONArray deals = new JSONArray()
                .put(new JSONObject().put("title", "Доставка без ручного ввода").put("url", "/app/work").put("done", 2).put("total", 5).put("waiting", true))
                .put(new JSONObject().put("title", "Письмо про новые сорта").put("url", "/app/work").put("done", 3).put("total", 4).put("waiting", false))
                .put(new JSONObject().put("title", "Каталог, который продаёт").put("url", "/app/work").put("done", 1).put("total", 6).put("waiting", false))
                .put(new JSONObject().put("title", "Скидка постоянным").put("url", "/app/work").put("done", 4).put("total", 5).put("waiting", false));
            return new JSONObject()
                .put("name", "Паша")
                .put("tone", "ok")
                .put("headline", "Собирает лендинг для кофейни")
                .put("detail", "Ещё две задачи в очереди")
                .put("working", true)
                .put("waiting", 3)
                .put("top", "Выкладываем новую версию сайта сегодня?")
                .put("sessions", 2)
                .put("waits", waits)
                .put("live", live)
                .put("deals", deals)
                .put("dealsTotal", 4)
                .put("week", new JSONObject().put("done", 23).put("days", new JSONArray("[2,5,1,3,4,6,3]")).put("last", "Лендинг для кофейни: первый экран"))
                .put("at", now);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /**
     * Android 15+: живые превью в списке виджетов — настоящие RemoteViews на
     * примере, а не картинка. Система разрешает около двух вызовов в час,
     * поэтому — раз на версию приложения, из окна приложения. На старых Android
     * и у оболочек, которые этого не читают (HyperOS берёт `previewImage`),
     * работают картинки `widget_preview_*` из описаний.
     */
    static void publishPreviews(Context c) {
        if (Build.VERSION.SDK_INT < 35) return;
        String v = Notes.version(c);
        if (v.equals(prefs(c).getString("previews", ""))) return;
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        if (m == null) return;
        JSONObject demo = demo();
        boolean all = true;
        for (Kind k : KINDS) {
            try {
                RemoteViews rv = k.painter.paint(c, new Look(c, Look.common(c)), demo, k.preview[0], k.preview[1]);
                all &= m.setWidgetPreview(new ComponentName(c, k.cls), android.appwidget.AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN, rv);
            } catch (Exception e) {
                all = false;
            }
        }
        if (all) prefs(c).edit().putString("previews", v).apply();
    }

    /**
     * Кнопка микрофона (1.6.0): в простое — свой вид, во время записи —
     * красная «стоп» поверх (отдельный вид, чтобы цвет плитки не перекрашивал
     * запись). Касание — `VoiceService.toggle`: старт записи или «стоп и
     * отправить». После отказа прошивки — шторка, где запись идёт из окна.
     */
    static void mic(Context c, RemoteViews v, int idle, int rec, int code) {
        String ph = VoiceService.phase(c);
        boolean on = VoiceService.REC.equals(ph);
        v.setViewVisibility(idle, on ? View.GONE : View.VISIBLE);
        v.setViewVisibility(rec, on ? View.VISIBLE : View.GONE);
        PendingIntent tap = VoiceService.ERR.equals(ph) ? QuickActivity.open(c, true, code + 50) : VoiceService.toggle(c, code);
        v.setOnClickPendingIntent(idle, tap);
        v.setOnClickPendingIntent(rec, tap);
    }

    /** Строка о записи для виджетов со строкой статуса; пусто — записи нет. */
    static String voiceLine(Context c) {
        switch (VoiceService.phase(c)) {
            case VoiceService.REC:
                return "Слушаю, нажмите стоп";
            case VoiceService.SEND:
                return "Отправляю голосовую задачу…";
            case VoiceService.OK:
                return "✓ " + VoiceService.message(c);
            case VoiceService.ERR:
                return VoiceService.message(c);
            default:
                return "";
        }
    }

    /** Настроение лица по состоянию: слушает, ждёт ответа, работает, спит. */
    static int mood(Context c, JSONObject s) {
        String ph = VoiceService.phase(c);
        if (VoiceService.REC.equals(ph)) return Art.LISTEN;
        if (VoiceService.OK.equals(ph)) return Art.DONE;
        if (s == null) return Art.SLEEP;
        String tone = s.optString("tone");
        if ("bad".equals(tone) || "off".equals(tone) || "mute".equals(tone)) return Art.SLEEP;
        if (s.optInt("waiting") > 0) return Art.ASK;
        return s.optBoolean("working") || s.optInt("sessions") > 0 ? Art.WORK : Art.NORMAL;
    }

    /**
     * Цвет из темы виджета (1.7.0). На Android 12+ передаём лаунчеру ссылку на
     * ресурс, а не готовое число: цвет обоев и светлая/тёмная тема подхватятся
     * при каждой отрисовке, даже если телефон сменил обои после нашего
     * обновления. На старых — число из текущей темы.
     */
    static void tint(Context c, RemoteViews v, int id, String method, int colorRes) {
        if (Build.VERSION.SDK_INT >= 31) v.setColor(id, method, colorRes);
        else v.setInt(id, method, c.getColor(colorRes));
    }

    static String str(JSONObject o, String key) {
        return o == null || o.isNull(key) ? "" : o.optString(key, "");
    }

    static JSONArray rows(JSONObject s, String key) {
        JSONArray a = s == null ? null : s.optJSONArray(key);
        return a == null ? new JSONArray() : a;
    }

    /** «5 мин», «3 ч», «2 дн» — сколько прошло с момента `since`. */
    static String ago(long since, long now) {
        if (since <= 0 || now <= since) return "";
        long min = (now - since) / 60000;
        if (min < 1) return "сейчас";
        if (min < 60) return min + " мин";
        long h = min / 60;
        if (h < 24) return h + " ч";
        return (h / 24) + " дн";
    }

    static String plural(int n, String one, String few, String many) {
        int m10 = n % 10, m100 = n % 100;
        if (m10 == 1 && m100 != 11) return one;
        if (m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14)) return few;
        return many;
    }
}
