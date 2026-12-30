package com.timeguard.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import java.util.Calendar;

/**
 * Foreground guardian: counts screen-on time, evaluates the rules every
 * second, and drives the lock screen / blocking overlay.
 */
public class GuardService extends Service {

    private static final String CHANNEL_ID = "guard";
    private static final int NOTIFICATION_ID = 1;
    private static final long WATCHDOG_INTERVAL_MS = 60_000L;
    private static final long HEALTH_SYNC_INTERVAL_MS = 30_000L;

    private static volatile GuardService instance;

    private Handler handler;
    private GuardPrefs prefs;
    private WindowManager windowManager;
    private View overlayView;
    private boolean overlayAdded;
    private long lastMono;
    private long lastLaunchMono;
    private long lastNotifMono;
    private String lastNotifText = "";
    private boolean strongApplied;
    private boolean lastLocked;
    private boolean destroyed;
    private boolean watchdogScheduled;

    private final Runnable healthSync = new Runnable() {
        @Override
        public void run() {
            if (destroyed) return;
            UsageRepository.get(GuardService.this).syncAsync(new Runnable() {
                @Override
                public void run() {
                    if (!destroyed && handler != null) {
                        handler.postDelayed(healthSync, HEALTH_SYNC_INTERVAL_MS);
                    }
                }
            });
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            tick();
        }
    };

    public static void start(Context context) {
        Intent intent = new Intent(context, GuardService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Exception ignored) {
        }
    }

    /** Called by the accessibility service for an immediate reaction. */
    public static boolean nudge() {
        GuardService service = instance;
        if (service != null) {
            service.tick();
            return true;
        }
        return false;
    }

    public static boolean isRunning() {
        return instance != null;
    }

    public static void scheduleRepeatingWatchdog(Context context) {
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = PendingIntent.getBroadcast(context, 100,
                    new Intent(context, WatchdogReceiver.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            // Non-wakeup: it only fires while the phone is awake. When the
            // screen is in use, this brings a killed guardian back quickly
            // without waking the device all night.
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME,
                    SystemClock.elapsedRealtime() + WATCHDOG_INTERVAL_MS,
                    WATCHDOG_INTERVAL_MS, pi);
        } catch (Exception ignored) {
        }
    }

    public static void scheduleOneShotWatchdog(Context context, long delayMs) {
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = PendingIntent.getBroadcast(context, 101,
                    new Intent(context, WatchdogReceiver.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            am.set(AlarmManager.ELAPSED_REALTIME,
                    SystemClock.elapsedRealtime() + delayMs, pi);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        destroyed = false;
        watchdogScheduled = false;
        prefs = new GuardPrefs(this);
        handler = new Handler(Looper.getMainLooper());
        windowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        createNotificationChannel();
        if (DeviceOwnerHelper.isDeviceOwner(this)) {
            DeviceOwnerHelper.applyStrongMode(this);
            strongApplied = true;
        }
        GuardPrefs.LockInfo info = prefs.computeLockInfo(Calendar.getInstance());
        String initialText = textFor(info, info.locked);
        startForegroundCompat(buildNotification(initialText, info));
        lastNotifText = initialText;
        lastNotifMono = SystemClock.elapsedRealtime();
        tick();
        handler.postDelayed(healthSync, 1500L);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        tick();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        if (handler != null) {
            handler.removeCallbacks(ticker);
            handler.removeCallbacks(healthSync);
        }
        hideOverlay();
        GuardState.locked = false;
        GuardState.phoneUiActive = false;
        instance = null;
        super.onDestroy();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        if (prefs != null && prefs.hasPin()) {
            scheduleOneShotWatchdog(this, 1500L);
            GuardService.start(this);
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "时间卫士守护", NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        channel.setSound(null, null);
        nm.createNotificationChannel(channel);
    }

    private Notification buildNotification(String text, GuardPrefs.LockInfo info) {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }
        PendingIntent pi;
        if (info != null && info.hasPin) {
            // Tapping the notification opens the lock screen directly and
            // forces a manual lock. Opening the lock screen (rather than the
            // control panel) also lets the system collapse the notification
            // shade, and it only tightens the restriction.
            Intent lock = new Intent(this, LockActivity.class);
            lock.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            lock.putExtra(LockActivity.EXTRA_FORCE_RELOCK, true);
            pi = PendingIntent.getActivity(this, 201, lock,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        } else {
            pi = PendingIntent.getActivity(this, 0,
                    new Intent(this, MainActivity.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        }
        builder.setSmallIcon(R.drawable.ic_lock)
                .setContentTitle("时间卫士")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .setCategory(Notification.CATEGORY_SERVICE);
        if (info != null && info.hasPin) {
            builder.setSubText("点击立即锁定");
        }
        return builder.build();
    }

    private void startForegroundCompat(Notification notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void tick() {
        if (handler == null) return;
        handler.removeCallbacks(ticker);
        try {
            doTick();
        } catch (Exception ignored) {
            // Never let a transient failure crash-loop the foreground service.
        }
        handler.postDelayed(ticker, 1000L);
    }

    private void doTick() {
        long mono = SystemClock.elapsedRealtime();
        long delta = lastMono == 0L ? 0L : mono - lastMono;
        lastMono = mono;

        Calendar now = Calendar.getInstance();
        prefs.resetDayIfNeeded();

        if (prefs.hasPin() && !watchdogScheduled) {
            scheduleRepeatingWatchdog(this);
            watchdogScheduled = true;
        }

        if (DeviceOwnerHelper.isDeviceOwner(this)) {
            if (!strongApplied) {
                strongApplied = DeviceOwnerHelper.applyStrongMode(this);
            }
        } else {
            strongApplied = false;
        }

        GuardPrefs.LockInfo info = prefs.computeLockInfo(now);
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        boolean interactive = pm != null && pm.isInteractive();
        boolean active = info.hasPin && info.enabled;

        if (active && !info.locked && interactive && delta > 0L) {
            prefs.addUsedMs(Math.min(delta, 3000L));
            info = prefs.computeLockInfo(now);
        }

        boolean enforce = info.locked;
        if (enforce && !lastLocked) {
            GuardState.lockGeneration++;
        }
        lastLocked = enforce;

        boolean exempt = enforce && phoneExempt();
        GuardState.locked = enforce;
        GuardState.phoneUiActive = exempt;

        if (enforce) {
            if (exempt) {
                // Let the dialer / in-call UI stay usable.
                hideOverlay();
            } else if (!GuardState.lockActivityVisible) {
                ensureOverlay(info);
                if (interactive) launchLockActivity(info);
            } else {
                hideOverlay();
            }
            DeviceOwnerHelper.setStatusBarDisabled(this, true);
        } else {
            hideOverlay();
            DeviceOwnerHelper.setStatusBarDisabled(this, false);
        }

        String text = textFor(info, enforce);
        if (info.hasPin && info.enabled) {
            boolean overlayOk = Settings.canDrawOverlays(this);
            boolean owner = DeviceOwnerHelper.isDeviceOwner(this);
            if (!owner) {
                if (!overlayOk) {
                    text = (enforce ? "已锁定 · " : "") + "防护不完整：请开启悬浮窗权限";
                } else if (!GuardAccessibilityService.connected) {
                    text = (enforce ? "已锁定 · " : "") + "防护不完整：请开启无障碍服务";
                }
            }
        }
        if (!text.equals(lastNotifText)
                || mono - lastNotifMono > 5000L) {
            lastNotifText = text;
            lastNotifMono = mono;
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID, buildNotification(text, info));
            }
        }

        if (overlayAdded) {
            updateOverlay(info);
        }
    }

    private String textFor(GuardPrefs.LockInfo info, boolean locked) {
        if (!info.hasPin) return "首次使用：请打开时间卫士完成设置";
        if (!info.enabled) return "管控已暂停";
        if (info.countdownLocked && locked) {
            return "已锁定 · 倒计时结束，需家长密码解锁";
        }
        if (info.countdownActive) {
            return "锁定时间 " + GuardPrefs.fmtDeadline(
                    info.countdownEndMs, System.currentTimeMillis());
        }
        if (locked) return "已锁定 · 需家长密码解锁";
        if (info.override) {
            return "临时解锁至 " + GuardPrefs.fmtDeadline(
                    info.overrideUntil, System.currentTimeMillis());
        }
        if (info.limitMinutes > 0) {
            long remain = info.limitMinutes * 60_000L - info.usedMs;
            return "今日剩余 " + GuardPrefs.fmtDuration(Math.max(0L, remain));
        }
        return "仅睡眠时段管控";
    }

    private boolean phoneExempt() {
        boolean connected = GuardAccessibilityService.connected;
        String current = connected ? GuardState.currentPackage : null;
        if (current != null) {
            if (current.equals(getPackageName())) {
                // fall through: our own overlay/app is not a phone app
            } else if (isPhoneLike(current)) {
                return true;
            }
        }
        long now = System.currentTimeMillis();
        if (now < GuardState.dialerGraceUntil) {
            if (!connected) return true;
            if (current == null || current.equals(getPackageName())) return true;
        }
        return false;
    }

    private boolean isPhoneLike(String pkg) {
        if (GuardState.dialerPackage == null) {
            GuardState.dialerPackage = DeviceOwnerHelper.resolveDialerPackage(this);
        }
        if (GuardState.dialerPackage != null && pkg.equals(GuardState.dialerPackage)) return true;
        return pkg.contains("dialer")
                || pkg.contains("incallui")
                || pkg.contains("telecom")
                || pkg.equals("com.android.phone");
    }

    private void launchLockActivity(GuardPrefs.LockInfo info) {
        long mono = SystemClock.elapsedRealtime();
        if (mono - lastLaunchMono < 600L) return;
        lastLaunchMono = mono;
        Intent intent = new Intent(this, LockActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        intent.putExtra(LockActivity.EXTRA_REASON, info.reason);
        try {
            startActivity(intent);
        } catch (Exception ignored) {
        }
    }

    private void requestUnlockFromOverlay() {
        hideOverlay();
        GuardState.overlaySuppressUntil = System.currentTimeMillis() + 3000L;
        Intent intent = new Intent(this, LockActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        intent.putExtra(LockActivity.EXTRA_OPEN_PIN, true);
        try {
            startActivity(intent);
        } catch (Exception ignored) {
        }
    }

    private void ensureOverlay(GuardPrefs.LockInfo info) {
        if (overlayAdded) return;
        if (!Settings.canDrawOverlays(this)) return;
        if (System.currentTimeMillis() < GuardState.overlaySuppressUntil) return;
        try {
            View view = LayoutInflater.from(this).inflate(R.layout.overlay_lock, null);
            view.setFocusableInTouchMode(true);
            view.requestFocus();
            view.setOnKeyListener((v, keyCode, event) -> keyCode == KeyEvent.KEYCODE_BACK);

            TextView unlock = view.findViewById(R.id.ovUnlock);
            TextView emergency = view.findViewById(R.id.ovEmergency);
            unlock.setOnClickListener(v -> requestUnlockFromOverlay());
            emergency.setOnClickListener(v -> {
                hideOverlay();
                Emergency.dial(this);
            });

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            if (Build.VERSION.SDK_INT >= 28) {
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            if (Build.VERSION.SDK_INT >= 30) {
                lp.setFitInsetsTypes(0);
            }
            windowManager.addView(view, lp);
            overlayView = view;
            overlayAdded = true;
            updateOverlay(info);
        } catch (Exception e) {
            overlayView = null;
            overlayAdded = false;
        }
    }

    private void updateOverlay(GuardPrefs.LockInfo info) {
        if (!overlayAdded || overlayView == null) return;
        TextView reason = overlayView.findViewById(R.id.ovReason);
        TextView sub = overlayView.findViewById(R.id.ovSub);
        TextView hint = overlayView.findViewById(R.id.ovHint);
        reason.setText(GuardUi.reasonText(info.reason));
        sub.setText(GuardUi.overlaySubText(info, System.currentTimeMillis()));
        if (hint != null) {
            hint.setText(DeviceOwnerHelper.isDeviceOwner(this)
                    ? "强力模式 · 请让家长输入密码解锁"
                    : "普通模式 · 请让家长输入密码解锁");
        }
    }

    private void hideOverlay() {
        if (overlayAdded && overlayView != null && windowManager != null) {
            try {
                windowManager.removeView(overlayView);
            } catch (Exception ignored) {
            }
        }
        overlayAdded = false;
        overlayView = null;
    }
}
