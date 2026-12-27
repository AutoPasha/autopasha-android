package ru.autopasha.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Отправка без сети (1.7.0, Владелец 10.12, пункт 9).
 *
 * Написал или наговорил в метро — сообщение ложится сюда, на телефон, и
 * уходит само, когда появится связь. Очередь — папка `files/outbox`: на
 * каждое сообщение каталог с `meta.json` и файлами (голос, вложения).
 * Отправляет JobScheduler с условием «есть сеть»: система сама разбудит
 * задачу, когда связь появится, даже если приложение закрыто, и переживёт
 * перезагрузку. Так Android советует делать отложенную отправку
 * (https://developer.android.com/develop/background-work/background-tasks/persistent);
 * WorkManager — та же JobScheduler под капотом, отдельная библиотека не нужна.
 *
 * Повтор не задвоит реплику: у сообщения свой ключ, сервер узнаёт повтор по
 * `x-autopasha-key` (web/app/api/cabinet/app-task). Сообщения уходят по
 * порядку: следующее ждёт, пока уйдёт предыдущее.
 */
final class Outbox {
    static final long MAX_BYTES = 25L * 1024 * 1024;
    private static final int JOB = 7101;

    private Outbox() {
    }

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "outbox");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    /**
     * Положить сообщение. `msg` — как у поля ввода кабинета: text, asTask,
     * projectKey, replyTo, plan; voice и files — {name, type, data(base64)}.
     * Возвращает id или текст ошибки с префиксом «!».
     */
    static synchronized String add(Context c, JSONObject msg) {
        try {
            String id = System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0, 8);
            File d = new File(dir(c), id);
            if (!d.mkdirs()) return "!не удалось сохранить";
            JSONObject meta = new JSONObject();
            meta.put("id", id);
            // Ключ повтора задаёт тот, кто уже пробовал отправить сам (шторка, виджет):
            // если первая попытка дошла, а ответ потерялся, сервер узнает повтор.
            String key = msg.optString("key", "");
            meta.put("key", key.isEmpty() ? UUID.randomUUID().toString() : key);
            meta.put("created", System.currentTimeMillis());
            meta.put("text", msg.optString("text", ""));
            meta.put("asTask", msg.optBoolean("asTask"));
            for (String k : new String[]{"projectKey", "replyTo", "plan"}) {
                String v = msg.optString(k, "");
                if (!v.isEmpty()) meta.put(k, v);
            }
            long total = 0;
            JSONArray files = new JSONArray();
            JSONObject voice = msg.optJSONObject("voice");
            if (voice != null) {
                File f = save(d, "voice", voice);
                total += f.length();
                files.put(new JSONObject().put("field", "voice").put("path", f.getName())
                    .put("name", voice.optString("name", "golos.m4a")).put("type", voice.optString("type", "audio/mp4")));
            }
            JSONArray in = msg.optJSONArray("files");
            for (int i = 0; in != null && i < in.length(); i++) {
                JSONObject f0 = in.getJSONObject(i);
                File f = save(d, "file" + i, f0);
                total += f.length();
                files.put(new JSONObject().put("field", "files").put("path", f.getName())
                    .put("name", f0.optString("name", "file" + i)).put("type", f0.optString("type", "application/octet-stream")));
            }
            if (total > MAX_BYTES) {
                wipe(d);
                return "!вложения больше 25 МБ — без сети не сохраню";
            }
            meta.put("files", files);
            write(new File(d, "meta.json"), meta.toString());
            schedule(c);
            return id;
        } catch (Exception e) {
            return "!не удалось сохранить";
        }
    }

    /** Задача из шторки, виджета «Голос» или от ассистента, когда сети нет. */
    static String addTask(Context c, String text, byte[] voice, File shot, String key) {
        try {
            JSONObject m = new JSONObject().put("text", text == null ? "" : text).put("asTask", true);
            if (key != null && !key.isEmpty()) m.put("key", key);
            if (voice != null && voice.length > 0) {
                m.put("voice", new JSONObject().put("name", "golos.m4a").put("type", "audio/mp4")
                    .put("data", Base64.encodeToString(voice, Base64.NO_WRAP)));
            }
            if (shot != null && shot.isFile()) {
                byte[] b = Api.readAll(shot);
                m.put("files", new JSONArray().put(new JSONObject().put("name", "ekran.jpg").put("type", "image/jpeg")
                    .put("data", Base64.encodeToString(b, Base64.NO_WRAP))));
            }
            return add(c, m);
        } catch (Exception e) {
            return "!не удалось сохранить";
        }
    }

    /** То, что ждёт отправки, по порядку: id, text, created, error. Для плашки в чате. */
    static synchronized JSONArray list(Context c) {
        JSONArray out = new JSONArray();
        for (File d : items(c)) {
            JSONObject m = meta(d);
            if (m == null) continue;
            try {
                JSONObject o = new JSONObject();
                o.put("id", m.optString("id"));
                o.put("text", m.optString("text"));
                o.put("created", m.optLong("created"));
                o.put("files", m.optJSONArray("files") == null ? 0 : m.optJSONArray("files").length());
                o.put("voice", m.toString().contains("\"field\":\"voice\""));
                if (m.has("error")) o.put("error", m.optString("error"));
                out.put(o);
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    static synchronized boolean cancel(Context c, String id) {
        File d = new File(dir(c), id.replace("/", "").replace("..", ""));
        if (!d.isDirectory()) return false;
        wipe(d);
        return true;
    }

    /** Ошибка, на которой застряло сообщение, снята: попробовать ещё раз. */
    static synchronized void retry(Context c, String id) {
        File d = new File(dir(c), id.replace("/", "").replace("..", ""));
        JSONObject m = meta(d);
        if (m == null) return;
        m.remove("error");
        try {
            write(new File(d, "meta.json"), m.toString());
        } catch (Exception ignored) {
        }
        schedule(c);
    }

    static int pending(Context c) {
        return items(c).size();
    }

    static void schedule(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null) return;
        js.schedule(new JobInfo.Builder(JOB, new ComponentName(c, Job.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setBackoffCriteria(15_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .setPersisted(true)
            .build());
    }

    /**
     * Отправить всё по порядку. true — что-то осталось и стоит повторить позже
     * (сеть пропала, сервер не ответил); сообщение с ошибкой, которую повтор не
     * исправит (вышли из кабинета, слишком большой файл), не держит остальные.
     */
    static boolean flush(Context c) {
        boolean retry = false;
        int sent = 0;
        for (File d : items(c)) {
            JSONObject m;
            synchronized (Outbox.class) {
                m = meta(d);
            }
            if (m == null || m.has("error")) continue;
            List<Api.Part> parts = new ArrayList<>();
            parts.add(new Api.Part("text", m.optString("text")));
            parts.add(new Api.Part("asTask", m.optBoolean("asTask") ? "1" : "0"));
            for (String k : new String[]{"projectKey", "replyTo", "plan"}) {
                if (m.has(k)) parts.add(new Api.Part(k, m.optString(k)));
            }
            JSONArray files = m.optJSONArray("files");
            for (int i = 0; files != null && i < files.length(); i++) {
                JSONObject f = files.optJSONObject(i);
                parts.add(new Api.Part(f.optString("field"), new File(d, f.optString("path")), f.optString("name"), f.optString("type")));
            }
            Api.Reply r = Api.postParts(c, "/api/cabinet/app-task", parts, m.optString("key"));
            if (r.ok()) {
                synchronized (Outbox.class) {
                    wipe(d);
                }
                sent++;
                continue;
            }
            if (r.code == -1 || r.code >= 500) {
                retry = true;
                break; // по порядку: следующее не обгоняет застрявшее
            }
            try {
                m.put("error", r.error());
                synchronized (Outbox.class) {
                    write(new File(d, "meta.json"), m.toString());
                }
            } catch (Exception ignored) {
            }
            Notes.outboxFailed(c, m.optString("text"), r.error());
        }
        if (sent > 0) {
            Haptic.tick(c);
            LauncherActivity.outboxChanged();
        }
        return retry;
    }

    private static List<File> items(Context c) {
        File[] all = dir(c).listFiles(File::isDirectory);
        if (all == null) return new ArrayList<>();
        Arrays.sort(all, (a, b) -> a.getName().compareTo(b.getName()));
        return new ArrayList<>(Arrays.asList(all));
    }

    private static JSONObject meta(File d) {
        try {
            File f = new File(d, "meta.json");
            if (!f.isFile()) return null;
            return new JSONObject(new String(Api.readAll(f), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    private static File save(File d, String name, JSONObject f) throws Exception {
        File out = new File(d, name);
        try (FileOutputStream o = new FileOutputStream(out)) {
            o.write(Base64.decode(f.optString("data", ""), Base64.DEFAULT));
        }
        return out;
    }

    private static void write(File f, String s) throws Exception {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(s.getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(f)) throw new IllegalStateException("rename");
    }

    private static void wipe(File d) {
        File[] fs = d.listFiles();
        if (fs != null) for (File f : fs) //noinspection ResultOfMethodCallIgnored
            f.delete();
        //noinspection ResultOfMethodCallIgnored
        d.delete();
    }

    /** Будит JobScheduler, когда есть сеть. */
    public static class Job extends JobService {
        @Override
        public boolean onStartJob(JobParameters params) {
            new Thread(() -> jobFinished(params, flush(getApplicationContext())), "outbox").start();
            return true;
        }

        @Override
        public boolean onStopJob(JobParameters params) {
            return true;
        }
    }
}
