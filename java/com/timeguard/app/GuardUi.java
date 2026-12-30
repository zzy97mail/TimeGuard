package com.timeguard.app;

/** Chinese copy shared by the lock screen, overlay and service notification. */
public class GuardUi {

    public static String reasonText(int reason) {
        switch (reason) {
            case GuardPrefs.REASON_TIME:
                return "今日可用时间已用完";
            case GuardPrefs.REASON_BEDTIME:
                return "现在是休息时间";
            case GuardPrefs.REASON_MANUAL:
                return "家长已锁定手机";
            case GuardPrefs.REASON_COUNTDOWN:
                return "倒计时结束，手机已锁定";
            default:
                return "";
        }
    }

    public static String usedText(GuardPrefs.LockInfo info) {
        if (info.limitMinutes > 0) {
            return "已用 " + GuardPrefs.fmtDuration(info.usedMs)
                    + " / 限额 " + info.limitMinutes + " 分钟";
        }
        return "已用 " + GuardPrefs.fmtDuration(info.usedMs);
    }

    public static String nextText(GuardPrefs.LockInfo info, long now) {
        if (info.reason == GuardPrefs.REASON_BEDTIME) {
            return "睡眠时段结束：" + GuardPrefs.fmtUnlock(info.bedtimeEndMs, now)
                    + " 自动解锁";
        }
        if (info.reason == GuardPrefs.REASON_TIME) {
            return "将在 " + GuardPrefs.fmtUnlock(info.autoUnlockMs, now)
                    + " 自动解锁";
        }
        if (info.reason == GuardPrefs.REASON_MANUAL) {
            return "需要家长输入密码解锁";
        }
        if (info.reason == GuardPrefs.REASON_COUNTDOWN) {
            return "需要家长输入密码解锁";
        }
        return "";
    }

    public static String overlaySubText(GuardPrefs.LockInfo info, long now) {
        String used = usedText(info);
        String next = nextText(info, now);
        return next.isEmpty() ? used : used + "\n" + next;
    }
}
