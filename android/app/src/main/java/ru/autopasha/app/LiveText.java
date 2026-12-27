package ru.autopasha.app;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Черновой текст голосового прямо во время записи: tinyasr на телефоне, в своём
 * потоке. Только показ — в чат уходит звук, начисто его расшифровывает сервер.
 * Отстал или упал — запись это не трогает.
 */
final class LiveText {

    interface Listener {
        void onText(String text);
    }

    private static final String TAG = "ApLiveText";
    private static final float[] END = new float[0];
    /** Модели грузятся один раз на процесс (пара секунд), потом живут в памяти. */
    private static long models;

    private final LinkedBlockingQueue<float[]> queue = new LinkedBlockingQueue<>();
    private final StringBuilder committed = new StringBuilder();
    private String partial = "";
    private volatile boolean closed;

    private LiveText() {}

    /** null — на этом телефоне текста на лету не будет. */
    static LiveText start(Context ctx, Listener listener) {
        if (!Asr.LOADED) return null;
        LiveText live = new LiveText();
        Context app = ctx.getApplicationContext();
        Thread t = new Thread(() -> live.run(app, listener), "ap-live-text");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
        return live;
    }

    void feed(short[] pcm, int n) {
        if (closed || n <= 0) return;
        float[] f = new float[n];
        for (int i = 0; i < n; i++) f[i] = pcm[i] / 32768f;
        queue.add(f);
    }

    void close() {
        closed = true;
        queue.clear();
        queue.add(END);
    }

    private void run(Context ctx, Listener listener) {
        long session = 0;
        try {
            long m = models(ctx);
            if (m != 0) session = Asr.open(m, "ru");
            if (session == 0) {
                closed = true;
                queue.clear();
                return;
            }
            String shown = "";
            while (!closed) {
                float[] chunk = queue.take();
                if (chunk == END) break;
                byte[] json = Asr.push(session, chunk, chunk.length);
                if (json == null) continue;
                apply(new JSONArray(new String(json, StandardCharsets.UTF_8)));
                String text = (committed + partial).trim();
                if (!closed && !text.equals(shown)) {
                    shown = text;
                    listener.onText(text);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "текст на лету остановился: " + t);
            closed = true;
            queue.clear();
        } finally {
            if (session != 0) Asr.close(session);
        }
    }

    private void apply(JSONArray events) throws JSONException {
        for (int i = 0; i < events.length(); i++) {
            JSONObject e = events.getJSONObject(i);
            String type = e.optString("type");
            if ("commit".equals(type)) {
                append(committed, e.optJSONArray("words"));
            } else if ("partial".equals(type)) {
                StringBuilder p = new StringBuilder();
                append(p, e.optJSONArray("open"));
                append(p, e.optJSONArray("tail"));
                partial = p.toString();
            }
        }
    }

    private static void append(StringBuilder to, JSONArray words) throws JSONException {
        if (words == null) return;
        for (int i = 0; i < words.length(); i++) {
            JSONObject w = words.getJSONObject(i);
            if (!w.optBoolean("join")) to.append(' ');
            to.append(w.getString("text"));
        }
    }

    private static synchronized long models(Context ctx) throws IOException {
        if (models == 0) {
            File asr = unpack(ctx, "asr/en-ru-uk.tzf");
            File vad = unpack(ctx, "asr/silero_vad.onnx");
            int threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
            models = Asr.load(asr.getAbsolutePath(), vad.getAbsolutePath(), threads);
        }
        return models;
    }

    /** Библиотеке нужен файл на диске: копия из APK, заново после обновления приложения. */
    private static File unpack(Context ctx, String asset) throws IOException {
        File out = new File(ctx.getNoBackupFilesDir(), asset.substring(asset.indexOf('/') + 1));
        long installed = new File(ctx.getPackageCodePath()).lastModified();
        if (out.exists() && out.lastModified() >= installed) return out;
        File tmp = new File(out.getPath() + ".tmp");
        try (InputStream in = ctx.getAssets().open(asset); OutputStream os = new FileOutputStream(tmp)) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) os.write(buf, 0, n);
        }
        if (!tmp.renameTo(out)) throw new IOException("rename " + out);
        return out;
    }
}
