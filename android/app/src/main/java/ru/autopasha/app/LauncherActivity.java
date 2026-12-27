package ru.autopasha.app;

import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import androidx.webkit.JavaScriptReplyProxy;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import org.json.JSONObject;
import java.util.Collections;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import org.json.JSONArray;
import android.database.Cursor;
import android.provider.OpenableColumns;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Кабинет autopasha.ru/app в своём окне на системном WebView.
 *
 * До 1.1.0 здесь была обёртка Trusted Web Activity: кабинет открывал Chrome.
 * На телефонах, где Chrome нет, он выключен или браузер по умолчанию другой
 * (Яндекс Браузер, MIUI, Samsung), приложение не открывалось. Своё окно
 * зависит только от Android System WebView, который есть на каждом телефоне.
 * Тот же путь прошло приложение FasonAI с 1.0.0 до 1.0.8.
 */
public class LauncherActivity extends Activity {

    static final String HOST = "autopasha.ru";
    static final String HOME = "https://" + HOST + "/app";
    /** Next.js 16 по умолчанию собирает кабинет под Chrome 111 и новее. */
    private static final int MIN_WEBVIEW = 111;
    /** Адрес, под которым показываем свои страницы «нет связи» и «обновите WebView». */
    private static final String OFFLINE_BASE = "https://" + HOST + "/app-offline";

    private static final int REQ_FILES = 1;
    private static final int REQ_MIC = 2;
    private static final int REQ_NOTIFY = 3;
    private static final int REQ_STORAGE = 4;
    private static final int REQ_PHOTOS = 5;
    /** Страница в окне — наш кабинет: только ей мосты отдают галерею. */
    private volatile boolean pageOurs = true;

    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private PermissionRequest pendingMic;
    private JavaScriptReplyProxy micReply;
    private JavaScriptReplyProxy voiceReply;
    private JavaScriptReplyProxy voiceStreamReply;
    private boolean pendingVoiceStart;
    private boolean micDialogOpen;
    private final VoiceRecorder voiceRecorder = new VoiceRecorder();
    private int voiceTake;
    private PendingBlob pendingBlob;
    private boolean offline;
    private Object backCallback;
    private boolean backRegistered;
    private Updater updater;
    /** 1.7.0: «назад» жестом с превью прошлого экрана, вход по отпечатку, первая отрисовка. */
    private BackPreview backPreview;
    private AppLock lock;
    private boolean painted;
    private boolean coldStart = true;
    /** Живое окно — для очереди без сети: сказать странице, что сообщение ушло. */
    private static java.lang.ref.WeakReference<LauncherActivity> live = new java.lang.ref.WeakReference<>(null);
    /** Последнее состояние обновления: плашку перерисовываем на каждой загруженной странице. */
    private String updateJson;
    /** Присланное через «Поделиться», ждёт, пока чат заберёт его (`AutoPashaShare.take`). */
    private volatile String pendingShare;
    private final Updater.Ui updateUi = new Updater.Ui() {
        @Override
        public Activity activity() {
            return LauncherActivity.this;
        }

        @Override
        public void render(String json) {
            updateJson = json;
            if (web != null && !offline) web.evaluateJavascript(UpdateSheet.script(json), null);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        App.windowCreated();
        live = new java.lang.ref.WeakReference<>(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#141210"));
        holdSplash(root);

        try {
            web = new WebView(this);
        } catch (Throwable t) {
            // WebView выключен или обновляется прямо сейчас: без него окна нет,
            // и честнее отправить человека за обновлением, чем упасть.
            Toast.makeText(this, "Обновите Android System WebView и откройте приложение снова", Toast.LENGTH_LONG).show();
            openStore(webViewPackage());
            finish();
            return;
        }
        web.setBackgroundColor(Color.parseColor("#141210"));
        // Под страницей — снимок прошлого экрана, его видно во время жеста «назад».
        android.widget.ImageView under = new android.widget.ImageView(this);
        root.addView(under, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        fitInsets(root);
        backPreview = new BackPreview(web, under);
        lock = new AppLock(this, root);
        setup(web);

        Notes.channel(this);
        NotesJob.schedule(this);
        // 1.6.0: живые превью в списке виджетов на Android 15+ (раз на версию).
        new Thread(() -> Widgets.publishPreviews(getApplicationContext()), "previews").start();
        updater = Updater.get(this);
        updater.feedFrom(getIntent());

        if (webViewMajor() > 0 && webViewMajor() < MIN_WEBVIEW) {
            showPage(oldWebViewPage());
        } else if (state != null && web.restoreState(state) != null) {
            // Вернулись после того, как система выгрузила приложение.
        } else {
            web.loadUrl(urlFrom(getIntent()));
        }
        takeShare(getIntent());
        askNotifications();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (updater != null && intent.hasExtra(Updater.EXTRA_FEED)) {
            updater.feedFrom(intent);
            updater.check();
            updater.commandFrom(intent);
        }
        if (web != null && intent.getData() != null) web.loadUrl(urlFrom(intent));
        takeShare(intent);
    }

    static final String TALK = "https://" + HOST + "/app/talk";
    private static final long SHARE_MAX_BYTES = 20L * 1024 * 1024;
    private static final int SHARE_MAX_FILES = 10;

    /**
     * «Поделиться → Отправить Паше» из любого приложения (с 1.3.0): текст,
     * ссылка, снимок экрана, файлы. Читаем их в фоне, держим до тех пор, пока
     * чат не заберёт (`AutoPashaShare.take()` в components/talk-composer.tsx),
     * и открываем чат. Отправляет человек сам — поле и вложения уже заполнены.
     */
    private void takeShare(Intent intent) {
        if (intent == null || web == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_SEND_MULTIPLE.equals(action)) return;
        final String text = shareText(intent);
        final ArrayList<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> many = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (many != null) uris.addAll(many);
        } else {
            Uri one = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (one != null) uris.add(one);
        }
        // Повторный поворот экрана не должен прислать то же самое второй раз.
        intent.setAction(Intent.ACTION_VIEW);
        new Thread(() -> {
            JSONObject o = new JSONObject();
            int skipped = 0;
            try {
                if (text != null && !text.isEmpty()) o.put("text", text);
                JSONArray files = new JSONArray();
                long total = 0;
                for (Uri u : uris) {
                    if (files.length() >= SHARE_MAX_FILES) {
                        skipped++;
                        continue;
                    }
                    byte[] bytes = readUri(u, SHARE_MAX_BYTES - total);
                    if (bytes == null) {
                        skipped++;
                        continue;
                    }
                    total += bytes.length;
                    String type = getContentResolver().getType(u);
                    files.put(new JSONObject()
                        .put("name", displayName(u))
                        .put("type", type == null ? "" : type)
                        .put("b64", Base64.encodeToString(bytes, Base64.NO_WRAP)));
                }
                if (files.length() > 0) o.put("files", files);
            } catch (Exception ignored) {
            }
            final int lost = skipped;
            final String json = o.length() == 0 ? null : o.toString();
            runOnUiThread(() -> {
                if (lost > 0) Toast.makeText(this, "Не всё влезло: до " + SHARE_MAX_FILES + " файлов и 20 МБ за раз", Toast.LENGTH_LONG).show();
                if (json == null || web == null) return;
                pendingShare = json;
                String now = web.getUrl();
                Uri cur = now == null ? null : Uri.parse(now);
                // Чат того же адреса, где человек вошёл (autopasha.ru или демо).
                String talk = cur != null && isOurs(cur) ? "https://" + cur.getHost() + "/app/talk" : TALK;
                if (now != null && now.startsWith(talk) && !offline) {
                    web.evaluateJavascript("window.dispatchEvent(new Event('autopasha:share'))", null);
                } else {
                    web.loadUrl(talk);
                }
            });
        }, "share").start();
    }

    private static String shareText(Intent intent) {
        CharSequence t = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        String subject = intent.getStringExtra(Intent.EXTRA_SUBJECT);
        String text = t == null ? "" : t.toString().trim();
        if (subject != null && !subject.trim().isEmpty() && !text.contains(subject.trim())) {
            text = text.isEmpty() ? subject.trim() : subject.trim() + "\n" + text;
        }
        return text;
    }

    private byte[] readUri(Uri u, long room) {
        if (room <= 0) return null;
        try (InputStream in = getContentResolver().openInputStream(u)) {
            if (in == null) return null;
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[64 * 1024];
            int n;
            long got = 0;
            while ((n = in.read(chunk)) > 0) {
                got += n;
                if (got > room) return null;
                buf.write(chunk, 0, n);
            }
            return buf.toByteArray();
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    private String displayName(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.isEmpty()) return n;
            }
        } catch (Exception ignored) {
        }
        String last = u.getLastPathSegment();
        return last == null || last.isEmpty() ? "файл" : last;
    }

    /**
     * Мост буфера обмена (1.4.0). Владелец 05.12: «вставки скринов из буфера
     * обмена — удобно». В WebView ни долгое нажатие в поле, ни
     * navigator.clipboard.read() картинку из буфера не отдают, поэтому чат
     * спрашивает её у окна.
     *
     * peek() смотрит только описание буфера: getPrimaryClipDescription не
     * показывает тост Android 12+ «приложение вставило из буфера», чтение
     * содержимого — только по нажатию человека, в image().
     */
    private class ClipBridge {
        @JavascriptInterface
        public String peek() {
            try {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm == null || !cm.hasPrimaryClip()) return "";
                android.content.ClipDescription d = cm.getPrimaryClipDescription();
                if (d == null || !d.hasMimeType("image/*")) return "";
                long at = Build.VERSION.SDK_INT >= 26 ? d.getTimestamp() : 0;
                return new JSONObject().put("image", true).put("at", at).toString();
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public String image() {
            try {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm == null || !cm.hasPrimaryClip()) return "";
                android.content.ClipData clip = cm.getPrimaryClip();
                if (clip == null) return "";
                JSONArray files = new JSONArray();
                for (int i = 0; i < clip.getItemCount() && files.length() < 5; i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u == null) continue;
                    String type = getContentResolver().getType(u);
                    if (type == null || !type.startsWith("image/")) continue;
                    byte[] bytes = readUri(u, 15L * 1024 * 1024);
                    if (bytes == null) continue;
                    files.put(new JSONObject()
                        .put("name", displayName(u))
                        .put("type", type)
                        .put("b64", Base64.encodeToString(bytes, Base64.NO_WRAP)));
                }
                if (files.length() == 0) {
                    CharSequence text = clip.getItemCount() > 0 ? clip.getItemAt(0).coerceToText(LauncherActivity.this) : null;
                    return text == null || text.length() == 0 ? "" : new JSONObject().put("text", text.toString()).toString();
                }
                return new JSONObject().put("files", files).toString();
            } catch (Exception | OutOfMemoryError e) {
                return "";
            }
        }
    }

    /** Мост для чата: отдать присланное через «Поделиться» один раз. */
    private class ShareBridge {
        @JavascriptInterface
        public String take() {
            String s = pendingShare;
            pendingShare = null;
            return s == null ? "" : s;
        }
    }

    /**
     * «+» чата: последние фото с телефона (1.5.0, Photos.java). Методы зовёт
     * страница из своего потока; системный вопрос и настройки — в главном.
     */
    private class PhotosBridge {
        @JavascriptInterface
        public String state() {
            return pageOurs ? Photos.state(LauncherActivity.this) : "{\"access\":\"none\",\"canAsk\":false}";
        }

        @JavascriptInterface
        public void ask() {
            if (!pageOurs) return;
            runOnUiThread(() -> {
                if (Photos.canAsk(LauncherActivity.this)) {
                    Photos.markAsked(LauncherActivity.this);
                    requestPermissions(Photos.permissions(), REQ_PHOTOS);
                } else if (!"all".equals(Photos.access(LauncherActivity.this))) {
                    openAppSettings();
                }
            });
        }

        @JavascriptInterface
        public String recent(int n) {
            return pageOurs ? Photos.recent(getApplicationContext(), n) : "[]";
        }

        @JavascriptInterface
        public String take(String id) {
            if (!pageOurs || "none".equals(Photos.access(LauncherActivity.this))) return "";
            try {
                Uri u = Photos.uri(id);
                if (u == null) return "";
                String type = getContentResolver().getType(u);
                byte[] bytes = readUri(u, Photos.MAX_BYTES);
                if (bytes == null) return "";
                return new JSONObject()
                    .put("name", displayName(u))
                    .put("type", type == null ? "image/jpeg" : type)
                    .put("b64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                    .toString();
            } catch (Exception | OutOfMemoryError e) {
                return "";
            }
        }
    }

    /** Ответ на вопрос о галерее — в страницу: полоса фото в «+» перерисуется. */
    private void photosAnswered() {
        if (web == null) return;
        web.evaluateJavascript("window.dispatchEvent(new CustomEvent('autopasha:photos',{detail:"
            + Photos.state(this) + "}))", null);
    }

    /** Адрес из ярлыка, ссылки или уведомления; чужие адреса в окно не пускаем. */
    static String urlFrom(Intent intent) {
        Uri data = intent == null ? null : intent.getData();
        if (data != null && isOurs(data)) return data.toString();
        return HOME;
    }

    static boolean isOurs(Uri uri) {
        String host = uri.getHost();
        return "https".equals(uri.getScheme()) && host != null && (host.equals(HOST) || host.endsWith("." + HOST));
    }

    private void setup(WebView w) {
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setSupportZoom(false);
        // Кабинет узнаёт приложение по этой метке (components/push.tsx).
        s.setUserAgentString(s.getUserAgentString() + " AutoPashaApp/" + Notes.version(LauncherActivity.this));

        // 1.7.0: «назад» на целую страницу — из памяти, без новой загрузки.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.BACK_FORWARD_CACHE)) {
            try {
                androidx.webkit.WebSettingsCompat.setBackForwardCacheEnabled(s, true);
            } catch (Throwable ignored) {
            }
        }
        // 1.7.0: ключи доступа (passkey) на странице входа — через Credential Manager телефона.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) {
            androidx.webkit.WebSettingsCompat.setWebAuthenticationSupport(s, androidx.webkit.WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_APP);
        }

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(w, true);

        w.setOverScrollMode(View.OVER_SCROLL_NEVER);
        w.addJavascriptInterface(new Bridge(), "AutoPashaApp");
        w.addJavascriptInterface(new ShareBridge(), "AutoPashaShare");
        w.addJavascriptInterface(new ClipBridge(), "AutoPashaClip");
        w.addJavascriptInterface(new PhotosBridge(), "AutoPashaPhotos");
        w.addJavascriptInterface(new OutboxBridge(), "AutoPashaOutbox");
        w.setWebViewClient(new Client());
        w.setWebChromeClient(new Chrome());
        // Нативная запись голоса в обход ограничений WebView getUserMedia.
        // Сообщения принимает только основная страница кабинета, не вложенный отчёт.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(w, "AutoPashaVoice", Collections.singleton("https://" + HOST),
                    (view, message, origin, mainFrame, reply) -> {
                        if (!mainFrame) return;
                        String cmd = message.getData();
                        if ("start".equals(cmd)) {
                            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                startNativeVoice(reply);
                            } else if (micDialogOpen) {
                                reply.postMessage("{\"type\":\"busy\"}");
                            } else {
                                voiceReply = reply;
                                pendingVoiceStart = true;
                                askMic();
                            }
                        } else if ("stop".equals(cmd)) {
                            VoiceRecorder.Result res = voiceRecorder.stop();
                            voiceStreamReply = null;
                            if (res.error != null) {
                                reply.postMessage("{\"type\":\"error\",\"reason\":" + JSONObject.quote(res.error) + "}");
                            } else {
                                reply.postMessage(res.stoppedMessage());
                            }
                        } else if ("cancel".equals(cmd)) {
                            voiceRecorder.cancel();
                            voiceStreamReply = null;
                            reply.postMessage("{\"type\":\"cancelled\"}");
                        } else if ("settings".equals(cmd)) {
                            openAppSettings();
                        }
                    });
            // Кнопки плашки обновления (UpdateSheet): «Обновить», «Позже», «Открыть настройки».
            WebViewCompat.addWebMessageListener(w, "AutoPashaUpdate", Collections.singleton("https://" + HOST),
                    (view, message, origin, mainFrame, reply) -> {
                        if (mainFrame && updater != null && message.getData() != null) updater.command(message.getData());
                    });
            WebViewCompat.addWebMessageListener(w, "AutoPashaMic", Collections.singleton("https://" + HOST),
                    (view, message, origin, mainFrame, reply) -> {
                        if (!mainFrame || !"request".equals(message.getData())) return;
                        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            reply.postMessage("allowed");
                        } else if (micDialogOpen) {
                            reply.postMessage("busy");
                        } else {
                            micReply = reply;
                            askMic();
                        }
                    });
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(w, NATIVE_VOICE_SHIM, Collections.singleton("https://" + HOST));
        }
        w.setDownloadListener((url, ua, disposition, mime, length) -> download(url, ua, disposition, mime));
    }

    private void startNativeVoice(JavaScriptReplyProxy reply) {
        int take = ++voiceTake;
        String err = voiceRecorder.start(this, json -> postVoiceEvent(json), text -> runOnUiThread(() -> {
            // Запоздавший текст прошлой записи в новую не попадает.
            if (take == voiceTake && voiceRecorder.isRecording()) {
                postVoiceEvent("{\"type\":\"text\",\"text\":" + JSONObject.quote(text) + "}");
            }
        }));
        if (err != null) {
            voiceStreamReply = null;
            reply.postMessage("{\"type\":\"error\",\"reason\":" + JSONObject.quote(err) + "}");
            return;
        }
        voiceStreamReply = reply;
        reply.postMessage("{\"type\":\"started\"}");
    }

    private void postVoiceEvent(String json) {
        JavaScriptReplyProxy r = voiceStreamReply;
        if (r == null) return;
        try {
            r.postMessage(json);
        } catch (Throwable ignored) {
        }
    }

    private void openAppSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Откройте Настройки → Приложения → АвтоПаша → Разрешения", Toast.LENGTH_LONG).show();
        }
    }

    private class Client extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            return route(req.getUrl());
        }

        @Override
        public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
            micReply = null;
            voiceReply = null;
            voiceStreamReply = null;
            pendingVoiceStart = false;
            voiceRecorder.cancel();
            offline = OFFLINE_BASE.equals(url);
            pageOurs = url != null && isOurs(Uri.parse(url));
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            CookieManager.getInstance().flush();
            if (updateJson != null && !offline) view.evaluateJavascript(UpdateSheet.script(updateJson), null);
            updateBack();
        }

        @Override
        public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
            updateBack();
            if (backPreview != null) backPreview.arrived();
        }

        @Override
        public void onPageCommitVisible(WebView view, String url) {
            painted();
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
            if (req.isForMainFrame()) showPage(offlinePage());
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            // Система убила движок страницы (мало памяти). Без этого ответа
            // Android закрывает всё приложение; пересоздаём окно и открываем кабинет заново.
            if (web != null) {
                ((ViewGroup) web.getParent()).removeView(web);
                web.destroy();
                web = null;
            }
            recreate();
            return true;
        }
    }

    /** true — адрес обработан снаружи окна. */
    private boolean route(Uri uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme();
        if (scheme.equals("autopasha-retry")) {
            offline = false;
            web.loadUrl(HOME);
            return true;
        }
        if (scheme.equals("autopasha-webview-update")) {
            openStore(webViewPackage());
            return true;
        }
        if (isOurs(uri)) return false;
        if (scheme.equals("intent")) {
            try {
                Intent i = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME);
                i.addCategory(Intent.CATEGORY_BROWSABLE);
                i.setComponent(null);
                i.setSelector(null);
                startActivity(i);
            } catch (Exception e) {
                String fallback = null;
                try {
                    fallback = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url");
                } catch (Exception ignored) {
                }
                if (fallback != null) openOutside(Uri.parse(fallback));
            }
            return true;
        }
        // Чужие сайты, почта, телефон, Telegram — в своих приложениях: внутри окна
        // кабинета у человека нет адресной строки, и он не поймёт, где он.
        openOutside(uri);
        return true;
    }

    private void openOutside(Uri uri) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, uri);
            i.addCategory(Intent.CATEGORY_BROWSABLE);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Нечем открыть ссылку", Toast.LENGTH_SHORT).show();
        }
    }

    private class Chrome extends WebChromeClient {
        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = callback;
            Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            String[] types = params.getAcceptTypes();
            String type = types != null && types.length == 1 && types[0] != null && !types[0].isEmpty() ? types[0] : "*/*";
            pick.setType(type.contains("/") ? type : "*/*");
            if (params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            try {
                startActivityForResult(Intent.createChooser(pick, null), REQ_FILES);
                return true;
            } catch (ActivityNotFoundException e) {
                fileCallback = null;
                return false;
            }
        }

        @Override
        public boolean onCreateWindow(WebView view, boolean dialog, boolean userGesture, android.os.Message msg) {
            // target=_blank и window.open: свой адрес — в этом же окне, чужой — в браузер.
            WebView probe = new WebView(LauncherActivity.this);
            probe.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                    Uri uri = req.getUrl();
                    if (!route(uri)) web.loadUrl(uri.toString());
                    v.destroy();
                    return true;
                }
            });
            ((WebView.WebViewTransport) msg.obj).setWebView(probe);
            msg.sendToTarget();
            return true;
        }

        @Override
        public void onPermissionRequestCanceled(PermissionRequest req) {
            if (pendingMic == req) pendingMic = null;
        }

        @Override
        public void onPermissionRequest(PermissionRequest req) {
            runOnUiThread(() -> {
                boolean audio = false;
                for (String r : req.getResources()) if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) audio = true;
                if (!audio || !isOurs(req.getOrigin())) {
                    req.deny();
                    return;
                }
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    req.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
                } else if (micDialogOpen) {
                    req.deny();
                } else {
                    pendingMic = req;
                    askMic();
                }
            });
        }
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        if (lock != null && lock.onResult(req, result)) return;
        super.onActivityResult(req, result, data);
        if (req != REQ_FILES || fileCallback == null) return;
        Uri[] picked = null;
        if (result == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                int n = data.getClipData().getItemCount();
                picked = new Uri[n];
                for (int i = 0; i < n; i++) picked[i] = data.getClipData().getItemAt(i).getUri();
            } else if (data.getData() != null) {
                picked = new Uri[]{data.getData()};
            }
        }
        fileCallback.onReceiveValue(picked);
        fileCallback = null;
    }

    private void askMic() {
        micDialogOpen = true;
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        boolean ok = grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED;
        if (req == REQ_MIC) {
            micDialogOpen = false;
            if (voiceReply != null && pendingVoiceStart) {
                JavaScriptReplyProxy vr = voiceReply;
                voiceReply = null;
                pendingVoiceStart = false;
                if (ok) {
                    startNativeVoice(vr);
                } else {
                    boolean canAsk = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO);
                    vr.postMessage("{\"type\":\"denied\",\"permanent\":" + (!canAsk) + "}");
                }
            }
            if (micReply != null) {
                micReply.postMessage(ok ? "allowed" : "denied");
                micReply = null;
            }
            if (pendingMic != null) {
                if (ok) pendingMic.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
                else pendingMic.deny();
                pendingMic = null;
            }
        } else if (req == REQ_PHOTOS) {
            photosAnswered();
        } else if (req == REQ_STORAGE && pendingBlob != null) {
            if (ok) saveFile(pendingBlob.name, pendingBlob.mime, pendingBlob.bytes);
            else Toast.makeText(this, "Без доступа к памяти файл не сохранить", Toast.LENGTH_SHORT).show();
            pendingBlob = null;
        }
    }

    // ---- Файлы из кабинета ----

    private void download(String url, String ua, String disposition, String mime) {
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            // Файл собран в самой странице: читаем его там же и отдаём сюда.
            web.evaluateJavascript(
                "(function(){fetch('" + url.replace("'", "\\'") + "').then(function(r){return r.blob()}).then(function(b){"
                    + "var f=new FileReader();f.onload=function(){var s=String(f.result);"
                    + "AutoPashaApp.saveFile('', b.type||'', s.slice(s.indexOf(',')+1))};f.readAsDataURL(b)})})()",
                null);
            return;
        }
        try {
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
            String name = URLUtil.guessFileName(url, disposition, mime);
            r.setMimeType(mime);
            r.addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url));
            r.addRequestHeader("User-Agent", ua);
            r.setTitle(name);
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            ((DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE)).enqueue(r);
            Toast.makeText(this, "Скачиваю: " + name, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            openOutside(Uri.parse(url));
        }
    }

    private static class PendingBlob {
        final String name, mime;
        final byte[] bytes;

        PendingBlob(String name, String mime, byte[] bytes) {
            this.name = name;
            this.mime = mime;
            this.bytes = bytes;
        }
    }

    private class Bridge {
        /** 1.8.0: экран «Виджеты» из настроек кабинета. */
        @JavascriptInterface
        public void openWidgets() {
            runOnUiThread(() -> startActivity(new Intent(LauncherActivity.this, GalleryActivity.class)));
        }

        /** 1.7.0: отклик пальцу по слову страницы — send, reject, start, stop, toggle, tick (Haptic.perform). */
        @JavascriptInterface
        public void haptic(String kind) {
            runOnUiThread(() -> Haptic.perform(web, kind));
        }

        /** 1.7.0: последние запуски — сколько ждали первую отрисовку (App.stats). */
        @JavascriptInterface
        public String startup() {
            return App.stats(getApplicationContext());
        }

        /** 1.7.0: вход по отпечатку — {"on":…,"ability":"biometric|pin|none"}. */
        @JavascriptInterface
        public String lockState() {
            return AppLock.state(getApplicationContext());
        }

        /** Включить или выключить; ответ — событие `ap-lock` с новым состоянием. */
        @JavascriptInterface
        public void setLock(boolean on) {
            if (!pageOurs) return;
            runOnUiThread(() -> lock.set(on, () -> jsEvent("ap-lock", AppLock.state(getApplicationContext()))));
        }

        /**
         * 1.7.2: ключ доступа через Credential Manager телефона (Passkeys.java).
         * Ответ — событие `ap-passkey` с тем же id. Только своей странице.
         */
        @JavascriptInterface
        public void passkeyCreate(String id, String optionsJson) {
            if (!pageOurs) return;
            runOnUiThread(() -> Passkeys.create(LauncherActivity.this, id, optionsJson, d -> jsEvent("ap-passkey", d)));
        }

        @JavascriptInterface
        public void passkeyGet(String id, String optionsJson) {
            if (!pageOurs) return;
            runOnUiThread(() -> Passkeys.get(LauncherActivity.this, id, optionsJson, d -> jsEvent("ap-passkey", d)));
        }

        /** 1.7.3: системные настройки менеджеров паролей (Passkeys.openSettings). */
        @JavascriptInterface
        public void openCredentialSettings() {
            if (!pageOurs) return;
            runOnUiThread(() -> Passkeys.openSettings(LauncherActivity.this));
        }

        /** 1.7.0: Паша — помощник телефона по умолчанию? */
        @JavascriptInterface
        public boolean assistant() {
            return PashaAssist.isDefault(getApplicationContext());
        }

        @JavascriptInterface
        public void openAssistantSettings() {
            runOnUiThread(() -> PashaAssist.openSettings(LauncherActivity.this));
        }

        /** Трафик приложения по дням — строка в «Уведомлениях» кабинета (Traffic.java). */
        @JavascriptInterface
        public String traffic() {
            return Traffic.json(getApplicationContext());
        }

        @JavascriptInterface
        public void saveFile(String name, String mime, String base64) {
            byte[] bytes;
            try {
                bytes = Base64.decode(base64, Base64.DEFAULT);
            } catch (IllegalArgumentException e) {
                return;
            }
            String fname = name == null || name.isEmpty() ? "avtopasha-" + System.currentTimeMillis() + ext(mime) : name;
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT < 29
                    && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                    pendingBlob = new PendingBlob(fname, mime, bytes);
                    requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
                } else {
                    LauncherActivity.this.saveFile(fname, mime, bytes);
                }
            });
        }
    }

    private static String ext(String mime) {
        if (mime == null) return "";
        if (mime.equals("application/pdf")) return ".pdf";
        if (mime.equals("image/png")) return ".png";
        if (mime.equals("image/jpeg")) return ".jpg";
        if (mime.equals("text/csv")) return ".csv";
        if (mime.startsWith("text/")) return ".txt";
        return "";
    }

    private void saveFile(String name, String mime, byte[] bytes) {
        String type = mime == null || mime.isEmpty() ? "application/octet-stream" : mime;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                v.put(MediaStore.Downloads.MIME_TYPE, type);
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) throw new IllegalStateException("MediaStore");
                try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                    out.write(bytes);
                }
            } else {
                File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                dir.mkdirs();
                File f = new File(dir, name);
                try (FileOutputStream out = new FileOutputStream(f)) {
                    out.write(bytes);
                }
                ((DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE))
                    .addCompletedDownload(name, name, true, type, f.getAbsolutePath(), bytes.length, true);
            }
            Toast.makeText(this, "Сохранено в «Загрузки»: " + name, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "Не удалось сохранить файл", Toast.LENGTH_SHORT).show();
        }
    }

    // ---- 1.7.0: запуск, очередь, мосты ----

    /**
     * Android 12+: системная заставка держится, пока кабинет не нарисовал
     * первый кадр (но не дольше 1,5 с) — без тёмного пустого окна между ними.
     * https://developer.android.com/develop/ui/views/launch/splash-screen#suspend-drawing
     */
    private void holdSplash(View root) {
        if (Build.VERSION.SDK_INT < 31) return;
        long until = android.os.SystemClock.uptimeMillis() + 1500;
        root.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (painted || android.os.SystemClock.uptimeMillis() > until || (lock != null && lock.locked())) {
                    root.getViewTreeObserver().removeOnPreDrawListener(this);
                    return true;
                }
                root.postDelayed(root::invalidate, 50);
                return false;
            }
        });
    }

    private void painted() {
        if (painted) return;
        painted = true;
        App.firstPaint(getApplicationContext());
    }

    /** Очередь без сети что-то отправила: страница перечитает список (`ap-outbox`). */
    static void outboxChanged() {
        LauncherActivity a = live.get();
        if (a == null) return;
        a.runOnUiThread(() -> a.jsEvent("ap-outbox", "null"));
    }

    private void jsEvent(String name, String detailJson) {
        if (web == null || offline) return;
        web.evaluateJavascript("window.dispatchEvent(new CustomEvent('" + name + "',{detail:" + detailJson + "}))", null);
    }

    /**
     * Очередь без сети для поля ввода кабинета (`AutoPashaOutbox`): add(json) —
     * положить, list() — что ждёт, cancel(id), retry(id). Только своей странице.
     */
    private class OutboxBridge {
        @JavascriptInterface
        public String add(String json) {
            if (!pageOurs) return "!чужая страница";
            try {
                String id = Outbox.add(getApplicationContext(), new JSONObject(json));
                if (!id.startsWith("!")) runOnUiThread(() -> Haptic.perform(web, "send"));
                return id;
            } catch (Exception e) {
                return "!не удалось сохранить";
            }
        }

        @JavascriptInterface
        public String list() {
            return pageOurs ? Outbox.list(getApplicationContext()).toString() : "[]";
        }

        @JavascriptInterface
        public boolean cancel(String id) {
            return pageOurs && id != null && Outbox.cancel(getApplicationContext(), id);
        }

        @JavascriptInterface
        public void retry(String id) {
            if (pageOurs && id != null) Outbox.retry(getApplicationContext(), id);
        }
    }

    // ---- Назад ----

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack() && !offline) web.goBack();
        else super.onBackPressed();
    }

    /**
     * Android 16 при targetSdk 36 не зовёт onBackPressed: «назад» ловим
     * обработчиком, пока у страницы есть куда вернуться, а без истории
     * отдаём жест системе — она сворачивает приложение.
     */
    private void updateBack() {
        if (Build.VERSION.SDK_INT < 33 || web == null) return;
        boolean want = web.canGoBack() && !offline;
        if (want == backRegistered) return;
        OnBackInvokedDispatcher d = getOnBackInvokedDispatcher();
        Runnable goBack = () -> {
            if (web != null && web.canGoBack()) web.goBack();
        };
        // Android 14+: жест с превью прошлого экрана (BackPreview), 13 — просто «назад».
        if (backCallback == null && backPreview != null) backCallback = backPreview.callback(goBack);
        if (backCallback == null) backCallback = (OnBackInvokedCallback) goBack::run;
        if (want) d.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, (OnBackInvokedCallback) backCallback);
        else d.unregisterOnBackInvokedCallback((OnBackInvokedCallback) backCallback);
        backRegistered = want;
    }

    // ---- Окно ----

    /**
     * С Android 15 окно приложения с targetSdk 35+ всегда рисуется под
     * строкой состояния и под клавиатурой. Отступаем на системные полосы и
     * клавиатуру сами, иначе шапка кабинета уезжает под часы, а поле ввода
     * чата — под клавиатуру.
     */
    private void fitInsets(View root) {
        if (Build.VERSION.SDK_INT < 30) return; // до Android 11 окно само ужимается (adjustResize)
        getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime.bottom));
            return WindowInsets.CONSUMED;
        });
    }

    private void showPage(String html) {
        offline = true;
        web.loadDataWithBaseURL(OFFLINE_BASE, html, "text/html", "utf-8", null);
        updateBack();
    }

    private static String page(String title, String text, String href, String button) {
        return "<!doctype html><html lang=ru><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"
            + "<body style='margin:0;min-height:100vh;display:flex;flex-direction:column;justify-content:center;padding:0 28px;"
            + "background:#141210;color:#f2ede4;font-family:sans-serif'>"
            + "<p style='font-size:28px;font-weight:700;line-height:1.15;margin:0 0 14px'>" + title + "</p>"
            + "<p style='font-size:16px;line-height:1.45;opacity:.75;margin:0 0 28px'>" + text + "</p>"
            + "<a href='" + href + "' style='display:block;padding:16px 22px;border-radius:14px;background:#f2ede4;color:#141210;"
            + "font-weight:700;text-align:center;font-size:16px;text-decoration:none'>" + button + "</a></body></html>";
    }

    /**
     * «Нет связи» с игрой «Паша бежит» (1.4.0, Владелец 05.12: «когда интернета
     * нет — игра типа динозаврика, но с АвтоПашей»). Страница и игра лежат в
     * APK (assets из web/public/igra): сети нет, грузить их неоткуда. Скрипт
     * встраиваем в страницу, потому что она открыта под адресом сайта, а не
     * из assets. Не прочиталось — прежняя страница с кнопкой.
     */
    private String offlinePage() {
        try {
            String html = asset("index.html");
            String js = asset("pasha-run.js");
            String tag = "<script src=\"pasha-run.js\"></script>";
            if (html.contains(tag)) return html.replace(tag, "<script>" + js + "</script>");
        } catch (Exception | OutOfMemoryError ignored) {
        }
        return plainOfflinePage();
    }

    private String asset(String name) throws java.io.IOException {
        try (InputStream in = getAssets().open(name)) {
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[16 * 1024];
            int n;
            while ((n = in.read(chunk)) > 0) buf.write(chunk, 0, n);
            return buf.toString("UTF-8");
        }
    }

    private static String plainOfflinePage() {
        return page("Нет связи с кабинетом", "Проверьте интернет и попробуйте ещё раз. Ваши дела и переписка на месте.",
            "autopasha-retry:", "Повторить");
    }

    private static String oldWebViewPage() {
        return page("Обновите просмотр страниц",
            "На телефоне старая версия Android System WebView, кабинет на ней не откроется. Обновите её в магазине приложений и откройте АвтоПашу снова.",
            "autopasha-webview-update:", "Обновить");
    }

    private int webViewMajor() {
        try {
            Matcher m = Pattern.compile("Chrome/(\\d+)").matcher(WebSettings.getDefaultUserAgent(this));
            return m.find() ? Integer.parseInt(m.group(1)) : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private String webViewPackage() {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                PackageInfo p = WebView.getCurrentWebViewPackage();
                if (p != null) return p.packageName;
            } catch (Throwable ignored) {
            }
        }
        return "com.google.android.webview";
    }

    private void openStore(String pkg) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException e) {
            openOutside(Uri.parse("https://play.google.com/store/apps/details?id=" + pkg));
        }
    }

    /** Разрешение на уведомления (Android 13+) спрашиваем один раз, при первом запуске. */
    private void askNotifications() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        android.content.SharedPreferences p = getSharedPreferences("app", MODE_PRIVATE);
        if (p.getBoolean("asked_notify", false)) return;
        p.edit().putBoolean("asked_notify", true).apply();
        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (web != null && !offline) web.saveState(out);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) {
            web.onResume();
            web.resumeTimers();
        }
        Traffic.record(this);
        // Новая версия: при запуске и возврате в окно, сеть — не чаще раза в сутки.
        if (updater != null) {
            updater.attach(updateUi);
            updater.check();
        }
        // Человек смотрит кабинет сам: то, что пришло до этой минуты, звонить не должно.
        Notes.seenNow(this);
    }

    @Override
    protected void onPause() {
        if (web != null) {
            web.onPause();
            // onPause останавливает отрисовку, но не скрипты: таймеры страницы
            // в свёрнутом приложении крутились дальше. pauseTimers замораживает
            // их до возврата (WebView один, глобальность нам не мешает).
            web.pauseTimers();
        }
        CookieManager.getInstance().flush();
        Traffic.record(this);
        // Виджет на экране показывает то, что человек только что видел.
        if (Widgets.any(this)) NotesJob.soon(this);
        Notes.seenNow(this);
        super.onPause();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (lock != null) lock.arrived(coldStart);
        coldStart = false;
        // Вернулись в окно: очередь без сети — попробовать сразу, вдруг связь уже есть.
        if (Outbox.pending(this) > 0) Outbox.schedule(this);
    }

    @Override
    protected void onStop() {
        if (lock != null) lock.left();
        if (voiceRecorder.isRecording()) {
            voiceRecorder.cancel();
            postVoiceEvent("{\"type\":\"cancelled\"}");
            voiceStreamReply = null;
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        voiceRecorder.cancel();
        if (backPreview != null) backPreview.release();
        if (updater != null) updater.detach(updateUi);
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    /**
     * Подхватывает веб-запись на уже работающем сайте до его обновления, а после
     * обновления страницы с прямым мостом {@code __apNativeVoiceDirect} уступает ей дорогу.
     */
    private static final String NATIVE_VOICE_SHIM =
        "(function(){"
        + "if(window!==window.top||window.__apVoiceShimInstalled)return;"
        + "window.__apVoiceShimInstalled=true;"
        + "var latestLevel=0,recordingActive=false,stopping=false,pendingStart=null,pendingStop=null;"
        + "function ensureBridge(){"
        + "  var v=window.AutoPashaVoice;if(!v)return null;"
        + "  if(!v.__apHooked){v.__apHooked=true;v.onmessage=function(ev){"
        + "    if(window.__apNativeVoiceDirect&&typeof window.__apOnVoiceMessage==='function'){window.__apOnVoiceMessage(ev);return;}"
        + "    var d;try{d=JSON.parse(ev.data);}catch(_){return;}"
        + "    if(d.type==='level'){latestLevel=d.v||0;return;}"
        + "    if(d.type==='started'){recordingActive=true;stopping=false;latestLevel=0;if(pendingStart){var r=pendingStart.resolve;pendingStart=null;r();}return;}"
        + "    if(d.type==='denied'){recordingActive=false;stopping=false;if(pendingStart){var rj=pendingStart.reject;pendingStart=null;rj(new DOMException('Микрофон не разрешён','NotAllowedError'));}return;}"
        + "    if(d.type==='busy'||d.type==='error'){"
        + "      recordingActive=false;stopping=false;"
        + "      if(pendingStart){var rj2=pendingStart.reject;pendingStart=null;rj2(new DOMException(d.reason||'Не удалось открыть микрофон','NotReadableError'));}"
        + "      if(pendingStop){var srj=pendingStop.reject;pendingStop=null;srj(new Error(d.reason||'stop_failed'));}"
        + "      return;"
        + "    }"
        + "    if(d.type==='stopped'){"
        + "      recordingActive=false;stopping=false;"
        + "      if(pendingStop){var srs=pendingStop.resolve;pendingStop=null;"
        + "        try{var raw=atob(d.b64||''),len=raw.length,u8=new Uint8Array(len);for(var i=0;i<len;i++)u8[i]=raw.charCodeAt(i);srs(new Blob([u8],{type:d.mime||'audio/mp4'}));}"
        + "        catch(_){srs(new Blob([],{type:'audio/mp4'}));}}"
        + "      return;"
        + "    }"
        + "    if(d.type==='cancelled'){recordingActive=false;stopping=false;if(pendingStop){var srj2=pendingStop.reject;pendingStop=null;srj2(new Error('cancelled'));}}"
        + "  };}"
        + "  return v;"
        + "}"
        + "var md=navigator.mediaDevices;"
        + "if(md&&typeof md.getUserMedia==='function'){"
        + "  var origGUM=md.getUserMedia.bind(md);"
        + "  md.getUserMedia=function(c){"
        + "    var v=!window.__apNativeVoiceDirect&&c&&c.audio&&!c.video?ensureBridge():null;"
        + "    if(!v)return origGUM(c);"
        + "    return new Promise(function(resolve,reject){"
        + "      pendingStart={resolve:function(){"
        + "        var tr={kind:'audio',enabled:true,readyState:'live',stop:function(){if(this.readyState==='ended')return;this.readyState='ended';if(recordingActive&&!stopping)try{v.postMessage('cancel');}catch(_){}}};"
        + "        resolve({__apNative:true,active:true,getTracks:function(){return[tr];},getAudioTracks:function(){return[tr];},getVideoTracks:function(){return[];}});"
        + "      },reject:reject};"
        + "      try{v.postMessage('start');}catch(e){pendingStart=null;reject(e);}"
        + "    });"
        + "  };"
        + "}"
        + "var OrigMR=window.MediaRecorder;"
        + "if(OrigMR){"
        + "  var NativeMR=function(stream,opts){"
        + "    if(!stream||!stream.__apNative)return new OrigMR(stream,opts);"
        + "    var self=this;self.mimeType='audio/mp4';self.state='inactive';self.ondataavailable=null;self.onstop=null;"
        + "    self.start=function(){self.state='recording';};"
        + "    self.stop=function(){"
        + "      if(self.state==='inactive')return;self.state='inactive';stopping=true;"
        + "      var v=ensureBridge();"
        + "      if(!v){stopping=false;if(self.onstop)self.onstop();return;}"
        + "      pendingStop={resolve:function(blob){if(self.ondataavailable)try{self.ondataavailable({data:blob});}catch(_){}if(self.onstop)self.onstop();},reject:function(){if(self.ondataavailable)try{self.ondataavailable({data:new Blob([],{type:'audio/mp4'})});}catch(_){}if(self.onstop)self.onstop();}};"
        + "      try{v.postMessage('stop');}catch(_){pendingStop=null;stopping=false;if(self.onstop)self.onstop();}"
        + "    };"
        + "  };"
        + "  NativeMR.isTypeSupported=function(t){return OrigMR.isTypeSupported?OrigMR.isTypeSupported(t):t==='audio/mp4';};"
        + "  window.MediaRecorder=NativeMR;"
        + "}"
        + "['AudioContext','webkitAudioContext'].forEach(function(k){"
        + "  var AC=window[k];if(!AC||!AC.prototype)return;"
        + "  var origCMS=AC.prototype.createMediaStreamSource;"
        + "  if(origCMS)AC.prototype.createMediaStreamSource=function(s){if(s&&s.__apNative){this.__apNativeCtx=true;return{connect:function(){},disconnect:function(){}};}return origCMS.apply(this,arguments);};"
        + "  var origCA=AC.prototype.createAnalyser;"
        + "  if(origCA)AC.prototype.createAnalyser=function(){"
        + "    var an=origCA.apply(this,arguments),ctx=this;"
        + "    if(an&&an.getByteTimeDomainData){var origGB=an.getByteTimeDomainData.bind(an);an.getByteTimeDomainData=function(buf){if(ctx.__apNativeCtx||recordingActive){buf.fill(128);if(buf.length)buf[0]=128+Math.round(latestLevel*45);return;}return origGB(buf);};}"
        + "    return an;"
        + "  };"
        + "});"
        + "})();";
}
