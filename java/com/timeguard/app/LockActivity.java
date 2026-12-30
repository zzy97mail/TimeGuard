package com.timeguard.app;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Calendar;

/** The full-screen lock screen. */
public class LockActivity extends Activity {

    public static final String EXTRA_REASON = "reason";
    public static final String EXTRA_OPEN_PIN = "open_pin";
    public static final String EXTRA_FORCE_RELOCK = "force_relock";

    private GuardPrefs prefs;
    private Handler handler;
    private TextView tvReason;
    private TextView tvUsed;
    private TextView tvNext;
    private TextView tvLockMode;
    private boolean openPinOnResume;
    private boolean pinDialogShowing;
    private boolean finishing;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refresh();
            if (!finishing && handler != null) {
                handler.postDelayed(this, 1000L);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new GuardPrefs(this);
        if (getIntent().getBooleanExtra(EXTRA_FORCE_RELOCK, false)) {
            getIntent().removeExtra(EXTRA_FORCE_RELOCK);
            applyForceRelock();
        }
        openPinOnResume = getIntent().getBooleanExtra(EXTRA_OPEN_PIN, false);
        getIntent().removeExtra(EXTRA_OPEN_PIN);

        Window window = getWindow();
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        hideSystemBars();

        if (!prefs.hasPin()) {
            finish();
            return;
        }

        setContentView(R.layout.activity_lock);
        tvReason = findViewById(R.id.tvLockReason);
        tvUsed = findViewById(R.id.tvLockUsed);
        tvNext = findViewById(R.id.tvLockNext);
        tvLockMode = findViewById(R.id.tvLockMode);
        findViewById(R.id.btnUnlock).setOnClickListener(v -> promptPin());
        findViewById(R.id.btnEmergency).setOnClickListener(v -> Emergency.dial(this));

        handler = new Handler(Looper.getMainLooper());
        refresh();
    }

    private void hideSystemBars() {
        try {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (prefs == null || !prefs.hasPin()) {
            finish();
            return;
        }
        GuardState.lockActivityVisible = true;
        GuardState.overlaySuppressUntil = 0L;
        if (DeviceOwnerHelper.isDeviceOwner(this)) {
            DeviceOwnerHelper.applyStrongMode(this);
            startLockTaskIfNeeded();
        }
        refresh();
        if (handler != null) {
            handler.removeCallbacks(ticker);
            handler.post(ticker);
        }
        if (openPinOnResume) {
            openPinOnResume = false;
            promptPin();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.getBooleanExtra(EXTRA_FORCE_RELOCK, false)) {
            intent.removeExtra(EXTRA_FORCE_RELOCK);
            applyForceRelock();
            refresh();
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_PIN, false)) {
            intent.removeExtra(EXTRA_OPEN_PIN);
            openPinOnResume = true;
            if (!pinDialogShowing && !finishing) promptPin();
        }
    }

    private void applyForceRelock() {
        prefs.setEnabled(true);
        prefs.clearCountdown();
        prefs.setOverrideUntil(0L);
        prefs.setManualLock(true);
        GuardService.start(this);
        GuardService.nudge();
    }

    @Override
    protected void onPause() {
        GuardState.lockActivityVisible = false;
        if (handler != null) handler.removeCallbacks(ticker);
        super.onPause();
        // Swiping Home/Recents gives the system a moment before its next
        // window callback. Immediately re-cover the screen from here so the
        // underlying launcher/app is not left usable.
        if (!finishing) {
            GuardService.nudge();
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        // Called before onPause for Home/Recents gestures. Drop the
        // "visible" flag and let the guard add its blocking overlay right
        // away, without waiting for the next 1-second tick.
        if (!finishing) {
            GuardState.lockActivityVisible = false;
            GuardService.nudge();
        }
    }

    @Override
    protected void onDestroy() {
        if (handler != null) handler.removeCallbacks(ticker);
        GuardState.lockActivityVisible = false;
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        // Deliberately ignore the back gesture while locked.
    }

    private void startLockTaskIfNeeded() {
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null
                    && am.getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_NONE) {
                startLockTask();
            }
        } catch (Exception ignored) {
        }
    }

    private void refresh() {
        if (finishing || prefs == null) return;
        GuardPrefs.LockInfo info = prefs.computeLockInfo(Calendar.getInstance());
        if (!info.locked) {
            finishAfterUnlock();
            return;
        }
        long now = System.currentTimeMillis();
        tvReason.setText(GuardUi.reasonText(info.reason));
        tvUsed.setText(GuardUi.usedText(info));
        tvNext.setText(GuardUi.nextText(info, now));
        if (tvLockMode != null) {
            if (DeviceOwnerHelper.isDeviceOwner(this)) {
                tvLockMode.setText(isLockTaskActive()
                        ? "时间卫士 · 强力模式已启用"
                        : "时间卫士 · 设备所有者，锁任务未生效");
            } else {
                tvLockMode.setText("时间卫士 · 普通模式");
            }
        }
    }

    private boolean isLockTaskActive() {
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            return am != null
                    && am.getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_LOCKED;
        } catch (Exception e) {
            return false;
        }
    }

    private void promptPin() {
        if (pinDialogShowing || finishing) return;
        pinDialogShowing = true;
        PinDialogs.showVerify(this, prefs, "请输入家长密码", () -> {
            pinDialogShowing = false;
            handlePinVerified();
        }, () -> pinDialogShowing = false);
    }

    /**
     * v1.0 shipped with a 4-digit PIN. The first successful verification
     * after updating forces an upgrade to 6–10 digits before unlocking.
     */
    private void handlePinVerified() {
        if (finishing) return;
        if (prefs.getPinLength() < 6) {
            pinDialogShowing = true;
            PinDialogs.showSetPin(this, prefs, "升级家长密码",
                    "请设置 6–10 位新密码", () -> {
                        pinDialogShowing = false;
                        showUnlockOptions();
                    });
        } else {
            showUnlockOptions();
        }
    }

    private void showUnlockOptions() {
        final boolean canRelease = prefs.canReleaseNonRuleLock(Calendar.getInstance());
        final ArrayList<String> options = new ArrayList<>();
        final int releaseIndex = canRelease ? options.size() : -1;
        if (canRelease) options.add("解除本次锁定");
        final int tempIndex = options.size();
        options.add("临时使用 15 分钟");
        final int countdownIndex = options.size();
        options.add("倒计时使用（自定义）…");
        final int todayIndex = options.size();
        options.add("今天不再锁定");
        options.add("取消");
        new AlertDialog.Builder(this)
                .setTitle("提前解锁")
                .setItems(options.toArray(new String[0]), (dialog, which) -> {
                    if (which == releaseIndex) {
                        if (!prefs.canReleaseNonRuleLock(Calendar.getInstance())) {
                            Toast.makeText(this,
                                    "现在已到每日限额或睡眠时段，不能解除本次锁定",
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        prefs.releaseNonRuleLock();
                        GuardService.nudge();
                        finishAfterUnlock();
                        return;
                    } else if (which == tempIndex) {
                        prefs.setOverrideUntil(System.currentTimeMillis() + 15 * 60_000L);
                    } else if (which == countdownIndex) {
                        DurationDialogs.showMinutes(this, "倒计时使用", minutes -> {
                            prefs.startCountdown(minutes);
                            GuardService.nudge();
                            finishAfterUnlock();
                        });
                        return;
                    } else if (which == todayIndex) {
                        prefs.clearCountdown();
                        prefs.setOverrideUntil(
                                prefs.overrideUntilForToday(Calendar.getInstance()));
                        prefs.setManualLock(false);
                    } else {
                        return;
                    }
                    GuardService.nudge();
                    finishAfterUnlock();
                })
                .setCancelable(true)
                .show();
    }

    private void finishAfterUnlock() {
        if (finishing) return;
        finishing = true;
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (DeviceOwnerHelper.isDeviceOwner(this)
                    && am != null
                    && am.getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_LOCKED) {
                stopLockTask();
            }
        } catch (Exception ignored) {
        }
        DeviceOwnerHelper.setStatusBarDisabled(this, false);
        GuardState.lockActivityVisible = false;
        GuardService.nudge();
        finish();
    }
}
