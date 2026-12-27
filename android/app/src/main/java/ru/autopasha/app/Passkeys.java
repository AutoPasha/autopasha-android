package ru.autopasha.app;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.os.CancellationSignal;
import android.provider.Settings;

import androidx.core.content.ContextCompat;
import androidx.credentials.CreateCredentialResponse;
import androidx.credentials.CreatePublicKeyCredentialRequest;
import androidx.credentials.CreatePublicKeyCredentialResponse;
import androidx.credentials.Credential;
import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.GetPublicKeyCredentialOption;
import androidx.credentials.PublicKeyCredential;
import androidx.credentials.exceptions.CreateCredentialException;
import androidx.credentials.exceptions.GetCredentialException;

import java.util.concurrent.Executor;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * 1.7.2: ключ доступа (passkey) через Credential Manager телефона напрямую, без
 * WebAuthn внутри WebView.
 *
 * Почему не WebView: в 1.7.0–1.7.1 `navigator.credentials.create()` на телефоне
 * Владелец (Android 17, WebView 158) четыре раза подряд упал с NotReadableError
 * «An unknown error occurred while talking to the credential manager»: WebView
 * сворачивает в эту строку любой отказ системы (TYPE_UNKNOWN, NO_CREATE_OPTIONS,
 * INTERRUPTED — `CredManHelper.java` в Chromium), и причину не видно. Здесь
 * приложение само зовёт androidx.credentials — штатный путь Android для
 * приложений — и отдаёт странице точный тип отказа и текст системы.
 *
 * Запрос и ответ — JSON WebAuthn (PublicKeyCredentialCreationOptionsJSON и
 * RegistrationResponseJSON), как у @simplewebauthn. Приложение проверяется по
 * assetlinks сайта (get_login_creds), в clientDataJSON уходит origin
 * `android:apk-key-hash:…` — его сервер уже принимает (`androidApkOrigins`).
 *
 * Сторонних библиотек поставщиков здесь нет: приложение под GPL-3.0 (android/asr).
 *
 * Ответ странице — событие `ap-passkey` с {id, ok, json} или {id, ok:false, type, message}.
 */
final class Passkeys {
    interface Reply {
        void send(String detailJson);
    }

    private Passkeys() {}

    static void create(Activity activity, String id, String requestJson, Reply reply) {
        CredentialManager cm = CredentialManager.create(activity);
        CreatePublicKeyCredentialRequest request;
        try {
            request = new CreatePublicKeyCredentialRequest(requestJson);
        } catch (RuntimeException e) {
            reply.send(fail(id, "bad_request", e.getMessage()));
            return;
        }
        Executor main = ContextCompat.getMainExecutor(activity);
        cm.createCredentialAsync(activity, request, new CancellationSignal(), main,
                createCallback(id, reply));
    }

    private static CredentialManagerCallback<CreateCredentialResponse, CreateCredentialException> createCallback(
            String id, Reply reply) {
        return new CredentialManagerCallback<CreateCredentialResponse, CreateCredentialException>() {
            @Override
            public void onResult(CreateCredentialResponse result) {
                if (result instanceof CreatePublicKeyCredentialResponse) {
                    reply.send(ok(id, ((CreatePublicKeyCredentialResponse) result).getRegistrationResponseJson()));
                } else {
                    reply.send(fail(id, "unexpected_response", result.getType()));
                }
            }

            @Override
            public void onError(CreateCredentialException e) {
                reply.send(fail(id, e.getType(), String.valueOf(e.getErrorMessage())));
            }
        };
    }

    private static CredentialManagerCallback<GetCredentialResponse, GetCredentialException> getCallback(
            String id, Reply reply) {
        return new CredentialManagerCallback<GetCredentialResponse, GetCredentialException>() {
            @Override
            public void onResult(GetCredentialResponse result) {
                Credential c = result.getCredential();
                if (c instanceof PublicKeyCredential) {
                    reply.send(ok(id, ((PublicKeyCredential) c).getAuthenticationResponseJson()));
                } else {
                    reply.send(fail(id, "unexpected_response", c.getType()));
                }
            }

            @Override
            public void onError(GetCredentialException e) {
                reply.send(fail(id, e.getType(), String.valueOf(e.getErrorMessage())));
            }
        };
    }

    static void get(Activity activity, String id, String requestJson, Reply reply) {
        CredentialManager cm = CredentialManager.create(activity);
        GetCredentialRequest request;
        try {
            request = new GetCredentialRequest.Builder()
                    .addCredentialOption(new GetPublicKeyCredentialOption(requestJson))
                    .build();
        } catch (RuntimeException e) {
            reply.send(fail(id, "bad_request", e.getMessage()));
            return;
        }
        Executor main = ContextCompat.getMainExecutor(activity);
        cm.getCredentialAsync(activity, request, new CancellationSignal(), main,
                getCallback(id, reply));
    }

    /**
     * 1.7.3: открыть системные настройки менеджеров паролей. Нужно, когда
     * создание ответило TYPE_NO_CREATE_OPTIONS: ни один поставщик ключей не
     * включён (телефоне владельца 11.12: OPPO, Android 17, «Google Менеджер паролей»
     * выключен в «Пароли и аккаунты»). На Android 14+ — штатный экран
     * поставщиков `CredentialManager.createSettingsPendingIntent()`, ниже — общие
     * настройки. ACTION_REQUEST_SET_AUTOFILL_SERVICE не годится: он просит сделать
     * автозаполнением само приложение и молча закрывается.
     */
    static void openSettings(Activity activity) {
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                PendingIntent pi = CredentialManager.create(activity).createSettingsPendingIntent();
                pi.send();
                return;
            } catch (Exception ignored) {
            }
        }
        try {
            activity.startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {
        }
    }

    private static String ok(String id, String json) {
        try {
            return new JSONObject().put("id", id).put("ok", true).put("json", json).toString();
        } catch (JSONException e) {
            return "null";
        }
    }

    private static String fail(String id, String type, String message) {
        try {
            return new JSONObject().put("id", id).put("ok", false)
                    .put("type", type == null ? "unknown" : type)
                    .put("message", message == null ? "" : message).toString();
        } catch (JSONException e) {
            return "null";
        }
    }
}
