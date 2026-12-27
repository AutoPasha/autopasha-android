package ru.autopasha.app;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.os.Bundle;

/** Общее поведение виджетов: перерисоваться из сохранённого состояния (1.8.0). */
abstract class BaseWidget extends AppWidgetProvider {
    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        Widgets.update(c, m, ids, getClass());
    }

    @Override
    public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, Bundle o) {
        Widgets.update(c, m, new int[]{id}, getClass());
    }

    @Override
    public void onEnabled(Context c) {
        // Первый виджет на экране: свежее состояние сразу, а не через 15 минут.
        NotesJob.soon(c);
    }

    @Override
    public void onDeleted(Context c, int[] ids) {
        Look.forget(c, ids);
    }
}
