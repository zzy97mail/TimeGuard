package com.timeguard.app;

import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Handler;
import android.os.Looper;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Per-app screen time backed by the system's UsageStats, persisted in a
 * local SQLite database.
 *
 * Daily rows are kept so that after a process kill (or a day without the app
 * running) we can recompute the difference between the provider's current
 * total and what we already added to the lifetime total. The provider itself
 * only has history for a limited time, so first-time backfill is capped at
 * the most recent 60 days.
 */
public class UsageRepository {

    public interface SnapshotListener {
        void onLoaded(Snapshot snapshot);
    }

    public static class Row {
        public String pkg;
        public String label;
        public long todayMs;
        public long totalMs;
    }

    public static class Snapshot {
        public final List<Row> rows = new ArrayList<>();
        public long todayMs;
        public long totalMs;
        public String firstDay = "";
        public long lastSyncMs;
    }

    private static final String META = "timeguard_health";
    private static final String DAY_FORMAT = "yyyy-MM-dd";
    private static final int BACKFILL_DAYS = 60;

    private static UsageRepository instance;

    private final Context app;
    private final SharedPreferences meta;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final SQLiteOpenHelper dbHelper;

    public static synchronized UsageRepository get(Context context) {
        if (instance == null) {
            instance = new UsageRepository(context.getApplicationContext());
        }
        return instance;
    }

    private UsageRepository(Context context) {
        app = context;
        meta = context.getSharedPreferences(META, Context.MODE_PRIVATE);
        dbHelper = new DbHelper(context);
    }

    /** Background sync only (used by the guardian's periodic tick). */
    public void syncAsync(Runnable onDone) {
        executor.execute(() -> {
            try {
                syncBlocking();
            } catch (Exception ignored) {
            }
            if (onDone != null) mainHandler.post(onDone);
        });
    }

    /** Sync, then build the current list and deliver it on the main thread. */
    public void loadAsync(SnapshotListener listener) {
        executor.execute(() -> {
            Snapshot snapshot;
            try {
                syncBlocking();
                snapshot = buildSnapshot();
            } catch (Exception e) {
                snapshot = new Snapshot();
                snapshot.firstDay = meta.getString("first_day", "");
                snapshot.lastSyncMs = meta.getLong("last_sync", 0L);
            }
            final Snapshot result = snapshot;
            mainHandler.post(() -> {
                if (listener != null) listener.onLoaded(result);
            });
        });
    }

    private void syncBlocking() {
        if (!UsageAccess.has(app)) return;
        UsageStatsManager manager =
                (UsageStatsManager) app.getSystemService(Context.USAGE_STATS_SERVICE);
        if (manager == null) return;

        long now = System.currentTimeMillis();
        Calendar today = startOfDay(now);
        String todayKey = dayKey(today);

        String firstDay = meta.getString("first_day", null);
        if (firstDay == null) {
            firstDay = dayKey(firstDayForInstall(today));
            meta.edit().putString("first_day", firstDay).apply();
        }
        Calendar first = parseDay(firstDay);
        if (first == null) {
            first = (Calendar) today.clone();
            firstDay = todayKey;
            meta.edit().putString("first_day", firstDay).apply();
        }

        Calendar begin = (Calendar) first.clone();
        String lastDay = meta.getString("last_day", null);
        if (lastDay != null) {
            Calendar last = parseDay(lastDay);
            if (last != null && last.after(begin)) begin = last;
        }
        Calendar cap = (Calendar) today.clone();
        cap.add(Calendar.DAY_OF_YEAR, -(BACKFILL_DAYS - 1));
        if (begin.before(cap)) begin = cap;
        if (begin.after(today)) begin = (Calendar) today.clone();

        SQLiteDatabase db = dbHelper.getWritableDatabase();
        db.beginTransaction();
        try {
            Calendar cur = (Calendar) begin.clone();
            while (!cur.after(today)) {
                Calendar endOfDay = (Calendar) cur.clone();
                endOfDay.add(Calendar.DAY_OF_YEAR, 1);
                long beginMs = cur.getTimeInMillis();
                long endMs = Math.min(endOfDay.getTimeInMillis(), now);
                if (endMs > beginMs) {
                    Map<String, UsageStats> stats =
                            manager.queryAndAggregateUsageStats(beginMs, endMs);
                    applyDay(db, dayKey(cur), stats);
                }
                cur.add(Calendar.DAY_OF_YEAR, 1);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        meta.edit().putString("last_day", todayKey).putLong("last_sync", now).apply();
    }

    private void applyDay(SQLiteDatabase db, String day, Map<String, UsageStats> stats) {
        if (stats == null) return;
        for (Map.Entry<String, UsageStats> entry : stats.entrySet()) {
            String pkg = entry.getKey();
            if (pkg == null || pkg.equals(app.getPackageName())) continue;
            UsageStats usage = entry.getValue();
            long ms = usage == null ? 0L : usage.getTotalTimeInForeground();
            if (ms < 0L) ms = 0L;
            long old = getDaily(db, pkg, day);
            if (ms > old) {
                addTotal(db, pkg, ms - old);
                putDaily(db, pkg, day, ms);
            }
        }
    }

    private long getDaily(SQLiteDatabase db, String pkg, String day) {
        Cursor c = db.rawQuery("SELECT ms FROM daily WHERE pkg=? AND day=?",
                new String[]{pkg, day});
        try {
            if (c.moveToFirst()) return c.getLong(0);
        } finally {
            c.close();
        }
        return 0L;
    }

    private void putDaily(SQLiteDatabase db, String pkg, String day, long ms) {
        db.execSQL("INSERT OR REPLACE INTO daily(pkg, day, ms) VALUES(?,?,?)",
                new Object[]{pkg, day, ms});
    }

    private void addTotal(SQLiteDatabase db, String pkg, long delta) {
        long current = 0L;
        Cursor c = db.rawQuery("SELECT ms FROM total WHERE pkg=?", new String[]{pkg});
        try {
            if (c.moveToFirst()) current = c.getLong(0);
        } finally {
            c.close();
        }
        db.execSQL("INSERT OR REPLACE INTO total(pkg, ms) VALUES(?,?)",
                new Object[]{pkg, current + delta});
    }

    private Snapshot buildSnapshot() {
        Snapshot snapshot = new Snapshot();
        snapshot.firstDay = meta.getString("first_day", "");
        snapshot.lastSyncMs = meta.getLong("last_sync", 0L);

        SQLiteDatabase db = dbHelper.getReadableDatabase();
        String todayKey = dayKey(startOfDay(System.currentTimeMillis()));
        Map<String, Long> todayMap =
                loadMap(db, "SELECT pkg, ms FROM daily WHERE day=?", todayKey);
        Map<String, Long> totalMap = loadMap(db, "SELECT pkg, ms FROM total", null);

        PackageManager pm = app.getPackageManager();
        Set<String> homePackages = new HashSet<>();
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            List<ResolveInfo> list = pm.queryIntentActivities(home, 0);
            if (list != null) {
                for (ResolveInfo ri : list) {
                    if (ri.activityInfo != null) {
                        homePackages.add(ri.activityInfo.packageName);
                    }
                }
            }
        } catch (Exception ignored) {
        }

        for (Map.Entry<String, Long> entry : totalMap.entrySet()) {
            String pkg = entry.getKey();
            if (pkg == null) continue;
            if (pkg.equals(app.getPackageName())) continue;
            if (homePackages.contains(pkg)) continue;
            if ("com.android.systemui".equals(pkg)) continue;
            long total = entry.getValue() == null ? 0L : entry.getValue();
            if (total <= 0L) continue;
            try {
                // Only apps the user can open from a launcher are interesting
                // for a screen-usage list; services/system UI are skipped.
                if (pm.getLaunchIntentForPackage(pkg) == null) continue;
                ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
                String label = pm.getApplicationLabel(info).toString();
                long today = todayMap.getOrDefault(pkg, 0L);
                Row row = new Row();
                row.pkg = pkg;
                row.label = label;
                row.todayMs = today;
                row.totalMs = total;
                snapshot.rows.add(row);
                snapshot.todayMs += today;
                snapshot.totalMs += total;
            } catch (Exception ignored) {
            }
        }
        return snapshot;
    }

    private Map<String, Long> loadMap(SQLiteDatabase db, String sql, String arg) {
        Map<String, Long> map = new HashMap<>();
        Cursor c = arg == null ? db.rawQuery(sql, null)
                : db.rawQuery(sql, new String[]{arg});
        try {
            while (c.moveToNext()) {
                String pkg = c.getString(0);
                if (pkg != null) map.put(pkg, c.getLong(1));
            }
        } finally {
            c.close();
        }
        return map;
    }

    private Calendar firstDayForInstall(Calendar today) {
        long install = 0L;
        try {
            install = app.getPackageManager()
                    .getPackageInfo(app.getPackageName(), 0).firstInstallTime;
        } catch (Exception ignored) {
        }
        Calendar first = install > 0L ? startOfDay(install) : (Calendar) today.clone();
        if (first.after(today)) first = (Calendar) today.clone();
        Calendar cap = (Calendar) today.clone();
        cap.add(Calendar.DAY_OF_YEAR, -(BACKFILL_DAYS - 1));
        if (first.before(cap)) first = cap;
        return first;
    }

    private static Calendar startOfDay(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c;
    }

    private static String dayKey(Calendar c) {
        return new SimpleDateFormat(DAY_FORMAT, Locale.US).format(c.getTime());
    }

    private static Calendar parseDay(String day) {
        try {
            Date date = new SimpleDateFormat(DAY_FORMAT, Locale.US).parse(day);
            return date == null ? null : startOfDay(date.getTime());
        } catch (Exception e) {
            return null;
        }
    }

    private static class DbHelper extends SQLiteOpenHelper {
        DbHelper(Context context) {
            super(context, "timeguard_usage.db", null, 1);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE daily(pkg TEXT NOT NULL, day TEXT NOT NULL, "
                    + "ms INTEGER NOT NULL, PRIMARY KEY(pkg, day))");
            db.execSQL("CREATE TABLE total(pkg TEXT PRIMARY KEY, ms INTEGER NOT NULL)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        }
    }
}
