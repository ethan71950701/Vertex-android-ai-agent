package com.phoneai.mailer;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** 備用：系統每 15 分鐘叫一次，只負責確認 5 分鐘的鬧鐘還在跑（被清掉或逾時就補上）。 */
public class MailerJob extends JobService {
    @Override public boolean onStartJob(JobParameters params) {
        try { Mailer.ensureTick(this); } catch (Exception ignored) { }
        return false;
    }

    @Override public boolean onStopJob(JobParameters params) { return false; }
}
