package ru.autopasha.app;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Вход по отпечатку или лицу (1.7.0, Владелец 10.12, пункт 10).
 *
 * Включается в настройках кабинета («Приложение → Вход по отпечатку»). Когда
 * включено, кабинет закрыт заставкой при запуске и после минуты в фоне, пока
 * телефон не узнает хозяина: отпечаток, лицо или, если их нет, ПИН-код
 * экрана блокировки. В списке недавних приложений вместо кабинета — пусто.
 *
 * Системный BiometricPrompt без androidx.biometric: окно у нас простое
 * Activity, а библиотеке нужна FragmentActivity. Класс подтверждения —
 * BIOMETRIC_WEAK: блокировке приложения шифрование не нужно, а лицо на
 * большинстве телефонов числится «слабым» и иначе не подошло бы.
 * https://developer.android.com/identity/sign-in/biometric-auth
 */
final class AppLock {
    static final int REQ_UNLOCK = 41;
    private static final long GRACE_MS = 60_000;
    private static final String PREFS = "lock";

    private final Activity a;
    private final FrameLayout root;
    private View cover;
    private boolean asking;
    private long leftAt = -1;
    private Runnable onEnabled;
    private Runnable onDone;

    AppLock(Activity a, FrameLayout root) {
        this.a = a;
        this.root = root;
    }

    static boolean enabled(Context c) {
        return prefs(c).getBoolean("on", false);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Чем телефон умеет подтверждать хозяина: biometric, pin или none. */
    static String ability(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                BiometricManager bm = c.getSystemService(BiometricManager.class);
                if (bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS) return "biometric";
                if (bm.canAuthenticate(BiometricManager.Authenticators.DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS) return "pin";
                return "none";
            }
            if (Build.VERSION.SDK_INT >= 29) {
                BiometricManager bm = c.getSystemService(BiometricManager.class);
                if (bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS) return "biometric";
            }
            KeyguardManager km = c.getSystemService(KeyguardManager.class);
            return km != null && km.isDeviceSecure() ? "pin" : "none";
        } catch (Throwable t) {
            return "none";
        }
    }

    /** Состояние для страницы настроек: {"on":true,"ability":"biometric"}. */
    static String state(Context c) {
        return "{\"on\":" + enabled(c) + ",\"ability\":\"" + ability(c) + "\"}";
    }

    /** Включить — только подтвердив хозяина, выключить — тоже: чужой с телефоном не снимет замок. */
    void set(boolean on, Runnable done) {
        if (on == enabled(a)) {
            done.run();
            return;
        }
        if (on && "none".equals(ability(a))) {
            done.run();
            return;
        }
        onEnabled = () -> {
            prefs(a).edit().putBoolean("on", on).apply();
            recents();
        };
        onDone = done;
        ask(true);
    }

    /** Окно ушло в фон: запомнить когда. */
    void left() {
        leftAt = SystemClock.elapsedRealtime();
        if (enabled(a)) showCover();
    }

    /** Окно на экране: если пора, закрыть заставкой и спросить. */
    void arrived(boolean coldStart) {
        recents();
        if (!enabled(a)) {
            hideCover();
            return;
        }
        boolean due = coldStart || leftAt < 0 || SystemClock.elapsedRealtime() - leftAt > GRACE_MS;
        if (!due && !asking) {
            hideCover();
            return;
        }
        showCover();
        if (!asking) ask(false);
    }

    private void recents() {
        if (Build.VERSION.SDK_INT >= 33) a.setRecentsScreenshotEnabled(!enabled(a));
    }

    private void ask(boolean settings) {
        asking = true;
        String title = settings ? "Подтвердите, что это вы" : "АвтоПаша";
        String sub = settings ? "Вход по отпечатку в приложении" : "Откройте кабинет отпечатком или лицом";
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                BiometricPrompt p = new BiometricPrompt.Builder(a)
                    .setTitle(title)
                    .setSubtitle(sub)
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK
                        | BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .setConfirmationRequired(false)
                    .build();
                p.authenticate(new CancellationSignal(), a.getMainExecutor(), callback(settings));
                return;
            }
            if (Build.VERSION.SDK_INT == 29) {
                @SuppressWarnings("deprecation")
                BiometricPrompt p = new BiometricPrompt.Builder(a)
                    .setTitle(title)
                    .setSubtitle(sub)
                    .setDeviceCredentialAllowed(true)
                    .setConfirmationRequired(false)
                    .build();
                p.authenticate(new CancellationSignal(), a.getMainExecutor(), callback(settings));
                return;
            }
        } catch (Throwable ignored) {
            // Ниже — экран блокировки системы.
        }
        KeyguardManager km = a.getSystemService(KeyguardManager.class);
        @SuppressWarnings("deprecation")
        Intent i = km == null ? null : km.createConfirmDeviceCredentialIntent(title, sub);
        if (i == null) {
            passed(settings);
            return;
        }
        try {
            a.startActivityForResult(i, settings ? REQ_UNLOCK + 1 : REQ_UNLOCK);
        } catch (Exception e) {
            passed(settings);
        }
    }

    /** Ответ экрана блокировки на Android 7–9. */
    boolean onResult(int req, int result) {
        if (req != REQ_UNLOCK && req != REQ_UNLOCK + 1) return false;
        if (result == Activity.RESULT_OK) passed(req == REQ_UNLOCK + 1);
        else failed(req == REQ_UNLOCK + 1);
        return true;
    }

    @android.annotation.TargetApi(29)
    private BiometricPrompt.AuthenticationCallback callback(boolean settings) {
        return new BiometricPrompt.AuthenticationCallback() {
            @Override
            public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) {
                passed(settings);
            }

            @Override
            public void onAuthenticationError(int code, CharSequence msg) {
                failed(settings);
            }
        };
    }

    private void passed(boolean settings) {
        asking = false;
        Haptic.confirm(a);
        if (settings) {
            if (onEnabled != null) onEnabled.run();
            settled();
            return;
        }
        hideCover();
    }

    private void failed(boolean settings) {
        asking = false;
        // Не подтвердил в настройках — настройка остаётся как была.
        if (settings) settled();
        // При входе заставка остаётся: кнопка «Открыть» спросит ещё раз.
    }

    private void settled() {
        Runnable d = onDone;
        onEnabled = null;
        onDone = null;
        if (d != null) d.run();
    }

    private void showCover() {
        if (cover != null) {
            cover.setVisibility(View.VISIBLE);
            return;
        }
        float dp = a.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Color.parseColor("#141210"));
        box.setClickable(true);

        ImageView logo = new ImageView(a);
        logo.setImageResource(R.mipmap.ic_launcher);
        box.addView(logo, new LinearLayout.LayoutParams(Math.round(84 * dp), Math.round(84 * dp)));

        TextView t = new TextView(a);
        t.setText("Кабинет закрыт");
        t.setTextColor(Color.parseColor("#F7F4EF"));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        t.setPadding(0, Math.round(20 * dp), 0, Math.round(6 * dp));
        box.addView(t);

        TextView s = new TextView(a);
        s.setText("Откройте отпечатком, лицом или ПИН-кодом телефона");
        s.setTextColor(Color.parseColor("#B3ACA4"));
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        s.setGravity(Gravity.CENTER);
        s.setPadding(Math.round(32 * dp), 0, Math.round(32 * dp), Math.round(28 * dp));
        box.addView(s);

        TextView b = new TextView(a);
        b.setText("Открыть");
        b.setTextColor(Color.parseColor("#2A1D14"));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Math.round(36 * dp), Math.round(14 * dp), Math.round(36 * dp), Math.round(14 * dp));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#EE7A3B"));
        bg.setCornerRadius(16 * dp);
        b.setBackground(bg);
        b.setOnClickListener(v -> {
            if (!asking) ask(false);
        });
        box.addView(b);

        cover = box;
        root.addView(box, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void hideCover() {
        if (cover == null || cover.getVisibility() == View.GONE) return;
        cover.animate().alpha(0f).setDuration(180).withEndAction(() -> {
            cover.setVisibility(View.GONE);
            cover.setAlpha(1f);
        }).start();
    }

    boolean locked() {
        return cover != null && cover.getVisibility() == View.VISIBLE;
    }
}
