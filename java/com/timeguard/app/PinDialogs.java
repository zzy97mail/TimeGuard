package com.timeguard.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.ContextThemeWrapper;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** PIN entry and PIN-change dialogs. */
public class PinDialogs {

    private static int dp(Context c, int value) {
        return Math.round(value * c.getResources().getDisplayMetrics().density);
    }

    private static EditText pinEdit(Context c, String hint) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setTextSize(20);
        e.setGravity(Gravity.CENTER);
        e.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(10)});
        e.setImeOptions(EditorInfo.IME_ACTION_DONE);
        e.setBackgroundResource(R.drawable.bg_edit);
        e.setTextColor(0xFF12211D);
        e.setHintTextColor(0xFF7C8F89);
        e.setPadding(dp(c, 12), dp(c, 12), dp(c, 12), dp(c, 12));
        return e;
    }

    public static void showSetPin(Activity activity, GuardPrefs prefs,
                                  String title, String firstHint, Runnable onDone) {
        Context themed = new ContextThemeWrapper(activity, R.style.PinDialogTheme);
        LinearLayout box = new LinearLayout(themed);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 20);
        box.setPadding(pad, dp(activity, 8), pad, 0);

        final EditText first = pinEdit(themed, firstHint);
        final EditText second = pinEdit(themed, "再次输入确认");
        LinearLayout.LayoutParams lpTight = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        LinearLayout.LayoutParams lpGap = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lpGap.topMargin = dp(activity, 10);
        box.addView(first, lpTight);
        box.addView(second, lpGap);

        final AlertDialog dialog = new AlertDialog.Builder(themed)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("确定", null)
                .setCancelable(false)
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String a = first.getText().toString().trim();
                String b = second.getText().toString().trim();
                if (a.length() < 6 || a.length() > 10) {
                    Toast.makeText(activity, "请设置 6–10 位数字密码", Toast.LENGTH_SHORT).show();
                    first.setText("");
                    second.setText("");
                    first.requestFocus();
                    return;
                }
                if (GuardPrefs.isWeakPin(a)) {
                    Toast.makeText(activity, "这个密码太简单，请换一个", Toast.LENGTH_SHORT).show();
                    first.setText("");
                    second.setText("");
                    first.requestFocus();
                    return;
                }
                if (!a.equals(b)) {
                    Toast.makeText(activity, "两次输入不一致", Toast.LENGTH_SHORT).show();
                    second.setText("");
                    second.requestFocus();
                    return;
                }
                prefs.setPin(a);
                dialog.dismiss();
                if (onDone != null) onDone.run();
            });
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        }
    }

    public static void showVerify(Activity activity, GuardPrefs prefs, String title,
                                  Runnable onOk, Runnable onCancel) {
        Context themed = new ContextThemeWrapper(activity, R.style.PinDialogTheme);
        LinearLayout box = new LinearLayout(themed);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 20);
        box.setPadding(pad, dp(activity, 8), pad, 0);

        final EditText pin = pinEdit(themed, "家长密码");
        final TextView error = new TextView(themed);
        error.setTextColor(0xFFB3261E);
        error.setTextSize(12);
        error.setPadding(dp(activity, 2), dp(activity, 8), dp(activity, 2), 0);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        box.addView(pin, lp);
        box.addView(error);

        final AlertDialog dialog = new AlertDialog.Builder(themed)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("确定", null)
                .setNegativeButton("取消", (d, which) -> {
                    if (onCancel != null) onCancel.run();
                })
                .setOnCancelListener(d -> {
                    if (onCancel != null) onCancel.run();
                })
                .create();
        dialog.setOnShowListener(d -> {
            int wait = prefs.pinLockRemainingSeconds();
            if (wait > 0) {
                error.setText("尝试次数过多，请 " + wait + " 秒后再试");
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String value = pin.getText().toString().trim();
                if (value.length() < 4 || value.length() > 10) {
                    error.setText("请输入家长密码");
                    return;
                }
                int result = prefs.verifyPin(value);
                if (result == GuardPrefs.PIN_OK) {
                    dialog.dismiss();
                    if (onOk != null) onOk.run();
                } else if (result == GuardPrefs.PIN_WRONG) {
                    error.setText("密码错误");
                    pin.setText("");
                    pin.requestFocus();
                } else {
                    error.setText("尝试次数过多，请 "
                            + prefs.pinLockRemainingSeconds() + " 秒后再试");
                    pin.setText("");
                }
            });
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        }
    }
}
