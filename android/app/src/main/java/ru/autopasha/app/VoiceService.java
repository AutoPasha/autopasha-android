package ru.autopasha.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;

/**
 * Задача голосом прямо с рабочего стола (1.6.0).
 *
 * Владелец 05.12: «виджеты тупа открывают приложение, а хотелось бы взаимодействие
 * внутри виджета». Касание микрофона на виджете больше не открывает кабинет:
 * запись идёт здесь, в службе переднего плана с типом «микрофон», а виджет
 * сам становится диктофоном — красная кнопка и тикающее время. Второе касание
 * останавливает и отправляет, виджет показывает «Паша взял» зелёным.
 *
 * Можно ли так на Android 14+: да, старт службы по нажатию на виджет — в
 * списке исключений и для запуска из фона, и для микрофона «пока используется»
 * (developer.android.com/develop/background-work/services/fgs/restrictions-bg-start).
 * Поэтому служба стартует прямо из PendingIntent кнопки, а не из приёмника.
 * Без разрешения на микрофон кнопка ведёт в шторку `QuickActivity`, которая
 * его спросит, — из службы разрешение не спросить.
 *
 * Состояние записи — в `prefs`, его читают все виджеты с микрофоном
 * (`Widgets.voice`), и в уведомлении, которое Android требует от такой службы:
 * там же «Отправить» и «Отменить».
 */
public class VoiceService extends Service {
    static final String TOGGLE = "ru.autopasha.app.VOICE_TOGGLE";
    static final String CANCEL = "ru.autopasha.app.VOICE_CANCEL";

    static final String IDLE = "idle";
    static final String REC = "rec";
    static final String SEND = "send";
    static final String OK = "ok";
    static final String ERR = "err";

    private static final String PREFS = "voice";
    private static final String CHANNEL = "voice";
    private static final int NOTE = 7101;
    /**
     * Потолок записи с виджета — два часа, как в кабинете (Владелец 10.12: «могу и
     * двадцать минут, и тридцать писать голосовые»). На потолке остановим и
     * отправим сами: у виджета нет экрана, где запись ждала бы кнопку.
     */
    static final long MAX_MS = 2L * 3600 * 1000;
    /** Отправка двух часов (~29 МБ) по мобильной сети идёт минутами. */
    private static final long SEND_MS = 15L * 60 * 1000;
    /**
     * Пока идёт запись, служба раз в минуту обновляет отметку `at`. Нет отметки
     * дольше трёх минут — службу убили, и виджет не держит красный круг до
     * двухчасового потолка.
     */
    private static final long BEAT_MS = 60_000L;
    private static final long BEAT_LOST_MS = 3 * BEAT_MS;

    private final VoiceRecorder recorder = new VoiceRecorder();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable limit = () -> finishRecording(true);
    private final Runnable beat = new Runnable() {
        @Override
        public void run() {
            if (!recorder.isRecording()) return;
            prefs(VoiceService.this).edit().putLong("at", System.currentTimeMillis()).apply();
            main.postDelayed(this, BEAT_MS);
        }
    };

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Что сейчас с записью; протухшее (служба убита) считается простоем. */
    static String phase(Context c) {
        SharedPreferences p = prefs(c);
        String ph = p.getString("phase", IDLE);
        long at = p.getLong("at", 0);
        long age = System.currentTimeMillis() - at;
        if (REC.equals(ph) && age > BEAT_LOST_MS) return IDLE;
        if (SEND.equals(ph) && age > SEND_MS + 60_000L) return IDLE;
        if ((OK.equals(ph) || ERR.equals(ph)) && age > 20_000L) return IDLE;
        return ph;
    }

    /** Начало записи по часам `SystemClock.elapsedRealtime` — для Chronometer. */
    static long base(Context c) {
        return prefs(c).getLong("base", SystemClock.elapsedRealtime());
    }

    static String message(Context c) {
        return prefs(c).getString("msg", "");
    }

    static boolean canRecord(Context c) {
        return Build.VERSION.SDK_INT < 23
            || c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Что повесить на микрофон виджета: запись прямо здесь или, если микрофон
     * ещё не разрешён, шторка, которая спросит разрешение и запишет сама.
     */
    static PendingIntent toggle(Context c, int code) {
        int imm = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        if (!canRecord(c)) return QuickActivity.open(c, true, code);
        Intent i = new Intent(c, VoiceService.class).setAction(TOGGLE);
        if (Build.VERSION.SDK_INT >= 26) {
            return PendingIntent.getForegroundService(c, code, i, PendingIntent.FLAG_UPDATE_CURRENT | imm);
        }
        return PendingIntent.getService(c, code, i, PendingIntent.FLAG_UPDATE_CURRENT | imm);
    }

    private void set(String phase, String msg) {
        prefs(this).edit()
            .putString("phase", phase)
            .putString("msg", msg == null ? "" : msg)
            .putLong("at", System.currentTimeMillis())
            .apply();
        Widgets.refreshAll(this);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        // Android ждёт startForeground в первые секунды после
        // startForegroundService — даже если мы сразу же остановимся.
        promote(REC.equals(phase(this)) ? "Слушаю — нажмите, чтобы отправить" : "Слушаю");

        if (CANCEL.equals(action)) {
            main.removeCallbacks(limit);
            main.removeCallbacks(beat);
            recorder.cancel();
            set(IDLE, "");
            stopNow();
            return START_NOT_STICKY;
        }
        if (REC.equals(phase(this)) && recorder.isRecording()) {
            finishRecording(true);
            return START_NOT_STICKY;
        }
        if (SEND.equals(phase(this))) return START_NOT_STICKY;
        startRecording();
        return START_NOT_STICKY;
    }

    private void startRecording() {
        if (!canRecord(this)) {
            set(ERR, "Разрешите микрофон в приложении");
            stopLater(6000);
            return;
        }
        String err = recorder.start(this, null);
        if (err != null) {
            set(ERR, "Микрофон занят другим приложением");
            stopLater(6000);
            return;
        }
        prefs(this).edit().putLong("base", SystemClock.elapsedRealtime()).apply();
        set(REC, "");
        promote("Слушаю — нажмите, чтобы отправить");
        main.postDelayed(limit, MAX_MS);
        main.postDelayed(beat, BEAT_MS);
    }

    private void finishRecording(boolean send) {
        main.removeCallbacks(limit);
        main.removeCallbacks(beat);
        VoiceRecorder.Result r = recorder.stop();
        if (!send) {
            set(IDLE, "");
            stopNow();
            return;
        }
        if (r.bytes == null) {
            set(ERR, "too_short".equals(r.error) ? "Слишком коротко — скажите ещё раз" : "Запись не вышла");
            stopLater(6000);
            return;
        }
        set(SEND, "");
        promote("Отправляю задачу");
        byte[] bytes = r.bytes;
        final String key = java.util.UUID.randomUUID().toString();
        new Thread(() -> {
            Api.Reply reply = Api.postTask(getApplicationContext(), "", bytes, null, key);
            // 1.7.0: нет сети — голосовое ждёт на телефоне и уйдёт само; ключ тот же, что у первой попытки.
            String queued = reply.code == -1 ? Outbox.addTask(getApplicationContext(), "", bytes, null, key) : null;
            main.post(() -> {
                if (reply.ok()) {
                    set(OK, Widgets.dative(Widgets.name(this)) + " — задача у него");
                    Haptic.tick(this);
                } else if (queued != null && !queued.startsWith("!")) {
                    set(OK, "Нет сети — отправлю сам, как появится");
                    Haptic.tick(this);
                } else {
                    set(ERR, reply.error());
                }
                stopLater(reply.ok() || queued != null ? 5000 : 8000);
            });
        }, "voice-send").start();
    }

    private void stopLater(long ms) {
        stopForegroundCompat();
        main.postDelayed(() -> {
            String ph = phase(this);
            if (OK.equals(ph) || ERR.equals(ph)) set(IDLE, "");
            stopSelf();
        }, ms);
    }

    private void stopNow() {
        stopForegroundCompat();
        stopSelf();
    }

    private void stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
        else stopForeground(true);
    }

    private void promote(String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Задача голосом", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Пока идёт запись с виджета");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        int imm = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent send = PendingIntent.getService(this, 7102,
            new Intent(this, VoiceService.class).setAction(TOGGLE), PendingIntent.FLAG_UPDATE_CURRENT | imm);
        PendingIntent cancel = PendingIntent.getService(this, 7103,
            new Intent(this, VoiceService.class).setAction(CANCEL), PendingIntent.FLAG_UPDATE_CURRENT | imm);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_notification_icon)
            .setContentTitle("Задача " + Widgets.dative(Widgets.name(this)))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(send);
        if (REC.equals(phase(this))) {
            b.setUsesChronometer(true).setWhen(System.currentTimeMillis() - (SystemClock.elapsedRealtime() - base(this)));
            b.addAction(new Notification.Action.Builder(null, "Отправить", send).build());
            b.addAction(new Notification.Action.Builder(null, "Отменить", cancel).build());
        }
        Notification n = b.build();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(NOTE, n);
            }
        } catch (Exception e) {
            // Прошивка не дала службу с микрофоном из фона (бывает у HyperOS и
            // ColorOS сверх правил Android) — честно говорим, куда нажать.
            recorder.cancel();
            set(ERR, "Телефон не дал записать — откройте шторку");
            stopSelf();
        }
    }

    @Override
    public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (recorder.isRecording()) recorder.cancel();
        super.onDestroy();
    }
}
