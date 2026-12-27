package ru.autopasha.app;

import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;

import org.json.JSONObject;

/**
 * Кнопки уведомлений (1.8.0): ответить на вопрос вариантом и написать Паше
 * ответом прямо из шторки, не открывая приложение. Ответ на вопрос идёт той же
 * ручкой, что кнопка виджета (`/api/cabinet/app-answer`), реплика — через
 * очередь без сети (Outbox), поэтому не теряется в метро.
 */
public class NoteActions extends BroadcastReceiver {
    static final String ANSWER = "ru.autopasha.app.NOTE_ANSWER";
    static final String REPLY = "ru.autopasha.app.NOTE_REPLY";
    static final String TEXT = "reply";

    static PendingIntent answer(Context c, JSONObject note, String id, String option, int code) {
        Intent i = new Intent(c, NoteActions.class).setAction(ANSWER)
            .putExtra("note", note.toString()).putExtra("id", id).putExtra("option", option);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(c, code, i, flags);
    }

    /** Поле ответа дописывает текст в намерение, поэтому оно изменяемое. */
    static PendingIntent reply(Context c, JSONObject note, int code) {
        Intent i = new Intent(c, NoteActions.class).setAction(REPLY).putExtra("note", note.toString());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
        return PendingIntent.getBroadcast(c, code, i, flags);
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        Context app = c.getApplicationContext();
        JSONObject note;
        try {
            note = new JSONObject(intent.getStringExtra("note"));
        } catch (Exception e) {
            return;
        }
        if (ANSWER.equals(intent.getAction())) {
            answerNow(app, note, intent.getStringExtra("id"), intent.getStringExtra("option"));
        } else if (REPLY.equals(intent.getAction())) {
            Bundle typed = RemoteInput.getResultsFromIntent(intent);
            CharSequence text = typed == null ? null : typed.getCharSequence(TEXT);
            if (text != null && text.toString().trim().length() > 0) replyNow(app, note, text.toString().trim());
        }
    }

    private void answerNow(Context app, JSONObject note, String id, String option) {
        if (id == null || option == null) return;
        Notes.answering(app, note, "Отправляю «" + option + "»…");
        PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                Api.Reply r = Api.postJson(app, "/api/cabinet/app-answer", new JSONObject().put("id", id).put("option", option));
                if (r.ok()) {
                    Haptic.tick(app);
                    Notes.answered(app, note, "Ответили: «" + option + "»");
                    NotesJob.soon(app);
                } else {
                    Notes.answerFailed(app, note, r.error());
                }
            } catch (Exception e) {
                Notes.answerFailed(app, note, "Не ушло, попробуйте ещё");
            } finally {
                pending.finish();
            }
        }, "note-answer").start();
    }

    private void replyNow(Context app, JSONObject note, String text) {
        PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                String id = Outbox.add(app, new JSONObject().put("text", text).put("asTask", false));
                if (id.startsWith("!")) {
                    Notes.answerFailed(app, note, id.substring(1));
                    return;
                }
                if (Outbox.flush(app)) Outbox.schedule(app);
                Notes.replied(app, note, text);
            } catch (Exception e) {
                Notes.answerFailed(app, note, "Не ушло, попробуйте из приложения");
            } finally {
                pending.finish();
            }
        }, "note-reply").start();
    }

    static void cancel(Context c, String tag) {
        c.getSystemService(NotificationManager.class).cancel(tag, 1);
    }
}
