package ru.autopasha.app;

import android.app.assist.AssistContent;
import android.app.assist.AssistStructure;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.voice.VoiceInteractionService;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSessionService;
import android.speech.RecognitionService;
import android.speech.SpeechRecognizer;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Паша — ассистент телефона (1.7.0, Владелец 10.12, пункт 5).
 *
 * Когда АвтоПаша выбрана в «Настройки → Приложения по умолчанию → Цифровой
 * помощник», долгое нажатие кнопки питания, жест из нижнего угла или долгое
 * нажатие «домой» зовут не Google, а Пашу: поверх любого приложения выезжает
 * шторка «Задача Паше», запись голоса начинается сразу, а снимок того, что
 * было на экране, уже приложен («вот этот баг, почини»).
 *
 * Как это устроено у Android: приложение-помощник объявляет
 * VoiceInteractionService (xml/assist_service.xml), система при вызове
 * поднимает сессию и отдаёт ей снимок экрана (onHandleScreenshot) и
 * структуру окна (onHandleAssist), если в настройках помощника включено
 * «Использовать снимок экрана». Сессия открывает шторку как «активность
 * помощника» (startAssistantActivity) — она рисуется поверх текущего
 * приложения. Без службы распознавания речи Android не покажет приложение в
 * списке помощников, поэтому рядом пустая {@link Recognition}: распознаёт у нас
 * сервер, а не телефон.
 * https://developer.android.com/reference/android/service/voice/VoiceInteractionSession
 */
final class PashaAssist {
    private PashaAssist() {
    }

    /** Помощник по умолчанию сейчас мы? */
    static boolean isDefault(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                RoleManager rm = c.getSystemService(RoleManager.class);
                return rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && rm.isRoleHeld(RoleManager.ROLE_ASSISTANT);
            }
            String cur = Settings.Secure.getString(c.getContentResolver(), "voice_interaction_service");
            return cur != null && cur.startsWith(c.getPackageName() + "/");
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Открыть выбор помощника. Роль ассистента Android не даёт запросить
     * диалогом (в отличие от «звонилки» или СМС), только из настроек.
     */
    static void openSettings(Context c) {
        String[] actions = {
            "android.settings.MANAGE_DEFAULT_APPS_SETTINGS",
            Settings.ACTION_VOICE_INPUT_SETTINGS,
            Settings.ACTION_SETTINGS,
        };
        for (String a : actions) {
            try {
                c.startActivity(new Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            } catch (Exception ignored) {
            }
        }
    }

    /** Служба-помощник: сама ничего не делает, сессии — в {@link Sessions}. */
    public static class Service extends VoiceInteractionService {
    }

    public static class Sessions extends VoiceInteractionSessionService {
        @Override
        public VoiceInteractionSession onNewSession(Bundle args) {
            return new Session(this);
        }
    }

    static class Session extends VoiceInteractionSession {
        private final Handler main = new Handler(Looper.getMainLooper());
        private File shot;
        private String app;
        private boolean launched;
        private boolean waitShot;

        Session(Context c) {
            super(c);
        }

        @Override
        public void onShow(Bundle args, int flags) {
            super.onShow(args, flags);
            launched = false;
            shot = null;
            app = null;
            waitShot = (flags & SHOW_WITH_SCREENSHOT) != 0;
            // Снимок приходит отдельно и чуть позже показа; ждём его не дольше 700 мс.
            if (waitShot) main.postDelayed(this::launch, 700);
            else main.post(this::launch);
        }

        @Override
        public void onHandleScreenshot(Bitmap bm) {
            if (bm != null) shot = save(bm);
            if (waitShot) main.post(this::launch);
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onHandleAssist(Bundle data, AssistStructure structure, AssistContent content) {
            try {
                ComponentName cn = structure == null ? null : structure.getActivityComponent();
                if (cn != null && !cn.getPackageName().equals(getContext().getPackageName())) {
                    PackageManager pm = getContext().getPackageManager();
                    ApplicationInfo ai = pm.getApplicationInfo(cn.getPackageName(), 0);
                    app = String.valueOf(pm.getApplicationLabel(ai));
                }
            } catch (Exception ignored) {
            }
        }

        private void launch() {
            if (launched) return;
            launched = true;
            main.removeCallbacksAndMessages(null);
            Intent i = new Intent(getContext(), QuickActivity.class)
                .putExtra(QuickActivity.EXTRA_VOICE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            if (shot != null) i.putExtra(QuickActivity.EXTRA_SHOT, shot.getAbsolutePath());
            if (app != null) i.putExtra(QuickActivity.EXTRA_APP, app);
            try {
                if (Build.VERSION.SDK_INT >= 26) startAssistantActivity(i);
                else getContext().startActivity(i);
            } catch (Exception e) {
                try {
                    getContext().startActivity(i);
                } catch (Exception ignored) {
                }
            }
            // Своего окна у сессии нет: шторка — отдельная активность.
            main.postDelayed(this::hide, 300);
        }

        /** Снимок — в cache, JPEG 80% и не шире 1080: на сервер едет за секунду и в метро. */
        private File save(Bitmap bm) {
            try {
                Bitmap b = bm;
                if (bm.getWidth() > 1080) {
                    int h = Math.round(bm.getHeight() * 1080f / bm.getWidth());
                    b = Bitmap.createScaledBitmap(bm, 1080, h, true);
                }
                File dir = new File(getContext().getCacheDir(), "assist");
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                File[] old = dir.listFiles();
                if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
                    f.delete();
                File f = new File(dir, "ekran-" + System.currentTimeMillis() + ".jpg");
                try (FileOutputStream o = new FileOutputStream(f)) {
                    b.compress(Bitmap.CompressFormat.JPEG, 80, o);
                }
                return f;
            } catch (Exception e) {
                return null;
            }
        }
    }

    /** Пустая служба распознавания: нужна Android, чтобы показать нас в списке помощников. */
    public static class Recognition extends RecognitionService {
        @Override
        protected void onStartListening(Intent intent, Callback cb) {
            try {
                cb.error(SpeechRecognizer.ERROR_CLIENT);
            } catch (Exception ignored) {
            }
        }

        @Override
        protected void onCancel(Callback cb) {
        }

        @Override
        protected void onStopListening(Callback cb) {
        }
    }
}
