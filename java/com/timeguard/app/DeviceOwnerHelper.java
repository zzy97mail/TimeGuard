package com.timeguard.app;

import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.UserManager;

import java.util.ArrayList;

/** Device-owner ("strong mode") plumbing. */
public class DeviceOwnerHelper {

    private static final String[] INCALL_PACKAGES = new String[]{
            "com.android.incallui",
            "com.samsung.android.incallui",
            "com.google.android.incallui"
    };

    public static ComponentName adminComponent(Context context) {
        return new ComponentName(context.getPackageName(), AdminReceiver.class.getName());
    }

    public static DevicePolicyManager dpm(Context context) {
        return (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
    }

    public static boolean isDeviceOwner(Context context) {
        DevicePolicyManager d = dpm(context);
        return d != null && d.isDeviceOwnerApp(context.getPackageName());
    }

    public static boolean isAdminActive(Context context) {
        DevicePolicyManager d = dpm(context);
        return d != null && d.isAdminActive(adminComponent(context));
    }

    /**
     * Makes our transparent HomeActivity the persistent home screen, allows
     * lock-task mode for us + the dialer, disables safe boot, and configures
     * lock-task features to hide home/recents/notifications/global actions.
     * Safe to call repeatedly.
     */
    public static boolean applyStrongMode(Context context) {
        DevicePolicyManager d = dpm(context);
        if (d == null || !d.isDeviceOwnerApp(context.getPackageName())) return false;
        // Do not take over the home screen before the parent has set a PIN.
        if (!new GuardPrefs(context).hasPin()) return false;
        ComponentName admin = adminComponent(context);
        String pkg = context.getPackageName();
        boolean ok = false;
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_MAIN);
            filter.addCategory(Intent.CATEGORY_HOME);
            filter.addCategory(Intent.CATEGORY_DEFAULT);
            d.addPersistentPreferredActivity(admin, filter,
                    new ComponentName(pkg, HomeActivity.class.getName()));

            ArrayList<String> packages = new ArrayList<>();
            packages.add(pkg);
            String dialer = resolveDialerPackage(context);
            if (dialer != null && !dialer.equals(pkg)) packages.add(dialer);
            for (String incall : INCALL_PACKAGES) {
                if (!packages.contains(incall) && isPackageInstalled(context, incall)) {
                    packages.add(incall);
                }
            }
            d.setLockTaskPackages(admin, packages.toArray(new String[0]));
            if (Build.VERSION.SDK_INT >= 28) {
                d.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE);
            }
            try {
                d.addUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT);
            } catch (Exception ignored) {
            }
            try {
                d.addUserRestriction(admin, UserManager.DISALLOW_APPS_CONTROL);
            } catch (Exception ignored) {
            }
            try {
                d.addUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES);
            } catch (Exception ignored) {
            }
            try {
                d.addUserRestriction(admin, UserManager.DISALLOW_ADD_USER);
            } catch (Exception ignored) {
            }
            try {
                d.addUserRestriction(admin, UserManager.DISALLOW_FACTORY_RESET);
            } catch (Exception ignored) {
            }
            if (Build.VERSION.SDK_INT >= 28) {
                try {
                    d.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_DATE_TIME);
                } catch (Exception ignored) {
                }
                try {
                    d.addUserRestriction(admin, UserManager.DISALLOW_USER_SWITCH);
                } catch (Exception ignored) {
                }
            }
            GuardState.dialerPackage = dialer;
            ok = true;
        } catch (Exception ignored) {
        }
        return ok;
    }

    public static void setStatusBarDisabled(Context context, boolean disabled) {
        DevicePolicyManager d = dpm(context);
        if (d == null) return;
        if (!d.isDeviceOwnerApp(context.getPackageName())) return;
        try {
            d.setStatusBarDisabled(adminComponent(context), disabled);
        } catch (Exception ignored) {
        }
    }

    /** Removes every policy we applied and releases device-owner status. */
    public static boolean clearStrongMode(Context context) {
        DevicePolicyManager d = dpm(context);
        if (d == null || !d.isDeviceOwnerApp(context.getPackageName())) return false;
        ComponentName admin = adminComponent(context);
        String pkg = context.getPackageName();
        try {
            d.setStatusBarDisabled(admin, false);
        } catch (Exception ignored) {
        }
        try {
            d.clearPackagePersistentPreferredActivities(admin, pkg);
        } catch (Exception ignored) {
        }
        try {
            d.clearUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT);
        } catch (Exception ignored) {
        }
        try {
            d.clearUserRestriction(admin, UserManager.DISALLOW_APPS_CONTROL);
        } catch (Exception ignored) {
        }
        try {
            d.clearUserRestriction(admin, UserManager.DISALLOW_DEBUGGING_FEATURES);
        } catch (Exception ignored) {
        }
        try {
            d.clearUserRestriction(admin, UserManager.DISALLOW_ADD_USER);
        } catch (Exception ignored) {
        }
        try {
            d.clearUserRestriction(admin, UserManager.DISALLOW_FACTORY_RESET);
        } catch (Exception ignored) {
        }
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                d.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_DATE_TIME);
            } catch (Exception ignored) {
            }
            try {
                d.clearUserRestriction(admin, UserManager.DISALLOW_USER_SWITCH);
            } catch (Exception ignored) {
            }
        }
        try {
            d.clearDeviceOwnerApp(pkg);
        } catch (Exception e) {
            applyStrongMode(context);
            return false;
        }
        GuardState.dialerPackage = null;
        if (d.isDeviceOwnerApp(pkg)) {
            applyStrongMode(context);
            return false;
        }
        return true;
    }

    public static String resolveDialerPackage(Context context) {
        try {
            Intent intent = new Intent(Intent.ACTION_DIAL);
            ResolveInfo info = context.getPackageManager()
                    .resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
            if (info != null && info.activityInfo != null) {
                return info.activityInfo.packageName;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static boolean isPackageInstalled(Context context, String pkg) {
        try {
            context.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static Intent adminActivationIntent(Context context) {
        Intent intent = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
        intent.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent(context));
        intent.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "用于保护手机管控设置，避免被孩子随意关闭。此步骤可选。");
        return intent;
    }
}
