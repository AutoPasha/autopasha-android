package ru.autopasha.app;

import android.content.Context;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Нативная запись голосового сообщения через системный {@link MediaRecorder}.
 *
 * Запись через WebView {@code getUserMedia} на части телефонов (ColorOS, MIUI,
 * старый или урезанный System WebView) не поднимает системный диалог и падает
 * с ошибкой устройства. Нативная запись в AAC/MP4 (.m4a) запрашивает доступ
 * напрямую у Android и работает одинаково на всех версиях от Android 7 до 16.
 */
final class VoiceRecorder {

    interface LevelListener {
        void onLevel(String json);
    }

    static final class Result {
        /** Содержимое .m4a; null, если записи нет. */
        final byte[] bytes;
        final String error;

        Result(byte[] bytes, String error) {
            this.bytes = bytes;
            this.error = error;
        }

        /**
         * Сообщение «stopped» для моста AutoPashaVoice, собранное без лишних копий:
         * два часа записи — это ~29 МБ звука и ~39 МБ base64, и склейка строк
         * через `+` держала бы в куче ещё две такие копии.
         */
        String stoppedMessage() {
            byte[] head = "{\"type\":\"stopped\",\"mime\":\"audio/mp4\",\"b64\":\"".getBytes(StandardCharsets.US_ASCII);
            byte[] tail = "\"}".getBytes(StandardCharsets.US_ASCII);
            byte[] b64 = Base64.encode(bytes, Base64.NO_WRAP);
            byte[] all = new byte[head.length + b64.length + tail.length];
            System.arraycopy(head, 0, all, 0, head.length);
            System.arraycopy(b64, 0, all, head.length, b64.length);
            System.arraycopy(tail, 0, all, head.length + b64.length, tail.length);
            b64 = null;
            return new String(all, StandardCharsets.US_ASCII);
        }
    }

    /**
     * Речь в AAC моно: 16 кГц и 32 кбит/с слышно так же разборчиво, как 44,1 кГц
     * и 96 кбит/с, а два часа весят ~29 МБ вместо ~86 МБ.
     */
    private static final int SAMPLE_RATE = 16000;
    private static final int BIT_RATE = 32000;
    /**
     * Владелец 10.12: «я могу и двадцать минут, и тридцать писать голосовые».
     * Потолок длины ставит кабинет (два часа, сам останавливает запись и ждёт
     * «отправить»), а здесь — запас на пять минут, чтобы Android не обрезал
     * запись молча раньше кабинета.
     */
    static final int MAX_DURATION_MS = 7_500_000;
    private static final long LEVEL_INTERVAL_MS = 80L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaRecorder recorder;
    /** Запись с текстом на лету идёт через PcmRecorder вместо MediaRecorder. */
    private PcmRecorder pcm;
    private File outFile;
    private long startedAtMs;
    private Runnable levelTick;

    synchronized boolean isRecording() {
        return recorder != null || pcm != null;
    }

    /** Запускает запись в кэш-файл и периодически шлёт уровень громкости для волны. */
    synchronized String start(Context ctx, LevelListener listener) {
        return start(ctx, listener, null);
    }

    /** text — куда слать черновой текст по ходу записи; null — не распознавать. */
    synchronized String start(Context ctx, LevelListener listener, LiveText.Listener text) {
        cancel();
        File file;
        try {
            file = File.createTempFile("voice-", ".m4a", ctx.getCacheDir());
        } catch (IOException e) {
            return "file_create:" + e.getMessage();
        }
        LiveText live = text == null ? null : LiveText.start(ctx, text);
        if (live != null) {
            try {
                pcm = new PcmRecorder(file, SAMPLE_RATE, BIT_RATE, MAX_DURATION_MS, live);
                outFile = file;
                startedAtMs = SystemClock.elapsedRealtime();
                startLevels(listener);
                return null;
            } catch (Throwable t) {
                // Этот телефон так писать не умеет: обычная запись, без текста.
                live.close();
            }
        }
        MediaRecorder mr = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(ctx) : new MediaRecorder();
        try {
            mr.setAudioSource(MediaRecorder.AudioSource.MIC);
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            mr.setAudioChannels(1);
            mr.setAudioSamplingRate(SAMPLE_RATE);
            mr.setAudioEncodingBitRate(BIT_RATE);
            mr.setMaxDuration(MAX_DURATION_MS);
            mr.setOutputFile(file.getAbsolutePath());
            mr.prepare();
            mr.start();
        } catch (Throwable t) {
            releaseQuietly(mr);
            deleteQuietly(file);
            return t.getClass().getSimpleName() + ":" + t.getMessage();
        }
        recorder = mr;
        outFile = file;
        startedAtMs = SystemClock.elapsedRealtime();
        startLevels(listener);
        return null;
    }

    /** Останавливает запись и возвращает base64-содержимое MP4/AAC или причину сбоя. */
    synchronized Result stop() {
        stopLevels();
        MediaRecorder mr = recorder;
        PcmRecorder p = pcm;
        File file = outFile;
        long elapsed = SystemClock.elapsedRealtime() - startedAtMs;
        recorder = null;
        pcm = null;
        outFile = null;
        if ((mr == null && p == null) || file == null) {
            return new Result(null, "not_recording");
        }
        try {
            if (p != null) p.stop();
            else mr.stop();
        } catch (RuntimeException e) {
            releaseQuietly(mr);
            deleteQuietly(file);
            return new Result(null, elapsed < 400 ? "too_short" : "stop_failed:" + e.getMessage());
        }
        releaseQuietly(mr);
        try {
            byte[] bytes = readAll(file);
            if (bytes.length == 0) {
                return new Result(null, "empty");
            }
            return new Result(bytes, null);
        } catch (IOException e) {
            return new Result(null, "read_failed:" + e.getMessage());
        } finally {
            deleteQuietly(file);
        }
    }

    /** Немедленно прекращает запись и удаляет временный файл. */
    synchronized void cancel() {
        stopLevels();
        MediaRecorder mr = recorder;
        PcmRecorder p = pcm;
        File file = outFile;
        recorder = null;
        pcm = null;
        outFile = null;
        if (p != null) {
            try {
                p.stop();
            } catch (RuntimeException ignored) {
            }
        }
        if (mr != null) {
            try {
                mr.stop();
            } catch (RuntimeException ignored) {
            }
            releaseQuietly(mr);
        }
        deleteQuietly(file);
    }

    private void startLevels(LevelListener listener) {
        stopLevels();
        if (listener == null) return;
        levelTick = new Runnable() {
            @Override
            public void run() {
                MediaRecorder mr;
                PcmRecorder p;
                synchronized (VoiceRecorder.this) {
                    mr = recorder;
                    p = pcm;
                }
                if (mr == null && p == null) return;
                double norm = 0.0;
                try {
                    int amp = p != null ? p.takePeak() : mr.getMaxAmplitude();
                    norm = Math.min(1.0, amp / 10000.0);
                } catch (RuntimeException ignored) {
                }
                listener.onLevel(String.format(Locale.US, "{\"type\":\"level\",\"v\":%.3f}", norm));
                main.postDelayed(this, LEVEL_INTERVAL_MS);
            }
        };
        main.postDelayed(levelTick, LEVEL_INTERVAL_MS);
    }

    private void stopLevels() {
        if (levelTick != null) {
            main.removeCallbacks(levelTick);
            levelTick = null;
        }
    }

    private static byte[] readAll(File f) throws IOException {
        // Сразу массивом длины файла: длинная запись не копируется второй раз.
        long len = f.length();
        if (len > Integer.MAX_VALUE) throw new IOException("too_big");
        byte[] out = new byte[(int) len];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < out.length) {
                int n = in.read(out, off, out.length - off);
                if (n < 0) break;
                off += n;
            }
            if (off < out.length) throw new IOException("short_read");
        }
        return out;
    }

    private static void releaseQuietly(MediaRecorder mr) {
        if (mr == null) return;
        try {
            mr.reset();
        } catch (Throwable ignored) {
        }
        try {
            mr.release();
        } catch (Throwable ignored) {
        }
    }

    private static void deleteQuietly(File f) {
        if (f != null && f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }
}
