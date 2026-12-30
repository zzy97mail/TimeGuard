package com.timeguard.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import java.util.Calendar;

/**
 * Registered as a HOME activity. In device-owner strong mode this becomes the
 * persistent home screen:
 *  - when locked it forwards straight to LockActivity (which enters lock task),
 *  - otherwise it forwards to the phone's real launcher.
 * It draws nothing itself.
 */
public class HomeActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        GuardPrefs prefs = new GuardPrefs(this);

        if (DeviceOwnerHelper.isDeviceOwner(this)) {
            DeviceOwnerHelper.applyStrongMode(this);
        }
        GuardService.start(this);

        if (!prefs.hasPin()) {
            startActivity(new Intent(this, MainActivity.class));
            finish();
            return;
        }

        GuardPrefs.LockInfo info = prefs.computeLockInfo(Calendar.getInstance());
        if (info.locked) {
            Intent intent = new Intent(this, LockActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } else if (!LauncherUtil.openStockHome(this)) {
            startActivity(new Intent(this, MainActivity.class));
        }
        finish();
    }
}
