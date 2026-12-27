package ru.autopasha.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.webkit.CookieManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.Set;

/**
 * Уведомления приложения без Google и без RuStore: телефон сам спрашивает
 * кабинет `/api/cabinet/app-notes`, что появилось с прошлого раза, и
 * показывает это в шторке. Вход — те же куки, что у окна кабинета.
 */
final class Notes {
    static final String CHANNEL = "employee";
    private static final String PREFS = "notes";

    private Notes() {
    }

    static String version(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "0";
        }
    }

    static void channel(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, c.getString(R.string.channel_name), NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription(c.getString(R.string.channel_desc));
        c.getSystemService(NotificationManager.class).createNotificationChannel(ch);
    }

    /** Всё, что пришло до этой минуты, человек увидел в самом кабинете. */
    static void seenNow(Context c) {
        prefs(c).edit().putLong("since", System.currentTimeMillis()).apply();
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Один опрос. Вызывается из NotesJob в фоновом потоке. */
    static void poll(Context c) throws Exception {
        String cookie = CookieManager.getInstance().getCookie("https://" + LauncherActivity.HOST);
        if (cookie == null || cookie.isEmpty()) return; // ещё не входили — спрашивать не от чьего имени

        SharedPreferences p = prefs(c);
        long since = p.getLong("since", 0);
        Traffic.record(c);
        // Состояние виджета едет тем же запросом, и только если виджет стоит.
        boolean widget = Widgets.any(c);
        HttpURLConnection http = (HttpURLConnection) new URL(
            "https://" + LauncherActivity.HOST + "/api/cabinet/app-notes?since=" + since + (widget ? "&widget=1" : "")).openConnection();
        http.setConnectTimeout(15000);
        http.setReadTimeout(20000);
        http.setRequestProperty("Cookie", cookie);
        http.setRequestProperty("Accept", "application/json");
        http.setRequestProperty("User-Agent", "AutoPashaApp/" + version(c) + " (notes)");
        int code = http.getResponseCode();
        if (code != 200) {
            http.disconnect();
            return;
        }
        JSONObject body;
        try (InputStream in = http.getInputStream()) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) buf.write(chunk, 0, n);
            body = new JSONObject(buf.toString("UTF-8"));
        } finally {
            http.disconnect();
        }

        JSONObject w = body.optJSONObject("widget");
        if (w != null) {
            Widgets.save(c, w);
            Widgets.refreshAll(c);
        }

        Set<String> shown = new HashSet<>(p.getStringSet("shown", new HashSet<>()));
        JSONArray notes = body.optJSONArray("notes");
        if (notes != null && canNotify(c)) {
            for (int i = 0; i < notes.length(); i++) {
                JSONObject n = notes.getJSONObject(i);
                String id = n.optString("id");
                if (id.isEmpty() || shown.contains(id)) continue;
                show(c, n);
                shown.add(id);
            }
        }
        // Помним последние id, чтобы повтор опроса не звонил дважды; список не растёт вечно.
        if (shown.size() > 200) shown.clear();
        p.edit().putLong("since", body.optLong("now", System.currentTimeMillis())).putStringSet("shown", shown).apply();
    }

    /** После обновления изнутри: Android сам окно не открывает, зовём уведомлением. */
    static void updated(Context c, String version) {
        if (!canNotify(c)) return;
        channel(c);
        try {
            JSONObject n = new JSONObject();
            n.put("tag", "update");
            n.put("url", "/app");
            n.put("title", "АвтоПаша обновлена" + (version == null || version.isEmpty() ? "" : " до " + version));
            n.put("body", "Нажмите, чтобы открыть кабинет.");
            show(c, n);
        } catch (Exception ignored) {
        }
    }

    /** 1.7.0: сообщение из очереди без сети не ушло и само уже не уйдёт. */
    static void outboxFailed(Context c, String text, String why) {
        if (!canNotify(c)) return;
        channel(c);
        try {
            String t = text == null ? "" : text.trim();
            if (t.length() > 60) t = t.substring(0, 60) + "…";
            JSONObject n = new JSONObject();
            n.put("tag", "outbox");
            n.put("url", "/app/talk");
            n.put("title", "Сообщение не ушло: " + why);
            n.put("body", (t.isEmpty() ? "Голосовое или файл" : "«" + t + "»") + " ждёт в разговоре. Нажмите, чтобы отправить ещё раз.");
            show(c, n);
        } catch (Exception ignored) {
        }
    }

    private static boolean canNotify(Context c) {
        if (Build.VERSION.SDK_INT >= 33
            && c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        return c.getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    /** Пакетная видимость — для проверки уведомлений на стенде. */
    static void show(Context c, JSONObject n) {
        post(c, n, builder(c, n));
    }

    private static Notification.Builder builder(Context c, JSONObject n) {
        String url = n.optString("url", "/app");
        if (!url.startsWith("http")) url = "https://" + LauncherActivity.HOST + url;
        Intent open = new Intent(Intent.ACTION_VIEW, Uri.parse(url), c, LauncherActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        String tag = n.optString("tag", "note");
        PendingIntent pi = PendingIntent.getActivity(c, tag.hashCode(), open,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String title = n.optString("title", "АвтоПаша");
        String text = n.optString("body", "");
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(c, CHANNEL)
            : new Notification.Builder(c).setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL);
        b.setSmallIcon(R.drawable.ic_notification_icon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setColor(0xFFFF6A13);
        return b;
    }

    private static void post(Context c, JSONObject n, Notification.Builder b) {
        // 1.8.0: реплика — разговором с лицом Паши и полем ответа; вопрос с
        // вариантами — кнопками прямо в шторке.
        String tag = n.optString("tag", "note");
        if ("talk".equals(tag)) {
            talk(c, n, b, null);
        } else {
            JSONObject ask = n.optJSONObject("ask");
            JSONArray opts = ask == null ? null : ask.optJSONArray("options");
            for (int i = 0; opts != null && i < Math.min(3, opts.length()); i++) {
                String label = opts.optJSONObject(i).optString("label");
                b.addAction(new Notification.Action.Builder(null, label,
                    NoteActions.answer(c, n, ask.optString("id"), label, 7300 + i)).build());
            }
        }
        // Один тег — одна строка в шторке, как у веб-пушей: три вопроса не дают три строки.
        c.getSystemService(NotificationManager.class).notify(tag, 1, b.build());
    }

    /** Реплика в виде переписки; `mine` — что человек только что ответил из шторки. */
    @SuppressWarnings("deprecation")
    private static void talk(Context c, JSONObject n, Notification.Builder b, String mine) {
        String name = n.optString("title", "Паша");
        String text = n.optString("body", "");
        long now = System.currentTimeMillis();
        Notification.MessagingStyle style;
        if (Build.VERSION.SDK_INT >= 28) {
            Person pasha = new Person.Builder().setName(name).setIcon(Icon.createWithBitmap(Art.avatar(c))).setBot(true).build();
            style = new Notification.MessagingStyle(new Person.Builder().setName("Вы").build());
            style.addMessage(new Notification.MessagingStyle.Message(text, now - 1000, pasha));
            if (mine != null) style.addMessage(new Notification.MessagingStyle.Message(mine, now, (Person) null));
        } else {
            style = new Notification.MessagingStyle("Вы");
            style.addMessage(text, now - 1000, name);
            if (mine != null) style.addMessage(mine, now, (CharSequence) null);
        }
        b.setStyle(style).setLargeIcon(Art.avatar(c)).setCategory(Notification.CATEGORY_MESSAGE);
        RemoteInput input = new RemoteInput.Builder(NoteActions.TEXT).setLabel("Ответить " + Widgets.dative(name)).build();
        Notification.Action.Builder reply = new Notification.Action.Builder(null, "Ответить", NoteActions.reply(c, n, 7400)).addRemoteInput(input);
        if (Build.VERSION.SDK_INT >= 29) reply.setAllowGeneratedReplies(false);
        b.addAction(reply.build());
    }

    static void answering(Context c, JSONObject n, String line) {
        c.getSystemService(NotificationManager.class).notify(n.optString("tag", "note"), 1,
            builder(c, n).setOnlyAlertOnce(true).setSubText(line).build());
    }

    static void answered(Context c, JSONObject n, String line) {
        Notification.Builder b = builder(c, n).setOnlyAlertOnce(true).setSubText(line);
        if (Build.VERSION.SDK_INT >= 26) b.setTimeoutAfter(6000);
        c.getSystemService(NotificationManager.class).notify(n.optString("tag", "note"), 1, b.build());
    }

    static void answerFailed(Context c, JSONObject n, String why) {
        post(c, n, builder(c, n).setOnlyAlertOnce(true).setSubText(why));
    }

    static void replied(Context c, JSONObject n, String mine) {
        Notification.Builder b = builder(c, n).setOnlyAlertOnce(true);
        talk(c, n, b, mine);
        c.getSystemService(NotificationManager.class).notify(n.optString("tag", "talk"), 1, b.build());
    }
}
