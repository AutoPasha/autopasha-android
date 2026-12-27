package ru.autopasha.app;

import android.content.Context;
import android.webkit.CookieManager;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Запросы к кабинету без окна (1.6.0): ответ кнопкой виджета и задача с
 * рабочего стола. Ходят с той же сессией, что окно приложения (куки WebView),
 * и с заголовком `x-autopasha-app` — его ждут `/api/cabinet/app-answer` и
 * `/api/cabinet/app-task` (web/lib/app-native.ts).
 */
final class Api {
    static final class Reply {
        final int code;
        final JSONObject body;

        Reply(int code, JSONObject body) {
            this.code = code;
            this.body = body;
        }

        boolean ok() {
            return code == 200 && body != null && body.optBoolean("ok");
        }

        /** Что сказать человеку, если не вышло. */
        String error() {
            if (code == 401) return "Войдите в приложение";
            if (code == -1) return "Нет сети";
            String e = body == null ? "" : body.optString("error", "");
            return e.isEmpty() ? "Не ушло, попробуйте ещё" : e;
        }
    }

    private Api() {
    }

    static Reply postJson(Context c, String path, JSONObject json) {
        return send(c, path, "application/json; charset=utf-8", json.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** Форма: текст задачи и, если есть, голосовое `.m4a`. */
    static Reply postTask(Context c, String text, byte[] voice) {
        return postTask(c, text, voice, null);
    }

    /** 1.7.0: с картинкой — снимок экрана, который Паша-ассистент приложил к задаче. */
    static Reply postTask(Context c, String text, byte[] voice, java.io.File shot) {
        return postTask(c, text, voice, shot, null);
    }

    /**
     * С ключом повтора: тот же ключ потом уходит в очередь без сети, и если
     * первая попытка дошла до сервера, а ответ потерялся, задача не ляжет дважды.
     */
    static Reply postTask(Context c, String text, byte[] voice, java.io.File shot, String key) {
        String b = "----autopasha" + System.nanoTime();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            field(out, b, "text", text == null ? "" : text);
            if (voice != null && voice.length > 0) {
                out.write(("--" + b + "\r\nContent-Disposition: form-data; name=\"voice\"; filename=\"golos.m4a\"\r\n"
                    + "Content-Type: audio/mp4\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                out.write(voice);
                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            if (shot != null && shot.isFile()) {
                out.write(("--" + b + "\r\nContent-Disposition: form-data; name=\"files\"; filename=\"ekran.jpg\"\r\n"
                    + "Content-Type: image/jpeg\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                out.write(Api.readAll(shot));
                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            out.write(("--" + b + "--\r\n").getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new Reply(-2, null);
        }
        return send(c, "/api/cabinet/app-task", "multipart/form-data; boundary=" + b, out.toByteArray(), key);
    }

    /** Часть формы: текстовое поле (file == null) или файл. */
    static final class Part {
        final String name, value, filename, type;
        final java.io.File file;

        Part(String name, String value) {
            this.name = name;
            this.value = value;
            this.filename = null;
            this.type = null;
            this.file = null;
        }

        Part(String name, java.io.File file, String filename, String type) {
            this.name = name;
            this.value = null;
            this.file = file;
            this.filename = filename;
            this.type = type;
        }
    }

    /**
     * Сообщение из очереди без сети (1.7.0, Outbox): любая форма на
     * `/api/cabinet/app-task`, ключ повтора в `x-autopasha-key` — сервер по
     * нему не пустит одну реплику дважды, если ответ потерялся по дороге.
     */
    static Reply postParts(Context c, String path, java.util.List<Part> parts, String key) {
        String b = "----autopasha" + System.nanoTime();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            for (Part p : parts) {
                if (p.file == null) {
                    field(out, b, p.name, p.value == null ? "" : p.value);
                    continue;
                }
                out.write(("--" + b + "\r\nContent-Disposition: form-data; name=\"" + p.name + "\"; filename=\""
                    + p.filename.replace("\"", "") + "\"\r\nContent-Type: " + p.type + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                try (InputStream in = new java.io.FileInputStream(p.file)) {
                    byte[] chunk = new byte[16 * 1024];
                    int n;
                    while ((n = in.read(chunk)) > 0) out.write(chunk, 0, n);
                }
                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            out.write(("--" + b + "--\r\n").getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new Reply(-2, null);
        }
        return send(c, path, "multipart/form-data; boundary=" + b, out.toByteArray(), key);
    }

    /** Файл целиком; java.nio.file.Files есть только с Android 8, а мы живём с 7. */
    static byte[] readAll(java.io.File f) throws java.io.IOException {
        try (InputStream in = new java.io.FileInputStream(f)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream((int) Math.max(32, f.length()));
            byte[] chunk = new byte[16 * 1024];
            int n;
            while ((n = in.read(chunk)) > 0) buf.write(chunk, 0, n);
            return buf.toByteArray();
        }
    }

    private static void field(OutputStream out, String b, String name, String value) throws Exception {
        out.write(("--" + b + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(value.getBytes(StandardCharsets.UTF_8));
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    private static Reply send(Context c, String path, String type, byte[] payload) {
        return send(c, path, type, payload, null);
    }

    private static Reply send(Context c, String path, String type, byte[] payload, String key) {
        HttpURLConnection http = null;
        try {
            String cookie = CookieManager.getInstance().getCookie("https://" + LauncherActivity.HOST);
            if (cookie == null || cookie.isEmpty()) return new Reply(401, null);
            http = (HttpURLConnection) new URL("https://" + LauncherActivity.HOST + path).openConnection();
            http.setConnectTimeout(10000);
            http.setReadTimeout(30000);
            http.setDoOutput(true);
            http.setRequestMethod("POST");
            http.setRequestProperty("Cookie", cookie);
            http.setRequestProperty("Content-Type", type);
            http.setRequestProperty("Accept", "application/json");
            http.setRequestProperty("x-autopasha-app", "1");
            if (key != null) http.setRequestProperty("x-autopasha-key", key);
            http.setRequestProperty("User-Agent", "AutoPashaApp/" + Notes.version(c) + " (widget)");
            http.setFixedLengthStreamingMode(payload.length);
            try (OutputStream o = http.getOutputStream()) {
                o.write(payload);
            }
            int code = http.getResponseCode();
            InputStream in = code >= 400 ? http.getErrorStream() : http.getInputStream();
            JSONObject body = null;
            if (in != null) {
                try (InputStream i = in) {
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    byte[] chunk = new byte[4096];
                    int n;
                    while ((n = i.read(chunk)) != -1) buf.write(chunk, 0, n);
                    String s = buf.toString("UTF-8");
                    if (s.startsWith("{")) body = new JSONObject(s);
                }
            }
            return new Reply(code, body);
        } catch (Exception e) {
            return new Reply(-1, null);
        } finally {
            if (http != null) http.disconnect();
        }
    }
}
