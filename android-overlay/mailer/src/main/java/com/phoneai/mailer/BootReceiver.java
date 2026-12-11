package com.phoneai.mailer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 開機後確認排程與 5 分鐘的鬧鐘還在（開著才註冊）。 */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if (Mailer.on(c)) { Mailer.ensureJob(c); Mailer.ensureTick(c); }
    }
}
