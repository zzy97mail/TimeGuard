package com.timeguard.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Alarm-driven restart path for the foreground guardian. */
public class WatchdogReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!new GuardPrefs(context).hasPin()) return;
        // Keep statistics moving even if the system refuses to start the FGS
        // from the background; the guard service itself is attempted too.
        if (!GuardService.isRunning()) {
            UsageRepository.get(context).syncAsync(null);
        }
        GuardService.start(context);
    }
}
