package com.timeguard.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Calendar;
import java.util.Locale;

/** Parent settings: limits, bedtime, PIN, manual lock and strong mode. */
public class SettingsActivity extends Activity {

    public static final String EXTRA_ALREADY_AUTHED = "already_authed";

    private GuardPrefs prefs;
    private final AuthSession session = new AuthSession();
    private boolean pinDialogShowing;
    private boolean loading;
    private Handler handler;

    private EditText etLimit;
    private Switch swBedtime;
    private Switch swEnabled;
    private TextView tvBedStart;
    private TextView tvBedEnd;
    private TextView tvEnabledHint;
    private TextView tvOwnerStatus;
    private TextView tvOwnerHelp;
    private TextView tvOwnerCommand;
    private TextView btnCopyCommand;
    private TextView btnApplyStrong;
    private TextView btnClearOwner;
    private TextView btnLockNow;
    private TextView btnChangePin;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (prefs == null || isFinishing() || isDestroyed()) return;
            if (prefs.computeLockInfo(Calendar.getInstance()).locked) {
                gotoLock();
                return;
            }
            if (!session.checkValid()) {
                if (!pinDialogShowing) showVerifyDialog();
            } else {
                refreshOwnerUi();
            }
            if (handler != null) handler.postDelayed(this, 2000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new GuardPrefs(this);
        if (!prefs.hasPin()) {
            finish();
            return;
        }
        setContentView(R.layout.activity_settings);
        bindViews();
        handler = new Handler(Looper.getMainLooper());
        boolean already = getIntent().getBooleanExtra(EXTRA_ALREADY_AUTHED, false);
        getIntent().removeExtra(EXTRA_ALREADY_AUTHED);
        if (already) session.begin();
        setupListeners();
    }

    private void bindViews() {
        etLimit = findViewById(R.id.etLimit);
        swBedtime = findViewById(R.id.swBedtime);
        swEnabled = findViewById(R.id.swEnabled);
        tvBedStart = findViewById(R.id.tvBedStart);
        tvBedEnd = findViewById(R.id.tvBedEnd);
        tvEnabledHint = findViewById(R.id.tvEnabledHint);
        tvOwnerStatus = findViewById(R.id.tvOwnerStatus);
        tvOwnerHelp = findViewById(R.id.tvOwnerHelp);
        tvOwnerCommand = findViewById(R.id.tvOwnerCommand);
        btnCopyCommand = findViewById(R.id.btnCopyCommand);
        btnApplyStrong = findViewById(R.id.btnApplyStrong);
        btnClearOwner = findViewById(R.id.btnClearOwner);
        btnLockNow = findViewById(R.id.btnLockNow);
        btnChangePin = findViewById(R.id.btnChangePin);
    }

    private void setupListeners() {
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnSaveLimit).setOnClickListener(v -> saveLimitFromField());
        findViewById(R.id.btnPreset30).setOnClickListener(v -> applyPreset(30));
        findViewById(R.id.btnPreset60).setOnClickListener(v -> applyPreset(60));
        findViewById(R.id.btnPreset90).setOnClickListener(v -> applyPreset(90));
        findViewById(R.id.btnPreset120).setOnClickListener(v -> applyPreset(120));

        swBedtime.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (loading) return;
            prefs.setBedtimeEnabled(isChecked);
            refreshTimes();
        });
        swEnabled.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (loading) return;
            if (isChecked) {
                prefs.setEnabled(true);
                refreshEnabledHint();
            } else {
                confirmPauseGuard();
            }
        });

        tvBedStart.setOnClickListener(v -> {
            int current = prefs.getBedtimeStart();
            new TimePickerDialog(this,
                    (view, hourOfDay, minute) -> {
                        prefs.setBedtimeStart(hourOfDay * 60 + minute);
                        refreshTimes();
                    },
                    current / 60, current % 60, true).show();
        });
        tvBedEnd.setOnClickListener(v -> {
            int current = prefs.getBedtimeEnd();
            new TimePickerDialog(this,
                    (view, hourOfDay, minute) -> {
                        prefs.setBedtimeEnd(hourOfDay * 60 + minute);
                        refreshTimes();
                    },
                    current / 60, current % 60, true).show();
        });

        btnChangePin.setOnClickListener(v -> PinDialogs.showSetPin(this, prefs,
                "修改家长密码", "输入新的 6–10 位密码",
                () -> toast("家长密码已修改")));

        btnLockNow.setOnClickListener(v -> confirmLockNow());
        findViewById(R.id.btnResetUsage).setOnClickListener(v -> {
            prefs.resetTodayUsage();
            toast("今日已用时间已清零");
        });
        btnCopyCommand.setOnClickListener(v -> copyCommand());
        btnApplyStrong.setOnClickListener(v -> {
            if (!DeviceOwnerHelper.isDeviceOwner(this)) {
                refreshOwnerUi();
                return;
            }
            DeviceOwnerHelper.applyStrongMode(this);
            refreshOwnerUi();
            toast("强力模式已应用");
        });
        btnClearOwner.setOnClickListener(v -> confirmClearOwner());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (prefs == null || !prefs.hasPin()) {
            finish();
            return;
        }
        if (prefs.computeLockInfo(Calendar.getInstance()).locked) {
            gotoLock();
            return;
        }
        session.onResumeCheck();
        if (handler != null) {
            handler.removeCallbacks(ticker);
            handler.post(ticker);
        }
        if (session.isAuthed() && prefs.getPinLength() < 6) {
            if (!pinDialogShowing) {
                pinDialogShowing = true;
                PinDialogs.showSetPin(this, prefs, "升级家长密码",
                        "请设置 6–10 位新密码", () -> {
                            pinDialogShowing = false;
                            session.begin();
                            refreshUi();
                        });
            }
            return;
        }
        if (!session.isAuthed()) {
            if (!pinDialogShowing) showVerifyDialog();
        } else {
            refreshUi();
        }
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

    private void showVerifyDialog() {
        if (pinDialogShowing || isFinishing() || isDestroyed()) return;
        pinDialogShowing = true;
        PinDialogs.showVerify(this, prefs, "请输入家长密码", () -> {
            pinDialogShowing = false;
            onPinVerified();
        }, () -> {
            pinDialogShowing = false;
            if (handler != null) handler.removeCallbacks(ticker);
            finish();
        });
    }

    private void onPinVerified() {
        if (isFinishing() || isDestroyed()) return;
        if (prefs.getPinLength() < 6) {
            pinDialogShowing = true;
            PinDialogs.showSetPin(this, prefs, "升级家长密码",
                    "请设置 6–10 位新密码", () -> {
                        pinDialogShowing = false;
                        session.begin();
                        refreshUi();
                    });
        } else {
            session.begin();
            refreshUi();
        }
    }

    private void gotoLock() {
        if (isFinishing()) return;
        if (handler != null) handler.removeCallbacks(ticker);
        Intent intent = new Intent(this, LockActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
        finish();
    }

    private void refreshUi() {
        loadValues();
        refreshOwnerUi();
    }

    private void loadValues() {
        etLimit.setText(String.valueOf(prefs.getLimitMinutes()));
        loading = true;
        swBedtime.setChecked(prefs.isBedtimeEnabled());
        swEnabled.setChecked(prefs.isEnabled());
        loading = false;
        refreshTimes();
        refreshEnabledHint();
    }

    private void refreshTimes() {
        tvBedStart.setText("开始 " + fmtMinute(prefs.getBedtimeStart()));
        tvBedEnd.setText("结束 " + fmtMinute(prefs.getBedtimeEnd()));
    }

    private void refreshEnabledHint() {
        tvEnabledHint.setText(prefs.isEnabled()
                ? "到点会自动锁定手机"
                : "已暂停，手机会保持解锁，直到你重新开启。");
    }

    private void saveLimitFromField() {
        String raw = etLimit.getText().toString().trim();
        if (raw.isEmpty()) {
            toast("请输入 0–1440 之间的整数");
            return;
        }
        int minutes;
        try {
            minutes = Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            toast("请输入 0–1440 之间的整数");
            return;
        }
        if (minutes < 0 || minutes > 1440) {
            toast("请输入 0–1440 之间的整数");
            return;
        }
        prefs.setLimitMinutes(minutes);
        etLimit.setText(String.valueOf(minutes));
        toast("已保存");
    }

    private void applyPreset(int minutes) {
        etLimit.setText(String.valueOf(minutes));
        saveLimitFromField();
    }

    private void confirmPauseGuard() {
        new AlertDialog.Builder(this)
                .setTitle("暂停管控？")
                .setMessage("暂停后，手机不会再被锁定，直到你重新开启。")
                .setPositiveButton("暂停", (d, which) -> {
                    prefs.setEnabled(false);
                    loading = true;
                    swEnabled.setChecked(false);
                    loading = false;
                    refreshEnabledHint();
                })
                .setNegativeButton("取消", (d, which) -> {
                    loading = true;
                    swEnabled.setChecked(true);
                    loading = false;
                })
                .setOnCancelListener(d -> {
                    loading = true;
                    swEnabled.setChecked(true);
                    loading = false;
                })
                .show();
    }

    private void confirmLockNow() {
        new AlertDialog.Builder(this)
                .setTitle("立即锁定手机？")
                .setMessage("锁定后需要输入家长密码才能继续使用。")
                .setPositiveButton("锁定", (d, which) -> {
                    prefs.setEnabled(true);
                    prefs.clearCountdown();
                    prefs.setManualLock(true);
                    prefs.setOverrideUntil(0L);
                    GuardService.start(this);
                    Intent intent = new Intent(this, LockActivity.class);
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    startActivity(intent);
                    finish();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private String adbCommand() {
        return "adb shell dpm set-device-owner " + getPackageName() + "/.AdminReceiver";
    }

    private void copyCommand() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            toast("无法访问剪贴板");
            return;
        }
        cm.setPrimaryClip(ClipData.newPlainText("时间卫士 ADB 命令", adbCommand()));
        toast("ADB 命令已复制");
    }

    private void refreshOwnerUi() {
        boolean owner = DeviceOwnerHelper.isDeviceOwner(this);
        if (owner) {
            tvOwnerStatus.setText("已启用：手机由系统级策略管控（主页、最近任务、状态栏、卸载均受限）");
            tvOwnerHelp.setText("强力模式已生效。到点锁定后，孩子无法用主页键、最近任务、状态栏或安全模式绕过；本应用无法被卸载，强制停止、清除数据、手动修改系统日期/时间、添加/切换用户、USB 调试以及从设置里恢复出厂也会被系统禁止。\n\n家长仍可输入密码提前解锁；需要退出强力模式时，请使用下方“解除强力模式”。");
            tvOwnerCommand.setVisibility(View.GONE);
            btnCopyCommand.setVisibility(View.GONE);
            btnApplyStrong.setVisibility(View.VISIBLE);
            btnClearOwner.setVisibility(View.VISIBLE);
        } else {
            tvOwnerStatus.setText("未启用（推荐开启，才能做到“彻底锁定”）");
            tvOwnerHelp.setText("需要一台电脑和 USB 数据线：\n1. 先在本应用设置好家长密码和规则（必须）。\n2. 手机打开“开发者选项”和“USB 调试”，连接电脑。\n3. 在电脑终端运行下方命令。\n4. 命令成功后回到本页，点击“应用强力模式”。\n\n注意：运行命令前，手机里不能登录任何系统账号（设置 → 账号），否则会失败。必要时先移除账号，或恢复出厂设置后不登录账号直接设置。\n\n强力模式会隐藏状态栏和通知，禁用主页键、最近任务，并禁止强制停止、清除数据、卸载应用、手动修改日期/时间、添加/切换用户、USB 调试和从设置里恢复出厂；家长密码仍可解锁，也可以在本页解除。\n\n普通模式已可以到点锁定，但孩子可能通过设置或返回方式绕过，无法保证“彻底”。");
            tvOwnerCommand.setText(adbCommand());
            tvOwnerCommand.setVisibility(View.VISIBLE);
            btnCopyCommand.setVisibility(View.VISIBLE);
            btnApplyStrong.setVisibility(View.GONE);
            btnClearOwner.setVisibility(View.GONE);
        }
    }

    private void confirmClearOwner() {
        new AlertDialog.Builder(this)
                .setTitle("解除强力模式？")
                .setMessage("解除后，手机恢复为普通桌面；本应用可以被卸载，孩子也可能绕过管控。确定要解除吗？")
                .setPositiveButton("解除", (d, which) -> {
                    boolean ok = DeviceOwnerHelper.clearStrongMode(this);
                    GuardService.nudge();
                    refreshOwnerUi();
                    if (ok) {
                        toast("已解除强力模式");
                    } else {
                        toast("自动解除失败：请尝试用电脑执行 dpm 命令，或恢复出厂设置");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static String fmtMinute(int minuteOfDay) {
        return String.format(Locale.US, "%02d:%02d",
                minuteOfDay / 60, minuteOfDay % 60);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
