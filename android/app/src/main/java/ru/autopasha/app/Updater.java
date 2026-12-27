package ru.autopasha.app;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Обновление приложения изнутри. Два канала — по тому, кто поставил приложение:
 *
 * - из RuStore (установщик `ru.vk.store`) — обновляет сам магазин, своей загрузки
 *   и плашки нет, так требуют правила магазина;
 * - с сайта и всё остальное — сервер отдаёт описание опубликованной версии
 *   (`/api/public/android`: versionCode, версия, адрес APK, SHA-256, размер),
 *   приложение при запуске и не чаще раза в сутки сверяет versionCode, по
 *   кнопке качает APK, сверяет размер, SHA-256, имя пакета, версию и ключ
 *   подписи и ставит через `PackageInstaller`. Подтверждает установку сам
 *   человек в окне Android; принудительного обновления нет.
 *
 * Предложение рисует страница кабинета плашкой (`UpdateSheet`), кнопки
 * приходят сюда сообщениями `AutoPashaUpdate`.
 */
final class Updater {
    static final String FEED = "https://" + LauncherActivity.HOST + "/api/public/android";
    static final String RUSTORE = "ru.vk.store";
    /** Адрес описания версии для прогона на эмуляторе: только хост-машина эмулятора. */
    static final String EXTRA_FEED = "ap_update_feed";
    static final String EXTRA_CMD = "ap_update_cmd";
    static final String ACTION_STATUS = "ru.autopasha.app.UPDATE_STATUS";
    private static final String TEST_HOST = "10.0.2.2";
    private static final long DAY = 24L * 60 * 60 * 1000;
    /**
     * Как часто спрашивать сайт самому. Было раз в сутки: Владелец 05.12 поставил
     * 1.3.0 утром, 1.5.0 вышла через пять часов, и плашка не пришла бы до утра.
     * Ответ сайта — триста байт, раз в час не стоит ничего.
     */
    private static final long CHECK_EVERY = 60L * 60 * 1000;
    private static final String PREFS = "update";
    private static final String TAG = "ApUpdate";

    interface Ui {
        Activity activity();

        void render(String json);
    }

    private static Updater instance;

    static synchronized Updater get(Context c) {
        if (instance == null) instance = new Updater(c.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Ui ui;

    /** idle, checking, available, downloading, permission, installing, ready, failed */
    private String state = "idle";
    private String channel = "site";
    private JSONObject offer;
    private int progress;
    private String error;
    private File apk;
    private String feedOverride;

    private Updater(Context app) {
        this.app = app;
    }

    // ---------- вход из окна ----------

    void attach(Ui ui) {
        this.ui = ui;
        push();
    }

    void detach(Ui ui) {
        if (this.ui == ui) this.ui = null;
    }

    /** Адрес описания версии из запуска на эмуляторе (adb am start --es ap_update_feed ...). */
    void feedFrom(Intent intent) {
        String f = intent == null ? null : intent.getStringExtra(EXTRA_FEED);
        if (f == null) return;
        Uri u = Uri.parse(f);
        if ("http".equals(u.getScheme()) && TEST_HOST.equals(u.getHost())) {
            feedOverride = f;
            if ("hidden".equals(state)) state = "idle";
        }
    }

    /** Кнопка плашки из прогона на эмуляторе (--es ap_update_cmd start), только вместе с тестовым адресом. */
    void commandFrom(Intent intent) {
        String cmd = intent == null ? null : intent.getStringExtra(EXTRA_CMD);
        if (cmd != null && feedOverride != null) command(cmd);
    }

    /** При запуске и возврате в окно. Сеть — не чаще раза в час. */
    void check() {
        if (busy()) {
            push();
            return;
        }
        if ("permission".equals(state)) {
            // Вернулись из настроек «Установка неизвестных приложений».
            if (canInstall()) install();
            else push();
            return;
        }
        if (!"idle".equals(state)) {
            push();
            return;
        }
        channel = RUSTORE.equals(installer()) ? "rustore" : "site";
        // Установки из RuStore обновляет сам магазин.
        if ("rustore".equals(channel)) return;
        SharedPreferences p = prefs();
        long now = System.currentTimeMillis();
        if (feedOverride == null && now - p.getLong("checkedAt", 0) < CHECK_EVERY) {
            offerFrom(p.getString("offer", null));
            return;
        }
        state = "checking";
        final String feed = feedOverride != null ? feedOverride : FEED;
        new Thread(() -> {
            String body = null;
            try {
                byte[] got = get(feed);
                if (got != null) body = new String(got, "UTF-8");
            } catch (Throwable t) {
                android.util.Log.w(TAG, "описание версии не получено: " + t);
            }
            final String b = body;
            main.post(() -> {
                state = "idle";
                if (b == null) return; // нет связи — спросим при следующем запуске
                JSONObject o = parseOffer(b, feed);
                prefs().edit().putLong("checkedAt", System.currentTimeMillis())
                    .putString("offer", o == null ? null : o.toString()).apply();
                offerFrom(o == null ? null : o.toString());
            });
        }, "ap-update-check").start();
    }

    /** Кнопки плашки. */
    void command(String cmd) {
        switch (cmd) {
            case "start":
                if ("ready".equals(state) && apk != null && apk.exists()) {
                    install();
                } else if ("available".equals(state) || "failed".equals(state)) {
                    download();
                }
                break;
            case "install":
                if (apk != null && apk.exists()) {
                    install();
                }
                break;
            case "permission":
                openPermission();
                break;
            case "check":
                // Кнопка «Проверить обновление» в кабинете: спросить сайт сейчас,
                // мимо часового промежутка и прежнего «Позже».
                if (busy() || "permission".equals(state) || "ready".equals(state)) {
                    push();
                    break;
                }
                prefs().edit().remove("checkedAt").remove("laterCode").remove("laterAt").apply();
                state = "idle";
                check();
                break;
            case "later":
                if (offer != null) {
                    prefs().edit().putLong("laterCode", offer.optLong("versionCode"))
                        .putLong("laterAt", System.currentTimeMillis()).apply();
                }
                if (!busy()) state = "hidden";
                push();
                break;
            case "state":
                push();
                break;
            default:
                break;
        }
    }

    // ---------- описание версии с сайта ----------

    private JSONObject parseOffer(String body, String feed) {
        try {
            JSONObject o = new JSONObject(body);
            if (!o.optBoolean("launched", false)) return null;
            if (!app.getPackageName().equals(o.optString("packageName"))) return null;
            long code = o.optLong("versionCode", 0);
            String sha = o.optString("sha256", "").toLowerCase(Locale.ROOT);
            String url = o.optString("apk", "");
            if (code <= 0 || !sha.matches("[0-9a-f]{64}")) return null;
            Uri apkUri = Uri.parse(url);
            Uri feedUri = Uri.parse(feed);
            boolean ours = "https".equals(apkUri.getScheme()) && LauncherActivity.HOST.equals(apkUri.getHost());
            boolean sameTest = feedOverride != null && TEST_HOST.equals(apkUri.getHost())
                && String.valueOf(feedUri.getScheme()).equals(apkUri.getScheme())
                && feedUri.getPort() == apkUri.getPort();
            if (!ours && !sameTest) return null;
            JSONObject r = new JSONObject();
            r.put("versionCode", code);
            r.put("version", o.optString("version", ""));
            r.put("apk", url);
            r.put("sha256", sha);
            r.put("size", o.optLong("size", 0));
            return r;
        } catch (Throwable t) {
            return null;
        }
    }

    private void offerFrom(String json) {
        offer = null;
        if (json != null) {
            try {
                JSONObject o = new JSONObject(json);
                if (o.optLong("versionCode") > currentCode()) offer = o;
            } catch (Throwable ignored) {
            }
        }
        if (offer == null) {
            state = "idle";
            push();
            return;
        }
        SharedPreferences p = prefs();
        boolean snoozed = feedOverride == null && p.getLong("laterCode", -1) == offer.optLong("versionCode")
            && System.currentTimeMillis() - p.getLong("laterAt", 0) < DAY;
        state = snoozed ? "hidden" : "available";
        if (resumeAfterPermission()) return;
        push();
    }

    /**
     * Android 11+ перезапускает приложение, когда человек включает «установку из
     * этого источника». Файл уже скачан и проверен — после перезапуска сразу
     * ставим его, а не начинаем с «Обновить» и новой загрузки.
     */
    private boolean resumeAfterPermission() {
        long code = offer.optLong("versionCode");
        if (prefs().getLong("permissionCode", -1) != code || !canInstall()) return false;
        final File f = new File(new File(app.getCacheDir(), "update"), "avtopasha-" + code + ".apk");
        if (!f.exists()) return false;
        prefs().edit().remove("permissionCode").apply();
        final JSONObject o = offer;
        state = "downloading";
        progress = 99;
        push();
        new Thread(() -> {
            String err;
            try {
                MessageDigest sha = MessageDigest.getInstance("SHA-256");
                try (InputStream in = new FileInputStream(f)) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) sha.update(buf, 0, n);
                }
                err = hex(sha.digest()).equals(o.optString("sha256")) ? verify(o, f) : "файл изменился";
            } catch (Throwable t) {
                err = String.valueOf(t);
            }
            final String e = err;
            main.post(() -> {
                if (e != null) {
                    android.util.Log.w(TAG, "после разрешения файл не годится: " + e);
                    f.delete();
                    state = "available";
                    push();
                    return;
                }
                apk = f;
                install();
            });
        }, "ap-update-resume").start();
        return true;
    }

    // ---------- загрузка и проверка ----------

    private void download() {
        if (offer == null) return;
        state = "downloading";
        progress = 0;
        error = null;
        push();
        final JSONObject o = offer;
        new Thread(() -> {
            File dir = new File(app.getCacheDir(), "update");
            File f = new File(dir, "avtopasha-" + o.optLong("versionCode") + ".apk");
            String err;
            try {
                dir.mkdirs();
                File[] old = dir.listFiles();
                if (old != null) for (File x : old) if (!x.equals(f)) x.delete();
                err = fetch(o, f);
                if (err == null) err = verify(o, f);
            } catch (Throwable t) {
                android.util.Log.w(TAG, "загрузка обновления: " + t);
                err = "Не удалось загрузить обновление. Проверьте интернет и попробуйте ещё раз.";
            }
            if (err != null) f.delete();
            final String e = err;
            main.post(() -> {
                if (e != null) {
                    state = "failed";
                    error = e;
                    push();
                    return;
                }
                apk = f;
                install();
            });
        }, "ap-update-download").start();
    }

    private String fetch(JSONObject o, File f) throws Exception {
        HttpURLConnection http = (HttpURLConnection) new URL(o.getString("apk")).openConnection();
        http.setConnectTimeout(20000);
        http.setReadTimeout(30000);
        http.setInstanceFollowRedirects(false);
        http.setRequestProperty("User-Agent", "AutoPashaApp/" + Notes.version(app) + " (update)");
        int code = http.getResponseCode();
        if (code != 200) {
            http.disconnect();
            return "Сайт не отдал файл обновления (" + code + "). Попробуйте позже.";
        }
        long total = o.optLong("size", 0);
        if (total <= 0) total = http.getContentLengthLong();
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        long done = 0;
        int last = -1;
        try (InputStream in = http.getInputStream(); OutputStream out = new FileOutputStream(f)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                sha.update(buf, 0, n);
                done += n;
                if (total > 0) {
                    final int pct = (int) Math.min(99, done * 100 / total);
                    if (pct != last) {
                        last = pct;
                        main.post(() -> {
                            progress = pct;
                            push();
                        });
                    }
                }
            }
        } finally {
            http.disconnect();
        }
        long size = o.optLong("size", 0);
        if (size > 0 && done != size) return "Файл обновления загрузился не целиком. Попробуйте ещё раз.";
        if (!hex(sha.digest()).equals(o.getString("sha256"))) {
            return "Файл обновления не совпал с опубликованным. Ставить его не будем — попробуйте позже.";
        }
        return null;
    }

    /** Тот же пакет, та же версия, что в описании, и тот же ключ подписи, что у установленного. */
    @SuppressWarnings("deprecation")
    private String verify(JSONObject o, File f) {
        PackageManager pm = app.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo got = pm.getPackageArchiveInfo(f.getPath(), flags);
        String bad = "Файл обновления не прошёл проверку. Ставить его не будем — попробуйте позже.";
        if (got == null || !app.getPackageName().equals(got.packageName)) return bad;
        if (code(got) != o.optLong("versionCode") || code(got) <= currentCode()) return bad;
        Set<String> theirs = certs(got);
        if (theirs.isEmpty() && Build.VERSION.SDK_INT < 28) return null; // старый Android не читает подпись файла; сверит сам при установке
        try {
            Set<String> mine = certs(pm.getPackageInfo(app.getPackageName(), flags));
            for (String c : theirs) if (mine.contains(c)) return null;
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        return bad;
    }

    @SuppressWarnings("deprecation")
    private static Set<String> certs(PackageInfo pi) {
        Set<String> out = new HashSet<>();
        Signature[] sigs = null;
        if (Build.VERSION.SDK_INT >= 28 && pi.signingInfo != null) {
            sigs = pi.signingInfo.hasMultipleSigners() ? pi.signingInfo.getApkContentsSigners()
                : pi.signingInfo.getSigningCertificateHistory();
        } else {
            sigs = pi.signatures;
        }
        if (sigs == null) return out;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (Signature s : sigs) out.add(hex(md.digest(s.toByteArray())));
        } catch (Exception ignored) {
        }
        return out;
    }

    // ---------- установка ----------

    private boolean canInstall() {
        return Build.VERSION.SDK_INT < 26 || app.getPackageManager().canRequestPackageInstalls();
    }

    private void openPermission() {
        Activity a = ui == null ? null : ui.activity();
        if (a == null || Build.VERSION.SDK_INT < 26) return;
        try {
            a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + app.getPackageName())));
        } catch (Throwable t) {
            error = "Откройте Настройки → Приложения → АвтоПаша → Установка неизвестных приложений и разрешите.";
            push();
        }
    }

    private void install() {
        if (apk == null || !apk.exists()) {
            state = "failed";
            error = "Файл обновления пропал. Загрузим его заново.";
            push();
            return;
        }
        if (!canInstall()) {
            // Android 8+: ставить пакеты приложению разрешает сам человек, один раз.
            state = "permission";
            prefs().edit().putLong("permissionCode", offer == null ? -1 : offer.optLong("versionCode")).apply();
            push();
            return;
        }
        state = "installing";
        error = null;
        push();
        try {
            PackageInstaller pi = app.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(app.getPackageName());
            params.setSize(apk.length());
            int id = pi.createSession(params);
            try (PackageInstaller.Session s = pi.openSession(id)) {
                try (InputStream in = new FileInputStream(apk); OutputStream out = s.openWrite("base.apk", 0, apk.length())) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    s.fsync(out);
                }
                Intent i = new Intent(app, UpdateReceiver.class).setAction(ACTION_STATUS);
                int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                PendingIntent done = PendingIntent.getBroadcast(app, id, i, fl);
                prefs().edit().putLong("installingCode", offer == null ? 0 : offer.optLong("versionCode"))
                    .putString("installingVersion", offer == null ? "" : offer.optString("version")).apply();
                s.commit(done.getIntentSender());
            }
        } catch (Throwable t) {
            android.util.Log.w(TAG, "сессия установки: " + t);
            state = "failed";
            error = "Android не принял обновление. Попробуйте ещё раз.";
            push();
        }
    }

    /** Ответ PackageInstaller (UpdateReceiver). */
    void onStatus(Context c, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm == null) return;
            Activity a = ui == null ? null : ui.activity();
            try {
                if (a != null) {
                    a.startActivity(confirm);
                } else {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(confirm);
                }
            } catch (Throwable t) {
                state = "ready";
                push();
            }
            return;
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            state = "idle";
            push();
            return;
        }
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            // Человек нажал «Отмена» в окне Android: файл проверен, можно поставить позже.
            state = "ready";
            error = null;
        } else {
            state = "failed";
            String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            error = status == PackageInstaller.STATUS_FAILURE_STORAGE
                ? "Не хватает места на телефоне. Освободите немного и попробуйте снова."
                : status == PackageInstaller.STATUS_FAILURE_CONFLICT || status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE
                ? "Android не поставил обновление поверх этой версии" + (msg == null ? "." : ": " + msg)
                : "Android не поставил обновление" + (msg == null ? "." : ": " + msg);
        }
        push();
    }

    /** После замены пакета: уведомление «обновлено» и уборка файла. */
    static void replaced(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long code = p.getLong("installingCode", 0);
        String version = p.getString("installingVersion", "");
        p.edit().remove("installingCode").remove("installingVersion").remove("offer").remove("checkedAt").apply();
        File dir = new File(c.getCacheDir(), "update");
        File[] old = dir.listFiles();
        if (old != null) for (File x : old) x.delete();
        if (code > 0 && code == currentCode(c)) Notes.updated(c, version);
    }

    // ---------- плашка ----------

    private boolean busy() {
        return "checking".equals(state) || "downloading".equals(state) || "installing".equals(state);
    }

    String json() {
        try {
            JSONObject j = new JSONObject();
            j.put("state", state);
            j.put("channel", channel);
            j.put("current", Notes.version(app));
            if (offer != null) {
                j.put("version", offer.optString("version"));
                j.put("size", offer.optLong("size"));
            }
            j.put("progress", progress);
            if (error != null) j.put("error", error);
            return j.toString();
        } catch (Exception e) {
            return "{\"state\":\"idle\"}";
        }
    }

    private void push() {
        android.util.Log.i(TAG, json());
        Ui u = ui;
        if (u != null) u.render(json());
    }

    // ---------- мелочи ----------

    private SharedPreferences prefs() {
        return app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private long currentCode() {
        return currentCode(app);
    }

    static long currentCode(Context c) {
        try {
            return code(c.getPackageManager().getPackageInfo(c.getPackageName(), 0));
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    @SuppressWarnings("deprecation")
    private static long code(PackageInfo pi) {
        return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
    }

    @SuppressWarnings("deprecation")
    private String installer() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                return app.getPackageManager().getInstallSourceInfo(app.getPackageName()).getInstallingPackageName();
            }
            return app.getPackageManager().getInstallerPackageName(app.getPackageName());
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] get(String url) throws Exception {
        HttpURLConnection http = (HttpURLConnection) new URL(url).openConnection();
        http.setConnectTimeout(15000);
        http.setReadTimeout(15000);
        http.setRequestProperty("Accept", "application/json");
        try {
            if (http.getResponseCode() != 200) return null;
            try (InputStream in = http.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0 && out.size() < 64 * 1024) out.write(buf, 0, n);
                return out.toByteArray();
            }
        } finally {
            http.disconnect();
        }
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(String.format(Locale.ROOT, "%02x", x));
        return s.toString();
    }
}
