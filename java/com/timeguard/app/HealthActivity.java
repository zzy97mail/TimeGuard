package com.timeguard.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/** Parent-facing "screen health" page: per-app today and lifetime usage. */
public class HealthActivity extends Activity {

    public static final String EXTRA_ALREADY_AUTHED = "already_authed";

    private GuardPrefs prefs;
    private final AuthSession session = new AuthSession();
    private boolean pinDialogShowing;
    private boolean modeToday = true;
    private Handler handler;
    private UsageRepository.Snapshot snapshot;

    private TextView tvHealthToday;
    private TextView tvHealthTotal;
    private TextView tvHealthSince;
    private TextView tvHealthEmpty;
    private TextView btnModeToday;
    private TextView btnModeTotal;
    private LinearLayout usageList;
    private LinearLayout usageAccessBox;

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
        setContentView(R.layout.activity_health);
        bindViews();
        handler = new Handler(Looper.getMainLooper());

        boolean already = getIntent().getBooleanExtra(EXTRA_ALREADY_AUTHED, false);
        getIntent().removeExtra(EXTRA_ALREADY_AUTHED);
        if (already) session.begin();

        findViewById(R.id.btnHealthBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnGrantUsage).setOnClickListener(v -> {
            try {
                startActivity(UsageAccess.settingsIntent());
            } catch (Exception e) {
                toast("无法打开使用情况访问设置");
            }
        });
        findViewById(R.id.btnHealthRefresh).setOnClickListener(v -> load());
        btnModeToday.setOnClickListener(v -> {
            modeToday = true;
            if (snapshot == null) load(); else render();
        });
        btnModeTotal.setOnClickListener(v -> {
            modeToday = false;
            if (snapshot == null) load(); else render();
        });
    }

    private void bindViews() {
        tvHealthToday = findViewById(R.id.tvHealthToday);
        tvHealthTotal = findViewById(R.id.tvHealthTotal);
        tvHealthSince = findViewById(R.id.tvHealthSince);
        tvHealthEmpty = findViewById(R.id.tvHealthEmpty);
        btnModeToday = findViewById(R.id.btnModeToday);
        btnModeTotal = findViewById(R.id.btnModeTotal);
        usageList = findViewById(R.id.usageList);
        usageAccessBox = findViewById(R.id.usageAccessBox);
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
        if (!session.isAuthed()) {
            if (!pinDialogShowing) showVerifyDialog();
        } else {
            load();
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
            session.begin();
            load();
        }, () -> {
            pinDialogShowing = false;
            finish();
        });
    }

    private void gotoLock() {
        if (isFinishing()) return;
        if (handler != null) handler.removeCallbacks(ticker);
        Intent intent = new Intent(this, LockActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
        finish();
    }

    private void load() {
        if (snapshot == null) {
            tvHealthEmpty.setText("正在统计…");
            tvHealthEmpty.setVisibility(View.VISIBLE);
        }
        UsageRepository.get(this).loadAsync(s -> {
            if (isFinishing() || isDestroyed()) return;
            snapshot = s;
            render();
        });
    }

    private void render() {
        if (snapshot == null) return;
        tvHealthToday.setText(GuardPrefs.fmtDuration(snapshot.todayMs));
        tvHealthTotal.setText("累计应用使用 " + GuardPrefs.fmtDuration(snapshot.totalMs));
        if (snapshot.firstDay != null && !snapshot.firstDay.isEmpty()) {
            tvHealthSince.setText("累计始于 " + snapshot.firstDay
                    + "（按安装时间和系统可用记录）");
        } else {
            tvHealthSince.setText("");
        }

        boolean allowed = UsageAccess.has(this);
        usageAccessBox.setVisibility(allowed ? View.GONE : View.VISIBLE);
        updateModeButtons();

        List<UsageRepository.Row> rows = new ArrayList<>(snapshot.rows);
        rows.sort((a, b) -> {
            long av = modeToday ? a.todayMs : a.totalMs;
            long bv = modeToday ? b.todayMs : b.totalMs;
            int cmp = Long.compare(bv, av);
            if (cmp != 0) return cmp;
            return a.label.compareToIgnoreCase(b.label);
        });

        usageList.removeAllViews();
        int shown = 0;
        for (UsageRepository.Row row : rows) {
            if (modeToday && row.todayMs <= 0L) continue;
            if (shown > 0) addDivider();
            addUsageRow(row);
            shown++;
        }

        if (shown == 0) {
            tvHealthEmpty.setVisibility(View.VISIBLE);
            if (!allowed) {
                tvHealthEmpty.setText("先开启“使用情况访问权限”，再回来刷新。");
            } else if (snapshot.rows.isEmpty()) {
                tvHealthEmpty.setText("暂无数据。使用一会儿手机后点“刷新”。");
            } else {
                tvHealthEmpty.setText("今天还没有应用使用记录，可切换到“按累计排序”。");
            }
        } else {
            tvHealthEmpty.setVisibility(View.GONE);
        }
    }

    private void updateModeButtons() {
        btnModeToday.setBackgroundResource(modeToday
                ? R.drawable.bg_btn_primary : R.drawable.bg_chip);
        btnModeToday.setTextColor(modeToday ? 0xFFFFFFFF : 0xFF1F5E50);
        btnModeTotal.setBackgroundResource(modeToday
                ? R.drawable.bg_chip : R.drawable.bg_btn_primary);
        btnModeTotal.setTextColor(modeToday ? 0xFF1F5E50 : 0xFFFFFFFF);
    }

    private void addUsageRow(UsageRepository.Row row) {
        String label = (row.label == null || row.label.isEmpty()) ? row.pkg : row.label;
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0, dp(10), 0, dp(10));

        TextView badge = new TextView(this);
        int cp = label.codePointAt(0);
        badge.setText(new String(Character.toChars(cp)));
        badge.setTextSize(15);
        badge.setGravity(Gravity.CENTER);
        badge.setTextColor(0xFF1F5E50);
        badge.setBackgroundResource(R.drawable.bg_badge);
        line.addView(badge, new LinearLayout.LayoutParams(dp(36), dp(36)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        textLp.leftMargin = dp(12);

        TextView name = new TextView(this);
        name.setText(label);
        name.setTextSize(15);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextColor(0xFF12211D);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);

        TextView sub = new TextView(this);
        sub.setText("今日 " + GuardPrefs.fmtDuration(row.todayMs)
                + "   累计 " + GuardPrefs.fmtDuration(row.totalMs));
        sub.setTextSize(12);
        sub.setTextColor(0xFF7C8F89);
        sub.setPadding(0, dp(2), 0, 0);

        texts.addView(name);
        texts.addView(sub);
        line.addView(texts, textLp);
        usageList.addView(line);
    }

    private void addDivider() {
        View divider = new View(this);
        divider.setBackgroundColor(0xFFEDF2F0);
        usageList.addView(divider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
