package com.timeguard.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * All persisted state and the pure time/lock rules.
 * Screen-on time is accumulated by GuardService, one second at a time.
 */
public class GuardPrefs {

    public static final int PIN_OK = 0;
    public static final int PIN_WRONG = 1;
    public static final int PIN_LOCKED = 2;

    public static final int REASON_NONE = 0;
    public static final int REASON_TIME = 1;
    public static final int REASON_BEDTIME = 2;
    public static final int REASON_MANUAL = 3;
    public static final int REASON_COUNTDOWN = 4;

    private static final String NAME = "timeguard";
    private final SharedPreferences sp;

    public GuardPrefs(Context context) {
        this.sp = context.getApplicationContext()
                .getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------
    // Parent PIN
    // ------------------------------------------------------------------

    public boolean hasPin() {
        return sp.contains("pin_hash") && sp.contains("pin_salt");
    }

    public void setPin(String pin) {
        String salt = newSalt();
        sp.edit()
                .putString("pin_salt", salt)
                .putString("pin_hash", hash(salt, pin))
                .putInt("pin_len", pin.length())
                .putInt("pin_fails", 0)
                .putLong("pin_fail_until", 0L)
                .apply();
    }

    /** Old installs (v1.0) only had a 4-digit PIN and no length field. */
    public int getPinLength() {
        return sp.getInt("pin_len", 4);
    }

    /**
     * Rejects the obvious PINs a child would try first. New PINs must be
     * 6–10 digits, so this only runs on the "set new PIN" screen.
     */
    public static boolean isWeakPin(String pin) {
        if (pin == null || pin.length() < 6) return true;
        boolean allSame = true;
        boolean ascending = true;
        boolean descending = true;
        for (int i = 1; i < pin.length(); i++) {
            char prev = pin.charAt(i - 1);
            char cur = pin.charAt(i);
            if (cur != pin.charAt(0)) allSame = false;
            if (cur - prev != 1) ascending = false;
            if (prev - cur != 1) descending = false;
        }
        if (allSame || ascending || descending) return true;
        String[] common = new String[]{
                "123456", "654321", "1234567", "7654321", "12345678", "87654321",
                "123456789", "987654321", "1234567890", "0123456789",
                "000000", "111111", "222222", "333333", "444444", "555555",
                "666666", "777777", "888888", "999999",
                "112233", "121212", "123123", "123321", "654123",
                "520520", "131420", "1314520", "147258", "258258"
        };
        for (String weak : common) {
            if (pin.equals(weak)) return true;
        }
        return false;
    }

    public int verifyPin(String pin) {
        long now = System.currentTimeMillis();
        if (now < sp.getLong("pin_fail_until", 0L)) {
            return PIN_LOCKED;
        }
        String salt = sp.getString("pin_salt", "");
        String expected = sp.getString("pin_hash", "");
        if (!expected.isEmpty() && expected.equals(hash(salt, pin))) {
            sp.edit().putInt("pin_fails", 0).putLong("pin_fail_until", 0L).apply();
            return PIN_OK;
        }
        int fails = sp.getInt("pin_fails", 0) + 1;
        if (fails >= 5) {
            sp.edit()
                    .putInt("pin_fails", 0)
                    .putLong("pin_fail_until", now + 60_000L)
                    .apply();
            return PIN_LOCKED;
        }
        sp.edit().putInt("pin_fails", fails).apply();
        return PIN_WRONG;
    }

    public int pinLockRemainingSeconds() {
        long left = sp.getLong("pin_fail_until", 0L) - System.currentTimeMillis();
        return left > 0 ? (int) ((left + 999L) / 1000L) : 0;
    }

    private static String newSalt() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        return toHex(bytes);
    }

    private static String hash(String salt, String pin) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(salt.getBytes("UTF-8"));
            md.update(pin.getBytes("UTF-8"));
            return toHex(md.digest());
        } catch (Exception e) {
            return "";
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // Rules configuration
    // ------------------------------------------------------------------

    public int getLimitMinutes() {
        return sp.getInt("limit_min", 60);
    }

    public void setLimitMinutes(int minutes) {
        sp.edit().putInt("limit_min", Math.max(0, Math.min(1440, minutes))).apply();
    }

    public boolean isEnabled() {
        return sp.getBoolean("enabled", true);
    }

    public void setEnabled(boolean enabled) {
        sp.edit().putBoolean("enabled", enabled).apply();
    }

    public boolean isBedtimeEnabled() {
        return sp.getBoolean("bedtime_enabled", true);
    }

    public void setBedtimeEnabled(boolean enabled) {
        sp.edit().putBoolean("bedtime_enabled", enabled).apply();
    }

    public int getBedtimeStart() {
        return sp.getInt("bedtime_start", 22 * 60);
    }

    public void setBedtimeStart(int minuteOfDay) {
        sp.edit().putInt("bedtime_start", normalizeMinute(minuteOfDay)).apply();
    }

    public int getBedtimeEnd() {
        return sp.getInt("bedtime_end", 7 * 60);
    }

    public void setBedtimeEnd(int minuteOfDay) {
        sp.edit().putInt("bedtime_end", normalizeMinute(minuteOfDay)).apply();
    }

    private static int normalizeMinute(int m) {
        m = m % 1440;
        return m < 0 ? m + 1440 : m;
    }

    // ------------------------------------------------------------------
    // Per-day state
    // ------------------------------------------------------------------

    /**
     * Resets the daily counter at local midnight. A parent override stays in
     * place (it is an absolute timestamp) so "no lock until 07:00" survives
     * midnight while usage resets.
     */
    public boolean resetDayIfNeeded() {
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
        if (!today.equals(sp.getString("used_date", ""))) {
            sp.edit()
                    .putString("used_date", today)
                    .putLong("used_ms", 0L)
                    .putBoolean("manual_lock", false)
                    .apply();
            return true;
        }
        return false;
    }

    public long getUsedMs() {
        resetDayIfNeeded();
        return sp.getLong("used_ms", 0L);
    }

    public void addUsedMs(long deltaMs) {
        if (deltaMs <= 0) return;
        sp.edit().putLong("used_ms", sp.getLong("used_ms", 0L) + deltaMs).apply();
    }

    public void resetTodayUsage() {
        resetDayIfNeeded();
        sp.edit().putLong("used_ms", 0L).apply();
    }

    public long getOverrideUntil() {
        return sp.getLong("override_until", 0L);
    }

    public void setOverrideUntil(long untilMs) {
        sp.edit()
                .putLong("override_until", Math.max(0L, untilMs))
                .putBoolean("countdown_override", false)
                .apply();
    }

    public boolean isManualLock() {
        return sp.getBoolean("manual_lock", false);
    }

    public void setManualLock(boolean manual) {
        sp.edit().putBoolean("manual_lock", manual).apply();
    }

    // ------------------------------------------------------------------
    // One-shot countdown. It grants use until the deadline (so it can be
    // started even when the daily limit is already used up), then sets a
    // persistent countdown-lock condition that survives midnight.
    // ------------------------------------------------------------------

    public void startCountdown(int minutes) {
        int safeMinutes = Math.max(1, Math.min(480, minutes));
        long now = System.currentTimeMillis();
        long end = now + safeMinutes * 60_000L;
        sp.edit()
                .putLong("countdown_end", end)
                .putBoolean("countdown_lock", false)
                .putBoolean("countdown_override", true)
                .putLong("override_until", end)
                .putBoolean("manual_lock", false)
                .putBoolean("enabled", true)
                .apply();
    }

    /**
     * Cancel the timer. If the timer itself was providing the temporary use
     * period, that override is removed as well; the normal daily/bedtime
     * rules then apply immediately (and may lock right away).
     */
    public void cancelCountdown() {
        boolean overrideFromCountdown = sp.getBoolean("countdown_override", false);
        SharedPreferences.Editor editor = sp.edit()
                .putLong("countdown_end", 0L)
                .putBoolean("countdown_lock", false)
                .putBoolean("countdown_override", false);
        if (overrideFromCountdown) {
            editor.putLong("override_until", 0L);
        }
        editor.apply();
    }

    /** Consume a countdown without removing an unrelated temporary unlock. */
    public void clearCountdown() {
        sp.edit()
                .putLong("countdown_end", 0L)
                .putBoolean("countdown_lock", false)
                .putBoolean("countdown_override", false)
                .apply();
    }

    private void refreshCountdown(long nowMs) {
        long end = sp.getLong("countdown_end", 0L);
        if (end > 0L && nowMs >= end) {
            sp.edit()
                    .putLong("countdown_end", 0L)
                    .putBoolean("countdown_lock", true)
                    .putBoolean("countdown_override", false)
                    .apply();
        }
    }

    /**
     * True only when the phone is locked for a non-rule reason (a manual lock
     * or an expired countdown) and removing that lock would actually unlock
     * it. Daily-limit and bedtime locks deliberately do not offer this.
     */
    public boolean canReleaseNonRuleLock(Calendar now) {
        LockInfo info = computeLockInfo(now);
        return info.locked
                && info.hasPin
                && info.enabled
                && !info.override
                && !info.timeUp
                && !info.bedtime
                && (info.manual || info.countdownLocked);
    }

    /**
     * Remove only the manual/countdown lock. An active countdown timer is
     * left alone; an expired countdown that is causing the lock is cleared.
     */
    public void releaseNonRuleLock() {
        SharedPreferences.Editor editor = sp.edit().putBoolean("manual_lock", false);
        if (sp.getBoolean("countdown_lock", false)) {
            editor.putLong("countdown_end", 0L)
                    .putBoolean("countdown_lock", false)
                    .putBoolean("countdown_override", false);
        }
        editor.apply();
    }

    public boolean isHomePromptShown() {
        return sp.getBoolean("home_prompt_shown", false);
    }

    public void setHomePromptShown(boolean shown) {
        sp.edit().putBoolean("home_prompt_shown", shown).apply();
    }

    // ------------------------------------------------------------------
    // Lock computation
    // ------------------------------------------------------------------

    public LockInfo computeLockInfo(Calendar now) {
        resetDayIfNeeded();
        LockInfo info = new LockInfo();
        long nowMs = now.getTimeInMillis();
        refreshCountdown(nowMs);
        info.hasPin = hasPin();
        info.enabled = isEnabled();
        info.usedMs = sp.getLong("used_ms", 0L);
        info.limitMinutes = getLimitMinutes();
        info.countdownEndMs = sp.getLong("countdown_end", 0L);
        info.countdownActive = info.countdownEndMs > nowMs;
        info.countdownLocked = sp.getBoolean("countdown_lock", false);
        info.overrideUntil = sp.getLong("override_until", 0L);
        info.override = nowMs < info.overrideUntil;
        info.timeUp = info.limitMinutes > 0
                && info.usedMs >= info.limitMinutes * 60_000L;
        info.bedtime = isBedtimeEnabled() && isBedtimeActive(now);
        info.manual = sp.getBoolean("manual_lock", false);
        info.locked = info.hasPin && info.enabled && !info.override
                && (info.timeUp || info.bedtime || info.manual || info.countdownLocked);

        if (!info.locked) {
            info.reason = REASON_NONE;
        } else if (info.countdownLocked) {
            info.reason = REASON_COUNTDOWN;
        } else if (info.timeUp) {
            info.reason = REASON_TIME;
        } else if (info.bedtime) {
            info.reason = REASON_BEDTIME;
        } else {
            info.reason = REASON_MANUAL;
        }

        info.nextResetMs = nextMidnight(now).getTimeInMillis();
        if (isBedtimeEnabled()) {
            info.bedtimeEndMs = nextBedtimeEnd(now).getTimeInMillis();
        }

        if (info.reason == REASON_BEDTIME) {
            info.autoUnlockMs = info.bedtimeEndMs;
        } else if (info.reason == REASON_TIME) {
            Calendar midnight = nextMidnight(now);
            if (isBedtimeEnabled() && isBedtimeActive(midnight)) {
                // Time resets at midnight, but the bedtime rule still holds.
                info.autoUnlockMs = nextBedtimeEnd(midnight).getTimeInMillis();
            } else {
                info.autoUnlockMs = midnight.getTimeInMillis();
            }
        }
        return info;
    }

    public boolean isBedtimeActive(Calendar now) {
        int start = getBedtimeStart();
        int end = getBedtimeEnd();
        if (start == end) return false;
        int minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        if (start < end) {
            return minute >= start && minute < end;
        }
        return minute >= start || minute < end;
    }

    public Calendar nextMidnight(Calendar now) {
        Calendar c = (Calendar) now.clone();
        c.add(Calendar.DAY_OF_YEAR, 1);
        setTime(c, 0, 0);
        return c;
    }

    /**
     * The next time the bedtime window ends (today or tomorrow).
     * Only meaningful while a bedtime window exists.
     */
    public Calendar nextBedtimeEnd(Calendar now) {
        int start = getBedtimeStart();
        int end = getBedtimeEnd();
        Calendar c = (Calendar) now.clone();
        if (start == end) {
            c.add(Calendar.DAY_OF_YEAR, 1);
            setTime(c, 0, 0);
            return c;
        }
        int minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        if (minute < end) {
            setTime(c, end / 60, end % 60);
        } else {
            c.add(Calendar.DAY_OF_YEAR, 1);
            setTime(c, end / 60, end % 60);
        }
        return c;
    }

    /**
     * "Today no more locking": skip the rest of today, and if a bedtime window
     * is scheduled or still active, also cover that night's window.
     */
    public long overrideUntilForToday(Calendar now) {
        long base = nextMidnight(now).getTimeInMillis();
        if (isBedtimeEnabled()) {
            long bedtimeEnd = nextBedtimeEnd(now).getTimeInMillis();
            if (bedtimeEnd > base) base = bedtimeEnd;
        }
        return base;
    }

    private static void setTime(Calendar c, int hour, int minute) {
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, minute);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
    }

    // ------------------------------------------------------------------
    // Formatting
    // ------------------------------------------------------------------

    public static String fmtDuration(long ms) {
        if (ms <= 0) return "0 分钟";
        long minutes = ms / 60_000L;
        if (minutes == 0) return "不足 1 分钟";
        long hours = minutes / 60;
        long mins = minutes % 60;
        if (hours > 0) {
            return mins > 0 ? hours + " 小时 " + mins + " 分钟" : hours + " 小时";
        }
        return mins + " 分钟";
    }

    public static String fmtClock(long ms) {
        return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(ms));
    }

    public static String fmtClockSeconds(long ms) {
        return new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date(ms));
    }

    /**
     * Deadline text for the notification: exact to the second, with a day
     * prefix only when the deadline is not today.
     */
    public static String fmtDeadline(long at, long now) {
        if (at <= 0) return "";
        Calendar a = Calendar.getInstance();
        a.setTimeInMillis(now);
        Calendar b = Calendar.getInstance();
        b.setTimeInMillis(at);
        String hms = fmtClockSeconds(at);
        if (sameDay(a, b)) return hms;
        Calendar tomorrow = (Calendar) a.clone();
        tomorrow.add(Calendar.DAY_OF_YEAR, 1);
        if (sameDay(tomorrow, b)) return "明天 " + hms;
        return new SimpleDateFormat("M月d日 HH:mm:ss", Locale.getDefault()).format(new Date(at));
    }

    public static String fmtUnlock(long at, long now) {
        if (at <= 0) return "";
        Calendar a = Calendar.getInstance();
        a.setTimeInMillis(now);
        Calendar b = Calendar.getInstance();
        b.setTimeInMillis(at);
        String hm = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(at));
        if (sameDay(a, b)) return "今天 " + hm;
        Calendar tomorrow = (Calendar) a.clone();
        tomorrow.add(Calendar.DAY_OF_YEAR, 1);
        if (sameDay(tomorrow, b)) return "明天 " + hm;
        return new SimpleDateFormat("M月d日 HH:mm", Locale.getDefault()).format(new Date(at));
    }

    private static boolean sameDay(Calendar a, Calendar b) {
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
                && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
    }

    // ------------------------------------------------------------------
    // Value holder
    // ------------------------------------------------------------------

    public static class LockInfo {
        public boolean hasPin;
        public boolean enabled;
        public boolean locked;
        public int reason;
        public long usedMs;
        public int limitMinutes;
        public boolean timeUp;
        public boolean bedtime;
        public boolean manual;
        public boolean override;
        public long overrideUntil;
        public long nextResetMs;
        public long bedtimeEndMs;
        public long autoUnlockMs;
        public long countdownEndMs;
        public boolean countdownActive;
        public boolean countdownLocked;
    }
}
