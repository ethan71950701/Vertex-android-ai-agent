package com.phoneai.mailer;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** 系統每 15 分鐘叫一次：該寄信就寄。 */
public class MailerJob extends JobService {
    @Override public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            try { Mailer.runIfDue(this); } catch (Exception ignored) { }
            jobFinished(params, false);
        }, "mailer-run").start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) { return true; }
}
