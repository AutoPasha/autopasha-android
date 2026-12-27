package ru.autopasha.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Два события обновления: ответ PackageInstaller на сессию установки
 * (подтвердить, готово, отказ) и замена пакета — после неё показываем
 * уведомление «обновлено», потому что Android сам окно не открывает.
 */
public class UpdateReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        String action = intent.getAction();
        if (Updater.ACTION_STATUS.equals(action)) {
            Updater.get(c).onStatus(c, intent);
        } else if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            Updater.replaced(c);
            // 1.8.0: виджеты перерисовать новой разметкой и сразу спросить состояние:
            // в сохранённом старой версией нет дел, «0 дел» было бы неправдой.
            if (Widgets.any(c)) {
                Widgets.refreshAll(c);
                NotesJob.soon(c);
            }
        }
    }
}
