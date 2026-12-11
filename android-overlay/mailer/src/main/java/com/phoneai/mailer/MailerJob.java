package com.phoneai.mailer;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** 系統每 15 分鐘叫一次：該寄信就寄。 */
public class MailerJob extends JobService {
    @Override public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            try { Mailer.runIfDue(this); } catch (Exception ignored) { }
            // 臨時排的那個（記到通知後 2 分鐘）：寄完還有剩（失敗、沒網路、一次寄不完）就請系統稍後重試
            boolean again = params.getJobId() == Mailer.JOB_ONCE && Mailer.on(this) && Mailer.configured(this) && Mailer.pending(this) > 0;
            jobFinished(params, again);
        }, "mailer-run").start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) { return true; }
}
