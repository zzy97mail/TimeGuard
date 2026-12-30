package com.timeguard.app;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;

/**
 * Watchdog. It tracks the foreground package and nudges the guard service on
 * every window change, so that Home, Recents, Settings or another app is
 * covered by the lock screen almost immediately.
 */
public class GuardAccessibilityService extends AccessibilityService {

    public static volatile boolean connected = false;
    private long lastNudge;
    private long lastCollapse;
    private long lastStartAttempt;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        connected = true;
        GuardService.start(this);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        CharSequence pkgSeq = event.getPackageName();
        String pkg = null;
        if (pkgSeq != null && pkgSeq.length() > 0) {
            pkg = pkgSeq.toString();
            GuardState.currentPackage = pkg;
        }
        // In normal mode Android does not let apps block the notification
        // shade or Recents. React to any SystemUI/Settings window change while
        // locked by sending BACK (collapses shade/Recents, backs out of
        // Settings), then let the guard service re-cover the screen.
        if (GuardState.locked && !GuardState.phoneUiActive && pkg != null
                && (pkg.contains("systemui") || pkg.contains("settings"))) {
            long now = SystemClock.uptimeMillis();
            if (now - lastCollapse > 350L) {
                lastCollapse = now;
                performGlobalAction(GLOBAL_ACTION_BACK);
            }
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastNudge > 120L) {
            lastNudge = now;
            if (!GuardService.nudge() && now - lastStartAttempt > 5_000L) {
                lastStartAttempt = now;
                GuardService.start(this);
            }
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        connected = false;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        connected = false;
        super.onDestroy();
    }
}
