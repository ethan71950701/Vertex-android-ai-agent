package com.phoneai.mailer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 開機後確認排程還在（開著才註冊）。 */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) { if (Mailer.on(c)) { Mailer.ensureJob(c); if (Mailer.pending(c) > 0) Mailer.scheduleSoon(c, 60_000L); } }
}
