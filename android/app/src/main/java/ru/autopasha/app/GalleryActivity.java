package ru.autopasha.app;

import android.app.Activity;
import android.app.StatusBarManager;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RemoteViews;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

/**
 * Экран «Виджеты» (1.8.0): все виджеты живыми превью на своих данных, стиль
 * цветов и «на экран» одним касанием — о виджетах больше не надо догадываться.
 *
 * Он же — настройка виджета (долгое нажатие → шестерёнка на Android 12+, а при
 * добавлении из списка открывается сам): тогда на экране один этот виджет, его
 * личный цвет и «готово».
 */
public class GalleryActivity extends Activity {
    private int widgetId = AppWidgetManager.INVALID_APPWIDGET_ID;
    private Widgets.Kind only;
    private int style;
    private LinearLayout page;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        widgetId = getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            // Ушли «назад» — виджет не ставится: так велит система настройки виджетов.
            setResult(RESULT_CANCELED, result());
            AppWidgetProviderInfo info = AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId);
            if (info != null) {
                for (Widgets.Kind k : Widgets.KINDS) if (k.cls.getName().equals(info.provider.getClassName())) only = k;
            }
            if (only == null) {
                finish();
                return;
            }
            style = Look.of(this, widgetId).style;
        } else {
            style = Look.common(this);
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(getColor(R.color.k_soft));
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(20), dp(16), dp(28));
        scroll.addView(page);
        // Android 15+ рисует окно во весь экран: отступы под строку состояния и жесты.
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            page.setPadding(dp(16), dp(20) + insets.getSystemWindowInsetTop(), dp(16), dp(28) + insets.getSystemWindowInsetBottom());
            return insets;
        });
        getWindow().setStatusBarColor(getColor(R.color.k_soft));
        boolean night = (getResources().getConfiguration().uiMode & 0x30) == 0x20;
        if (!night) scroll.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        setContentView(scroll);
        draw();
    }

    private Intent result() {
        return new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId);
    }

    private void draw() {
        page.removeAllViews();
        TextView title = heading(only == null ? "виджеты" : getString(only.label).toLowerCase(), 28);
        page.addView(title);
        page.addView(note(only == null ? "Живые, с вашими делами. Растягиваются: чем больше виджет, тем больше на нём видно."
            : getString(only.about)));

        LinearLayout styles = new LinearLayout(this);
        styles.setPadding(0, dp(16), 0, dp(8));
        chip(styles, "как в кабинете", Look.CABINET);
        if (Build.VERSION.SDK_INT >= 31) chip(styles, "под обои", Look.WALLPAPER);
        chip(styles, "стекло", Look.GLASS);
        page.addView(styles);

        if (only != null) {
            page.addView(preview(only));
            page.addView(button("готово", true, v -> {
                Look.setFor(this, widgetId, style);
                Widgets.update(this, AppWidgetManager.getInstance(this), new int[]{widgetId}, only.cls);
                NotesJob.soon(this);
                setResult(RESULT_OK, result());
                finish();
            }), spaced(20));
            return;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            page.addView(button("добавить «Паше голосом» в шторку", false, v -> addTile()), spaced(6));
        }
        for (Widgets.Kind k : Widgets.KINDS) {
            page.addView(heading(getString(k.label).toLowerCase(), 17), spaced(26));
            page.addView(note(getString(k.about)));
            page.addView(preview(k), spaced(10));
            page.addView(button("на рабочий стол", true, v -> pin(k)), spaced(10));
        }
    }

    private View preview(Widgets.Kind k) {
        JSONObject state = Widgets.state(this);
        // До входа — пример, чтобы было видно, каким виджет будет.
        if (state == null) state = Widgets.demo();
        float width = getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density - 32;
        int w = (int) Math.min(width, k.preview[0]);
        int h = k.preview[1];
        FrameLayout box = new FrameLayout(this);
        try {
            RemoteViews rv = k.painter.paint(this, new Look(this, style), state, w, h);
            View v = rv.apply(getApplicationContext(), box);
            box.addView(v, new FrameLayout.LayoutParams(dp(w), dp(h), Gravity.CENTER_HORIZONTAL));
        } catch (Exception e) {
            box.addView(note("Превью не нарисовалось, а на рабочем столе виджет работает"));
        }
        // Нажатия превью настоящие (ответ, запись) — накрываем прозрачным слоем.
        View shield = new View(this);
        shield.setClickable(true);
        box.addView(shield, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(h)));
        return box;
    }

    private void pin(Widgets.Kind k) {
        AppWidgetManager m = AppWidgetManager.getInstance(this);
        boolean asked = false;
        if (Build.VERSION.SDK_INT >= 26 && m.isRequestPinAppWidgetSupported()) {
            asked = m.requestPinAppWidget(new ComponentName(this, k.cls), null, null);
        }
        // Xiaomi молча не показывает окно без разрешения «ярлыки на рабочем столе».
        Toast.makeText(this, asked ? "Не появилось? Долгое нажатие на рабочем столе → Виджеты → АвтоПаша"
            : "Долгое нажатие на рабочем столе → Виджеты → АвтоПаша", Toast.LENGTH_LONG).show();
    }

    private void addTile() {
        if (Build.VERSION.SDK_INT < 33) return;
        StatusBarManager bar = getSystemService(StatusBarManager.class);
        bar.requestAddTileService(new ComponentName(this, VoiceTile.class), getString(R.string.tile_voice),
            Icon.createWithResource(this, R.drawable.ic_tile_voice), getMainExecutor(), code -> {
                if (code == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                    Toast.makeText(this, "Кнопка уже в шторке", Toast.LENGTH_SHORT).show();
                }
            });
    }

    private void chip(LinearLayout row, String label, int value) {
        boolean on = style == value;
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(13);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setTextColor(getColor(on ? R.color.k_soft : R.color.k_ink));
        t.setPadding(dp(14), dp(9), dp(14), dp(9));
        t.setBackground(round(getColor(on ? R.color.k_ink : R.color.k_paper), 100));
        t.setSelected(on);
        t.setOnClickListener(v -> {
            style = value;
            if (only == null) {
                Look.setCommon(this, value);
                Widgets.refreshAll(this);
            }
            draw();
        });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMarginEnd(dp(8));
        row.addView(t, p);
    }

    private TextView heading(String text, int size) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTypeface(Art.head(this));
        t.setTextSize(size);
        t.setTextColor(getColor(R.color.k_ink));
        return t;
    }

    private TextView note(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(14);
        t.setTextColor(getColor(R.color.k_ink2));
        t.setPadding(0, dp(6), 0, 0);
        return t;
    }

    private TextView button(String text, boolean hot, View.OnClickListener tap) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(15);
        t.setGravity(Gravity.CENTER);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setTextColor(hot ? getColor(R.color.k_on_bright) : getColor(R.color.k_ink));
        t.setPadding(dp(18), dp(13), dp(18), dp(13));
        t.setBackground(round(getColor(hot ? R.color.k_hero : R.color.k_paper), 100));
        t.setOnClickListener(tap);
        return t;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color == 0 ? Color.TRANSPARENT : color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private LinearLayout.LayoutParams spaced(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(top);
        return p;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
