package com.timeguard.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (DeviceOwnerHelper.isDeviceOwner(context)) {
            DeviceOwnerHelper.applyStrongMode(context);
        }
        GuardService.start(context);
    }
}
