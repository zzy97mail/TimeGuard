package com.timeguard.app;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

/** Keeps the emergency dialer reachable even while locked. */
public class Emergency {

    public static long graceMs(Context context) {
        // With device owner, lock-task mode still prevents escaping from the
        // dialer, so a longer grace only protects a long emergency call.
        return DeviceOwnerHelper.isDeviceOwner(context) ? 60 * 60_000L : 2 * 60_000L;
    }

    public static boolean dial(Context context) {
        Intent intent = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:110"));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
            GuardState.dialerGraceUntil = System.currentTimeMillis() + graceMs(context);
            return true;
        } catch (Exception e) {
            Toast.makeText(context, "未找到电话应用，请长按电源键使用紧急呼叫",
                    Toast.LENGTH_LONG).show();
            return false;
        }
    }
}
