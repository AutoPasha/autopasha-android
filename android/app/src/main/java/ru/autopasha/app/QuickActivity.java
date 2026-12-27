package ru.autopasha.app;

import android.Manifest;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Base64;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Chronometer;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

/**
 * Шторка «Задача Паше» поверх рабочего стола (1.6.0).
 *
 * «+» и «Задача» на виджетах раньше открывали кабинет целиком: окно, загрузка,
 * поле ввода — ради одной фразы. Теперь снизу выезжает шторка, как быстрый ввод
 * у ChatGPT и Perplexity (образцы Mobbin): поле уже в фокусе с клавиатурой,
 * подсказки готовых задач, микрофон, «Отправить». Задача уходит в кабинет тем
 * же путём, что из разговора (`/api/cabinet/app-task`), галочка вырастает, и
 * шторка уезжает — человек остаётся на рабочем столе.
 *
 * Режим «голос» (`EXTRA_VOICE`) — для виджетов, когда микрофон ещё не
 * разрешён: здесь можно спросить разрешение и сразу начать запись.
 */
public class QuickActivity extends Activity {
    static final String EXTRA_VOICE = "voice";
    /** 1.7.0: снимок экрана от Паши-ассистента (файл в cache) и название приложения, что было на экране. */
    static final String EXTRA_SHOT = "shot";
    static final String EXTRA_APP = "app";
    private static final int ASK_MIC = 41;

    /** Подсказки: частые задачи владельца одним касанием, дальше правит сам. */
    private static final String[] CHIPS = {
        "Ответь новым лидам",
        "Что сделано за неделю?",
        "Проверь сайт",
        "Напиши пост",
    };

    private final VoiceRecorder recorder = new VoiceRecorder();
    private EditText text;
    private View sheet;
    private LevelView level;
    private Chronometer timer;
    private boolean sending;
    private boolean closing;
    /** Снимок экрана, который уйдёт вместе с задачей; null — человек его убрал. */
    private java.io.File shot;
    private String shotApp;

    static PendingIntent open(Context c, boolean voice, int code) {
        Intent i = new Intent(c, QuickActivity.class)
            .putExtra(EXTRA_VOICE, voice)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        int imm = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        return PendingIntent.getActivity(c, code, i, PendingIntent.FLAG_UPDATE_CURRENT | imm);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.sheet_quick);
        sheet = findViewById(R.id.s_sheet);
        text = findViewById(R.id.s_text);
        level = findViewById(R.id.s_level);
        timer = findViewById(R.id.s_timer);

        String name = Widgets.name(this);
        ((TextView) findViewById(R.id.s_title)).setText("Задача " + Widgets.dative(name));
        ((TextView) findViewById(R.id.s_done_t)).setText(name + " взял задачу");

        findViewById(R.id.s_scrim).setOnClickListener(v -> close());
        findViewById(R.id.s_close).setOnClickListener(v -> close());
        findViewById(R.id.s_send).setOnClickListener(v -> send());
        findViewById(R.id.s_mic).setOnClickListener(v -> toggleVoice());
        findViewById(R.id.s_open).setOnClickListener(v -> {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://" + LauncherActivity.HOST + "/app/talk?task=1"), this, LauncherActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
            finish();
        });
        text.setOnEditorActionListener((v, id, ev) -> {
            boolean enter = ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER && ev.getAction() == KeyEvent.ACTION_DOWN;
            if (id == EditorInfo.IME_ACTION_SEND || enter) {
                send();
                return true;
            }
            return false;
        });
        chips();
        shotRow();

        // Выезд снизу: шторка поднимается за 260 мс с торможением.
        sheet.post(() -> {
            sheet.setTranslationY(sheet.getHeight());
            sheet.animate().translationY(0).setDuration(260).setInterpolator(new DecelerateInterpolator(2f)).start();
        });

        if (getIntent().getBooleanExtra(EXTRA_VOICE, false)) {
            if (VoiceService.canRecord(this)) startVoice();
            else if (Build.VERSION.SDK_INT >= 23) requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, ASK_MIC);
        } else {
            text.requestFocus();
            getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
    }

    /**
     * Паша-ассистент (1.7.0): над подсказками — миниатюра экрана, с которого
     * позвали, и крестик. Снимок уходит с задачей файлом «ekran.jpg».
     */
    private void shotRow() {
        String path = getIntent().getStringExtra(EXTRA_SHOT);
        shotApp = getIntent().getStringExtra(EXTRA_APP);
        if (path == null) return;
        java.io.File f = new java.io.File(path);
        android.graphics.Bitmap bm = android.graphics.BitmapFactory.decodeFile(path);
        if (!f.isFile() || bm == null) return;
        shot = f;
        float dp = getResources().getDisplayMetrics().density;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.sheet_chip);
        int p = (int) (8 * dp);
        row.setPadding(p, p, p, p);

        ImageView img = new ImageView(this);
        img.setImageBitmap(bm);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        img.setClipToOutline(true);
        img.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), 8 * dp);
            }
        });
        row.addView(img, new LinearLayout.LayoutParams((int) (40 * dp), (int) (72 * dp)));

        TextView t = new TextView(this);
        t.setText(shotApp == null || shotApp.isEmpty() ? "Снимок экрана приложен" : "Снимок экрана приложен\n" + shotApp);
        t.setTextColor(0xFFD9D2CA);
        t.setTextSize(14);
        t.setPadding((int) (12 * dp), 0, (int) (8 * dp), 0);
        row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        ImageView x = new ImageView(this);
        x.setImageResource(R.drawable.widget_ic_close);
        x.setContentDescription("Убрать снимок");
        int xp = (int) (8 * dp);
        x.setPadding(xp, xp, xp, xp);
        x.setOnClickListener(v -> {
            shot = null;
            row.animate().alpha(0f).setDuration(150).withEndAction(() -> row.setVisibility(View.GONE)).start();
        });
        row.addView(x, new LinearLayout.LayoutParams((int) (40 * dp), (int) (40 * dp)));

        View chipsWrap = findViewById(R.id.s_chips_wrap);
        android.view.ViewGroup parent = (android.view.ViewGroup) chipsWrap.getParent();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (10 * dp);
        parent.addView(row, parent.indexOfChild(chipsWrap), lp);
    }

    private void chips() {
        LinearLayout box = findViewById(R.id.s_chips);
        float dp = getResources().getDisplayMetrics().density;
        for (String c : CHIPS) {
            TextView t = new TextView(this);
            t.setText(c);
            t.setTextColor(0xFFD9D2CA);
            t.setTextSize(13);
            t.setBackgroundResource(R.drawable.sheet_chip);
            int ph = (int) (12 * dp), pv = (int) (7 * dp);
            t.setPadding(ph, pv, ph, pv);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd((int) (8 * dp));
            t.setOnClickListener(v -> {
                text.setText(c);
                text.setSelection(c.length());
                text.requestFocus();
                v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(70)
                    .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()).start();
            });
            box.addView(t, lp);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code != ASK_MIC) return;
        // Разрешение дали — виджеты с этого момента пишут сами, без шторки.
        Widgets.refreshAll(this);
        if (VoiceService.canRecord(this)) startVoice();
        else error("Без микрофона голосом не выйдет — напишите словами");
    }

    private void toggleVoice() {
        if (sending) return;
        if (recorder.isRecording()) {
            send();
            return;
        }
        if (!VoiceService.canRecord(this)) {
            if (Build.VERSION.SDK_INT >= 23) requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, ASK_MIC);
            return;
        }
        startVoice();
    }

    private void startVoice() {
        hideKeyboard();
        level.clear();
        String err = recorder.start(this, json -> {
            try {
                float v = (float) new JSONObject(json).optDouble("v", 0);
                runOnUiThread(() -> level.push(v));
            } catch (Exception ignored) {
                // Пропущенный столбик волны — не беда.
            }
        });
        if (err != null) {
            error("Микрофон занят другим приложением");
            return;
        }
        text.setVisibility(View.GONE);
        findViewById(R.id.s_chips_wrap).setVisibility(View.GONE);
        findViewById(R.id.s_rec).setVisibility(View.VISIBLE);
        ImageView mic = findViewById(R.id.s_mic);
        mic.setBackgroundResource(R.drawable.sheet_round_rec);
        mic.setImageResource(R.drawable.widget_ic_stop);
        ((TextView) findViewById(R.id.s_open)).setText("Отменить запись");
        findViewById(R.id.s_open).setOnClickListener(v -> cancelVoice());
        timer.setBase(SystemClock.elapsedRealtime());
        timer.start();
        Haptic.tick(this);
    }

    private void cancelVoice() {
        recorder.cancel();
        timer.stop();
        findViewById(R.id.s_rec).setVisibility(View.GONE);
        text.setVisibility(View.VISIBLE);
        findViewById(R.id.s_chips_wrap).setVisibility(View.VISIBLE);
        ImageView mic = findViewById(R.id.s_mic);
        mic.setBackgroundResource(R.drawable.sheet_round);
        mic.setImageResource(R.drawable.widget_ic_mic);
        ((TextView) findViewById(R.id.s_open)).setText("Открыть разговор");
        findViewById(R.id.s_open).setOnClickListener(v -> close());
    }

    private void send() {
        if (sending) return;
        String t = text.getText().toString().trim();
        byte[] voice = null;
        if (recorder.isRecording()) {
            timer.stop();
            VoiceRecorder.Result r = recorder.stop();
            if (r.bytes == null) {
                error("too_short".equals(r.error) ? "Слишком коротко — скажите ещё раз" : "Запись не вышла");
                cancelVoice();
                return;
            }
            voice = r.bytes;
        }
        if (t.isEmpty() && voice == null) {
            error("Напишите, что сделать, или скажите голосом");
            text.animate().translationX(12).setDuration(50)
                .withEndAction(() -> text.animate().translationX(-10).setDuration(50)
                    .withEndAction(() -> text.animate().translationX(0).setDuration(60).start()).start()).start();
            return;
        }
        sending = true;
        findViewById(R.id.s_error).setVisibility(View.GONE);
        findViewById(R.id.s_spin).setVisibility(View.VISIBLE);
        ((TextView) findViewById(R.id.s_send_t)).setText("Отправляю");
        final byte[] v = voice;
        final java.io.File sh = shot;
        final String body = sh != null && shotApp != null && !shotApp.isEmpty()
            ? (t.isEmpty() ? "" : t + "\n\n") + "С экрана: " + shotApp : t;
        // Один ключ на задачу: сервер мог принять её, а ответ — потеряться по дороге.
        // Тогда очередь повторит с тем же ключом, и вторая реплика не ляжет (дубль 10.12).
        final String key = java.util.UUID.randomUUID().toString();
        new Thread(() -> {
            Api.Reply reply = Api.postTask(getApplicationContext(), body, v, sh, key);
            // 1.7.0: нет сети — задача ложится в очередь на телефоне и уйдёт сама.
            String queued = reply.code == -1 ? Outbox.addTask(getApplicationContext(), body, v, sh, key) : null;
            runOnUiThread(() -> {
                sending = false;
                findViewById(R.id.s_spin).setVisibility(View.GONE);
                ((TextView) findViewById(R.id.s_send_t)).setText("Отправить");
                if (reply.ok()) done();
                else if (queued != null && !queued.startsWith("!")) {
                    ((TextView) findViewById(R.id.s_done_t)).setText("Нет сети. Отправлю сам, как появится");
                    done();
                } else {
                    error(reply.error());
                    if (v != null) cancelVoice();
                }
            });
        }, "quick-send").start();
    }

    /** Галочка вырастает с отскоком, через секунду шторка уезжает вниз. */
    private void done() {
        hideKeyboard();
        Haptic.tick(this);
        findViewById(R.id.s_rec).setVisibility(View.GONE);
        text.setVisibility(View.GONE);
        findViewById(R.id.s_chips_wrap).setVisibility(View.GONE);
        findViewById(R.id.s_actions).setVisibility(View.GONE);
        View d = findViewById(R.id.s_done);
        View i = findViewById(R.id.s_done_i);
        d.setVisibility(View.VISIBLE);
        i.setScaleX(0.2f);
        i.setScaleY(0.2f);
        i.animate().scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(new OvershootInterpolator(2.6f)).start();
        // Опрос пораньше: виджеты покажут новую сессию, а не то, что было до задачи.
        NotesJob.soon(this);
        d.postDelayed(this::close, 1100);
    }

    private void error(String msg) {
        TextView e = findViewById(R.id.s_error);
        e.setText(msg);
        e.setVisibility(View.VISIBLE);
        // С клавиатурой шторка выше окна: ошибка появляется под подсказками и может
        // оказаться за краем прокрутки. Докручиваем ровно до неё, после разметки.
        e.post(() -> e.requestRectangleOnScreen(new android.graphics.Rect(0, 0, e.getWidth(), e.getHeight()), false));
    }

    private void hideKeyboard() {
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(text.getWindowToken(), 0);
    }

    private void close() {
        if (closing) return;
        closing = true;
        hideKeyboard();
        if (recorder.isRecording()) recorder.cancel();
        sheet.animate().translationY(sheet.getHeight()).setDuration(200).setInterpolator(new DecelerateInterpolator())
            .setListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator a) {
                    finish();
                    overridePendingTransition(0, 0);
                }
            }).start();
    }

    @Override
    public void onBackPressed() {
        close();
    }

    @Override
    protected void onDestroy() {
        if (recorder.isRecording()) recorder.cancel();
        super.onDestroy();
    }
}
