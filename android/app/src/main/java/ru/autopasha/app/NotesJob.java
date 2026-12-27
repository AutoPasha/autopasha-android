package ru.autopasha.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/**
 * Опрос уведомлений раз в 15 минут (чаще Android периодическим задачам не
 * разрешает), только при сети, и после перезагрузки телефона тоже.
 */
public class NotesJob extends JobService {
    private static final int ID = 7001;
    private static final int ID_SOON = 7002;

    static void schedule(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null || js.getPendingJob(ID) != null) return;
        js.schedule(new JobInfo.Builder(ID, new ComponentName(c, NotesJob.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(15 * 60 * 1000L)
            .setPersisted(true)
            .build());
    }

    /**
     * Один опрос как можно скорее, при сети: поставили виджет или вышли из
     * приложения — виджет должен показать свежее, а не то, что было 15 минут назад.
     */
    static void soon(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js == null) return;
        js.schedule(new JobInfo.Builder(ID_SOON, new ComponentName(c, NotesJob.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setOverrideDeadline(60 * 1000L)
            .build());
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            boolean retry = false;
            try {
                Notes.poll(getApplicationContext());
            } catch (Exception e) {
                retry = true;
            }
            jobFinished(params, retry);
        }, "notes").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
