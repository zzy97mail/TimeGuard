package com.timeguard.app;

import android.Manifest;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/** Parent control panel, protected by the parent PIN. */
public class MainActivity extends Activity {

    private static final int REQ_NOTIFICATIONS = 101;
    private static final int REQ_HOME_ROLE = 102;

    private GuardPrefs prefs;
    private final AuthSession session = new AuthSession();
    private boolean pinDialogShowing;
    private boolean homePromptShowing;
    private Handler handler;
    private TextView tvStatusLine;
    private TextView tvUsedBig;
    private TextView tvUsedLabel;
    private TextView tvRemain;
    private TextView tvBedtime;
    private TextView btnSettings;
    private TextView btnHealth;
    private TextView btnOpenDesktop;
    private TextView btnCancelOverride;
    private TextView tvCountdownInfo;
    private TextView btnStartCountdown;
    private TextView btnCancelCountdown;
    private ProgressBar progress;
    private LinearLayout setupContainer;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (prefs == null || isFinishing() || isDestroyed()) return;
            GuardPrefs.LockInfo info = prefs.computeLockInfo(Calendar.getInstance());
            if (info.locked) {
                goLock();
                return;
            }
            if (!prefs.hasPin()) {
                if (!pinDialogShowing) ensureAuth();
            } else if (!session.checkValid()) {
                if (!pinDialogShowing) ensureAuth();
            } else {
                refreshStatus();
            }
            if (handler != null) handler.postDelayed(this, 2000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new GuardPrefs(this);
        if (DeviceOwnerHelper.isDeviceOwner(this)) {
            DeviceOwnerHelper.applyStrongMode(this);
        }
        GuardService.start(this);

        setContentView(R.layout.activity_main);
        bindViews();
        handler = new Handler(Looper.getMainLooper());

        btnSettings.setOnClickListener(v -> {
            if (!session.isAuthed()) return;
            Intent intent = new Intent(this, SettingsActivity.class);
            intent.putExtra(SettingsActivity.EXTRA_ALREADY_AUTHED, true);
            startActivity(intent);
        });
        btnOpenDesktop.setOnClickListener(v -> {
            if (!session.isAuthed()) return;
            if (!LauncherUtil.openStockHome(this)) {
                toast("未找到系统桌面");
            }
        });
        btnHealth.setOnClickListener(v -> {
            if (!session.isAuthed()) return;
            Intent intent = new Intent(this, HealthActivity.class);
            intent.putExtra(HealthActivity.EXTRA_ALREADY_AUTHED, true);
            startActivity(intent);
        });
        btnCancelOverride.setOnClickListener(v -> confirmCancelOverride());
        btnStartCountdown.setOnClickListener(v -> {
            if (!session.isAuthed()) return;
            showCountdownPicker();
        });
        btnCancelCountdown.setOnClickListener(v -> confirmCancelCountdown());

        if (prefs.computeLockInfo(Calendar.getInstance()).locked) {
            goLock();
        }
    }

    private void bindViews() {
        tvStatusLine = findViewById(R.id.tvStatusLine);
        tvUsedBig = findViewById(R.id.tvUsedBig);
        tvUsedLabel = findViewById(R.id.tvUsedLabel);
        tvRemain = findViewById(R.id.tvRemain);
        tvBedtime = findViewById(R.id.tvBedtime);
        progress = findViewById(R.id.progress);
        setupContainer = findViewById(R.id.setupContainer);
        btnSettings = findViewById(R.id.btnSettings);
        btnHealth = findViewById(R.id.btnHealth);
        btnOpenDesktop = findViewById(R.id.btnOpenDesktop);
        btnCancelOverride = findViewById(R.id.btnCancelOverride);
        tvCountdownInfo = findViewById(R.id.tvCountdownInfo);
        btnStartCountdown = findViewById(R.id.btnStartCountdown);
        btnCancelCountdown = findViewById(R.id.btnCancelCountdown);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (prefs == null) return;
        if (prefs.computeLockInfo(Calendar.getInstance()).locked) {
            goLock();
            return;
        }
        session.onResumeCheck();
        if (handler != null) {
            handler.removeCallbacks(ticker);
            handler.post(ticker);
        }
        ensureAuth();
    }

    @Override
    protected void onPause() {
        session.onPause();
        if (handler != null) handler.removeCallbacks(ticker);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (handler != null) handler.removeCallbacks(ticker);
        super.onDestroy();
    }

    private void ensureAuth() {
        if (prefs == null || isFinishing() || isDestroyed()) return;
        if (!prefs.hasPin()) {
            if (pinDialogShowing) return;
            pinDialogShowing = true;
            PinDialogs.showSetPin(this, prefs, "设置家长密码",
                    "设置 6–10 位家长密码", () -> {
                        pinDialogShowing = false;
                        session.begin();
                        refreshAll();
                    });
            return;
        }
        if (prefs.computeLockInfo(Calendar.getInstance()).locked) {
            goLock();
            return;
        }
        if (!session.isAuthed()) {
            if (pinDialogShowing) return;
            pinDialogShowing = true;
            PinDialogs.showVerify(this, prefs, "请输入家长密码", () -> {
                pinDialogShowing = false;
                onPinVerified();
            }, () -> {
                pinDialogShowing = false;
                if (handler != null) handler.removeCallbacks(ticker);
                finish();
            });
            return;
        }
        refreshAll();
    }

    private void onPinVerified() {
        if (isFinishing() || isDestroyed()) return;
        if (prefs.getPinLength() < 6) {
            pinDialogShowing = true;
            PinDialogs.showSetPin(this, prefs, "升级家长密码",
                    "请设置 6–10 位新密码", () -> {
                        pinDialogShowing = false;
                        session.begin();
                        refreshAll();
                    });
        } else {
            session.begin();
            refreshAll();
        }
    }

    private void goLock() {
        if (isFinishing()) return;
        if (handler != null) handler.removeCallbacks(ticker);
        Intent intent = new Intent(this, LockActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
        finish();
    }

    private void refreshAll() {
        refreshStatus();
        refreshSetupRows();
        maybePromptDefaultHome();
    }

    private void refreshStatus() {
        GuardPrefs.LockInfo info = prefs.computeLockInfo(Calendar.getInstance());
        tvUsedBig.setText(GuardPrefs.fmtDuration(info.usedMs));
        if (info.limitMinutes > 0) {
            tvUsedLabel.setText("今日已用 / 限额 " + info.limitMinutes + " 分钟");
            int maxSeconds = info.limitMinutes * 60;
            progress.setMax(Math.max(1, maxSeconds));
            progress.setProgress((int) Math.min(maxSeconds, info.usedMs / 1000L));
        } else {
            tvUsedLabel.setText("未设置每日时长限制");
            progress.setMax(100);
            progress.setProgress(0);
        }
        String line;
        if (!info.hasPin) {
            line = "首次使用：请设置家长密码";
        } else if (!info.enabled) {
            line = "管控已暂停";
        } else if (info.countdownActive) {
            long remain = info.countdownEndMs - System.currentTimeMillis();
            line = "倒计时：还剩 " + GuardPrefs.fmtDuration(Math.max(0L, remain));
        } else if (info.override) {
            line = "家长已临时解锁至 " + GuardPrefs.fmtClock(info.overrideUntil);
        } else if (info.limitMinutes > 0) {
            line = "今日剩余 " + GuardPrefs.fmtDuration(
                    Math.max(0L, info.limitMinutes * 60_000L - info.usedMs));
        } else {
            line = "仅按睡眠时段管控";
        }
        tvStatusLine.setText(line);

        if (info.countdownActive) {
            tvRemain.setText("倒计时锁定中");
        } else if (info.override) {
            tvRemain.setText("家长已临时解锁");
        } else if (info.limitMinutes > 0) {
            tvRemain.setText("今日剩余 " + GuardPrefs.fmtDuration(
                    Math.max(0L, info.limitMinutes * 60_000L - info.usedMs)));
        } else {
            tvRemain.setText("不限亮屏时长");
        }

        if (prefs.isBedtimeEnabled()) {
            boolean active = prefs.isBedtimeActive(Calendar.getInstance());
            tvBedtime.setText("睡眠时段：" + fmtMinute(prefs.getBedtimeStart())
                    + " – " + fmtMinute(prefs.getBedtimeEnd())
                    + (active ? " · 正在生效" : ""));
        } else {
            tvBedtime.setText("睡眠时段：未开启");
        }

        btnCancelOverride.setVisibility(info.override ? View.VISIBLE : View.GONE);
        String countdownLine;
        if (info.countdownActive) {
            long remain = info.countdownEndMs - System.currentTimeMillis();
            countdownLine = "倒计时：还剩 "
                    + GuardPrefs.fmtDuration(Math.max(0L, remain))
                    + "（" + GuardPrefs.fmtDeadline(info.countdownEndMs, System.currentTimeMillis())
                    + " 自动锁定）";
        } else if (info.countdownLocked) {
            countdownLine = info.override
                    ? "倒计时已到点；当前为临时解锁，到期后会重新锁定"
                    : "倒计时已到点";
        } else {
            countdownLine = "未设置倒计时";
        }
        tvCountdownInfo.setText(countdownLine);
        btnStartCountdown.setText((info.countdownActive || info.countdownLocked)
                ? "重新设置倒计时" : "开始倒计时锁定");
        btnCancelCountdown.setVisibility(
                (info.countdownActive || info.countdownLocked) ? View.VISIBLE : View.GONE);
    }

    private void confirmCancelOverride() {
        if (!session.isAuthed()) return;
        new AlertDialog.Builder(this)
                .setTitle("取消临时解锁并立即锁定？")
                .setMessage("手机将立刻回到锁定状态，之后需要家长密码才能继续使用。")
                .setPositiveButton("立即锁定", (d, which) -> cancelOverrideAndLock())
                .setNegativeButton("取消", null)
                .show();
    }

    private void cancelOverrideAndLock() {
        prefs.setEnabled(true);
        prefs.clearCountdown();
        prefs.setOverrideUntil(0L);
        prefs.setManualLock(true);
        GuardService.start(this);
        GuardService.nudge();
        Intent intent = new Intent(this, LockActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
        finish();
    }

    private void showCountdownPicker() {
        final int[] presets = new int[]{15, 30, 60, 120};
        final String[] items = new String[]{
                "15 分钟", "30 分钟", "60 分钟", "120 分钟", "自定义分钟数…"
        };
        new AlertDialog.Builder(this)
                .setTitle("倒计时锁定")
                .setItems(items, (d, which) -> {
                    if (which < presets.length) {
                        startCountdown(presets[which]);
                    } else {
                        DurationDialogs.showMinutes(this, "自定义倒计时",
                                minutes -> startCountdown(minutes));
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void startCountdown(int minutes) {
        prefs.startCountdown(minutes);
        GuardService.start(this);
        GuardService.nudge();
        toast("倒计时已开始：" + minutes + " 分钟后锁定");
        refreshStatus();
    }

    private void confirmCancelCountdown() {
        if (!session.isAuthed()) return;
        new AlertDialog.Builder(this)
                .setTitle("取消倒计时并恢复规则？")
                .setMessage("取消后不再按这次倒计时锁定；手机会按每日时长、睡眠时段以及当前临时解锁状态继续执行，已经超时的话可能立即锁定。")
                .setPositiveButton("取消倒计时", (d, which) -> {
                    prefs.cancelCountdown();
                    GuardService.nudge();
                    refreshStatus();
                })
                .setNegativeButton("保留", null)
                .show();
    }

    private void refreshSetupRows() {
        setupContainer.removeAllViews();
        boolean owner = DeviceOwnerHelper.isDeviceOwner(this);

        if (Build.VERSION.SDK_INT >= 33) {
            boolean ok = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
            addSetupRow("通知权限", ok ? "已开启" : "未开启（建议在状态栏显示守护通知）",
                    ok, ok ? null : "去开启",
                    v -> requestPermissions(
                            new String[]{Manifest.permission.POST_NOTIFICATIONS},
                            REQ_NOTIFICATIONS));
        }

        boolean overlay = Settings.canDrawOverlays(this);
        addSetupRow("悬浮窗权限",
                owner ? "强力模式已接管（普通模式才必需）"
                        : (overlay ? "已开启（用于遮挡其他应用）" : "未开启（重要：用于遮挡其他应用）"),
                owner || overlay,
                owner ? null : (overlay ? "查看" : "去开启"),
                v -> openOverlaySettings());

        boolean accessibility = isAccessibilityEnabled();
        addSetupRow("无障碍服务",
                owner ? "强力模式已接管（普通模式才必需）"
                        : (accessibility ? "已开启（防止离开锁屏）" : "未开启（重要：防止离开锁屏）"),
                owner || accessibility,
                owner ? null : (accessibility ? "查看" : "去开启"),
                v -> openAccessibilitySettings());

        boolean battery = isIgnoringBattery();
        addSetupRow("电池优化白名单", battery ? "已开启" : "未开启（建议：防止后台被系统清理）",
                battery, battery ? "查看" : "去开启", v -> requestIgnoreBattery());

        boolean usageAccess = UsageAccess.has(this);
        addSetupRow("使用情况访问权限",
                usageAccess ? "已开启（屏幕健康可统计各应用）" : "未开启（屏幕健康需要）",
                usageAccess, usageAccess ? null : "去开启",
                v -> {
                    try {
                        startActivity(UsageAccess.settingsIntent());
                    } catch (Exception e) {
                        toast("无法打开使用情况访问设置");
                    }
                });

        boolean defaultHome = isDefaultHome();
        addSetupRow("默认桌面（普通模式推荐）",
                owner ? "已由强力模式接管"
                        : (defaultHome ? "已设为默认桌面"
                        : "未设置（按主页键时可能短暂露出系统桌面）"),
                owner || defaultHome,
                (owner || defaultHome) ? null : "去设置",
                v -> requestHomeRole());

        boolean admin = DeviceOwnerHelper.isAdminActive(this);
        addSetupRow("设备管理", owner ? "设备所有者已启用" : (admin ? "已激活" : "未激活（可选）"),
                admin || owner, (admin || owner) ? null : "去激活", v -> {
                    if (DeviceOwnerHelper.isDeviceOwner(this)) {
                        toast("当前已由设备所有者接管");
                        return;
                    }
                    try {
                        startActivity(DeviceOwnerHelper.adminActivationIntent(this));
                    } catch (Exception e) {
                        toast("无法打开设备管理页面");
                    }
                });

        addSetupRow("设备所有者强力模式",
                owner ? "已启用：主页、最近任务、状态栏、卸载均受限" : "未启用（推荐，才能真正做到彻底锁定）",
                owner, owner ? "已启用" : "查看", v -> {
                    if (!session.isAuthed()) return;
                    Intent intent = new Intent(this, SettingsActivity.class);
                    intent.putExtra(SettingsActivity.EXTRA_ALREADY_AUTHED, true);
                    startActivity(intent);
                });
    }

    private void addSetupRow(String title, String status, boolean ok, String action,
                             View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(12);
        row.setLayoutParams(rowLp);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(14);
        titleView.setTextColor(0xFF12211D);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);

        TextView statusView = new TextView(this);
        statusView.setText(status);
        statusView.setTextSize(12);
        statusView.setTextColor(ok ? 0xFF2E7D6B : 0xFFB45309);
        statusView.setPadding(0, dp(2), 0, 0);

        left.addView(titleView);
        left.addView(statusView);
        row.addView(left);

        if (action != null && click != null) {
            TextView button = new TextView(this);
            button.setText(action);
            button.setTextSize(12);
            button.setTypeface(Typeface.DEFAULT_BOLD);
            button.setGravity(Gravity.CENTER);
            button.setPadding(dp(10), dp(7), dp(10), dp(7));
            button.setBackgroundResource(ok ? R.drawable.bg_btn_secondary : R.drawable.bg_btn_primary);
            button.setTextColor(ok ? 0xFF1F5E50 : 0xFFFFFFFF);
            button.setClickable(true);
            button.setFocusable(true);
            button.setOnClickListener(click);
            row.addView(button);
        }
        setupContainer.addView(row);
    }

    private boolean isDefaultHome() {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = getPackageManager()
                    .resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null
                    && getPackageName().equals(ri.activityInfo.packageName)) {
                return true;
            }
            if (Build.VERSION.SDK_INT >= 29) {
                RoleManager rm = (RoleManager) getSystemService(Context.ROLE_SERVICE);
                return rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)
                        && rm.isRoleHeld(RoleManager.ROLE_HOME);
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private void requestHomeRole() {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                RoleManager rm = (RoleManager) getSystemService(Context.ROLE_SERVICE);
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
                    startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME),
                            REQ_HOME_ROLE);
                    return;
                }
            } catch (Exception ignored) {
            }
        }
        try {
            startActivity(new Intent(Settings.ACTION_HOME_SETTINGS));
        } catch (Exception e) {
            toast("请到 设置 → 应用 → 默认应用 → 主屏幕，选择“时间卫士”");
        }
    }

    private void maybePromptDefaultHome() {
        if (homePromptShowing || pinDialogShowing || isFinishing() || isDestroyed()) return;
        if (prefs == null || !session.isAuthed() || !prefs.hasPin()) return;
        if (DeviceOwnerHelper.isDeviceOwner(this) || isDefaultHome()) return;
        if (prefs.isHomePromptShown()) return;

        homePromptShowing = true;
        new AlertDialog.Builder(this)
                .setTitle("建议设为默认桌面")
                .setMessage("普通模式下，从底部回到桌面时，系统可能短暂露出原桌面。把“时间卫士”设为默认桌面后：锁定时会直接回到锁屏；未锁定时会自动跳回原桌面，正常使用不受影响。\n\n要彻底禁止下拉通知栏和切换桌面，请开启设备所有者强力模式。")
                .setPositiveButton("去设置", (d, which) -> {
                    prefs.setHomePromptShown(true);
                    homePromptShowing = false;
                    requestHomeRole();
                })
                .setNegativeButton("以后再说", (d, which) -> {
                    prefs.setHomePromptShown(true);
                    homePromptShowing = false;
                })
                .setOnCancelListener(d -> {
                    prefs.setHomePromptShown(true);
                    homePromptShowing = false;
                })
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_HOME_ROLE) {
            if (session.isAuthed()) refreshAll();
            if (!isDefaultHome()) {
                toast("如未生效，请到 系统设置 → 默认应用 → 主屏幕 选择“时间卫士”");
            }
        }
    }

    private void openOverlaySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            } catch (Exception ignored) {
                toast("无法打开悬浮窗设置");
            }
        }
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Exception e) {
            toast("无法打开无障碍设置");
        }
    }

    private void requestIgnoreBattery() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
                toast("无法打开电池优化设置");
            }
        }
    }

    private boolean isAccessibilityEnabled() {
        try {
            String enabled = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled != null) {
                for (String part : enabled.split(":")) {
                    ComponentName cn = ComponentName.unflattenFromString(part);
                    if (cn != null
                            && getPackageName().equals(cn.getPackageName())
                            && cn.getClassName().endsWith("GuardAccessibilityService")) {
                        return true;
                    }
                }
            }
            AccessibilityManager am = (AccessibilityManager) getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am == null) return false;
            List<AccessibilityServiceInfo> list = am.getEnabledAccessibilityServiceList(
                    AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            if (list == null) return false;
            for (AccessibilityServiceInfo info : list) {
                String id = info.getId();
                if (id != null && id.startsWith(getPackageName() + "/")) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private boolean isIgnoringBattery() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIFICATIONS && session.isAuthed()) {
            refreshSetupRows();
        }
    }

    private static String fmtMinute(int minuteOfDay) {
        return String.format(Locale.US, "%02d:%02d",
                minuteOfDay / 60, minuteOfDay % 60);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
