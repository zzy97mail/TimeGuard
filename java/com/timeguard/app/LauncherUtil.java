package com.timeguard.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.util.List;

/** Finds the phone's real home screen, excluding ourselves. */
public class LauncherUtil {

    public static ComponentName findStockHome(Context context) {
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        PackageManager pm = context.getPackageManager();
        List<ResolveInfo> apps = pm.queryIntentActivities(home, PackageManager.MATCH_DEFAULT_ONLY);
        if (apps == null) return null;
        for (ResolveInfo ri : apps) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (!context.getPackageName().equals(pkg)) {
                return new ComponentName(pkg, ri.activityInfo.name);
            }
        }
        return null;
    }

    public static boolean openStockHome(Context context) {
        ComponentName target = findStockHome(context);
        if (target == null) return false;
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_HOME);
        intent.setComponent(target);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            context.startActivity(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
