package ru.autopasha.app;

import android.Manifest;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Size;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;

/**
 * Последние фото с телефона прямо в «+» чата (1.5.0).
 *
 * Владелец 05.12 выбрал «ряд из 8 свежих снимков галереи, одно касание — и
 * приложено» среди радостей приложения. WebView галерею сам не видит, поэтому
 * чат спрашивает её у окна через мост `AutoPashaPhotos`
 * (web/lib/app-photos.ts):
 *
 * · `state()` — дано ли разрешение («all», «partial» на Android 14+, когда
 *   человек выбрал отдельные фото, «none») и можно ли ещё спросить;
 * · `ask()` — системный вопрос; ответ приходит в страницу событием
 *   `autopasha:photos`;
 * · `recent(n)` — до n свежих снимков миниатюрами (jpeg ~240 px, data URL);
 * · `take(id)` — сам снимок, до 15 МБ, только по нажатию.
 *
 * Разрешения по версиям — как велит документация Android: READ_MEDIA_IMAGES
 * с 13, вместе с READ_MEDIA_VISUAL_USER_SELECTED с 14 (иначе система на 14+
 * включает режим совместимости и каждый раз спрашивает заново), и
 * READ_EXTERNAL_STORAGE до 12 включительно.
 */
final class Photos {
    static final int MAX_BYTES = 15 * 1024 * 1024;
    private static final String PREFS = "photos";

    private Photos() {
    }

    static String[] permissions() {
        if (Build.VERSION.SDK_INT >= 34) {
            return new String[]{Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED};
        }
        if (Build.VERSION.SDK_INT >= 33) return new String[]{Manifest.permission.READ_MEDIA_IMAGES};
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    /** «all», «partial» или «none». */
    static String access(Context c) {
        if (Build.VERSION.SDK_INT >= 33) {
            if (granted(c, Manifest.permission.READ_MEDIA_IMAGES)) return "all";
            if (Build.VERSION.SDK_INT >= 34 && granted(c, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)) return "partial";
            return "none";
        }
        return granted(c, Manifest.permission.READ_EXTERNAL_STORAGE) ? "all" : "none";
    }

    private static boolean granted(Context c, String p) {
        return c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    static void markAsked(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("asked", true).apply();
    }

    /**
     * Можно ли ещё показать системный вопрос. Отказали «больше не спрашивать»
     * (или дважды подряд на Android 11+) — система молча отвечает «нет», и
     * кнопка «показывать фото» тогда ведёт в настройки приложения.
     */
    static boolean canAsk(Activity a) {
        if ("all".equals(access(a))) return false;
        boolean asked = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("asked", false);
        if (!asked) return true;
        // «partial» на 14+: спросить снова — значит дать выбрать другие фото.
        if ("partial".equals(access(a))) return true;
        for (String p : permissions()) if (a.shouldShowRequestPermissionRationale(p)) return true;
        return false;
    }

    static String state(Activity a) {
        try {
            return new JSONObject().put("access", access(a)).put("canAsk", canAsk(a)).toString();
        } catch (Exception e) {
            return "{\"access\":\"none\",\"canAsk\":false}";
        }
    }

    static String recent(Context c, int n) {
        JSONArray out = new JSONArray();
        if ("none".equals(access(c))) return out.toString();
        int limit = Math.max(1, Math.min(n, 12));
        ContentResolver cr = c.getContentResolver();
        Uri base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        String[] cols = {MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.MIME_TYPE};
        Cursor cur = null;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                Bundle args = new Bundle();
                args.putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, new String[]{MediaStore.Images.Media.DATE_ADDED});
                args.putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING);
                args.putInt(ContentResolver.QUERY_ARG_LIMIT, limit);
                cur = cr.query(base, cols, args, null);
            } else {
                cur = cr.query(base, cols, null, null, MediaStore.Images.Media.DATE_ADDED + " DESC");
            }
            if (cur == null) return out.toString();
            while (cur.moveToNext() && out.length() < limit) {
                long id = cur.getLong(0);
                String thumb = thumb(cr, id);
                if (thumb == null) continue;
                out.put(new JSONObject()
                    .put("id", String.valueOf(id))
                    .put("at", cur.getLong(1) * 1000L)
                    .put("type", cur.getString(2) == null ? "image/jpeg" : cur.getString(2))
                    .put("thumb", thumb));
            }
        } catch (Exception | OutOfMemoryError ignored) {
        } finally {
            if (cur != null) cur.close();
        }
        return out.toString();
    }

    @SuppressWarnings("deprecation")
    private static String thumb(ContentResolver cr, long id) {
        Bitmap b = null;
        try {
            Uri u = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
            b = Build.VERSION.SDK_INT >= 29
                ? cr.loadThumbnail(u, new Size(240, 240), null)
                : MediaStore.Images.Thumbnails.getThumbnail(cr, id, MediaStore.Images.Thumbnails.MINI_KIND, null);
            if (b == null) return null;
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.JPEG, 72, buf);
            return "data:image/jpeg;base64," + Base64.encodeToString(buf.toByteArray(), Base64.NO_WRAP);
        } catch (Exception | OutOfMemoryError e) {
            return null;
        } finally {
            if (b != null) b.recycle();
        }
    }

    static Uri uri(String id) {
        try {
            return ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Long.parseLong(id));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
