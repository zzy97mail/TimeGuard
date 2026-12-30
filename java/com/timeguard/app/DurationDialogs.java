package com.timeguard.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.text.InputType;
import android.view.ContextThemeWrapper;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

/** Shared numeric "minutes" dialog for countdown features. */
public class DurationDialogs {

    public interface Callback {
        void onMinutes(int minutes);
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    public static void showMinutes(Activity activity, String title, Callback callback) {
        Context themed = new ContextThemeWrapper(activity, R.style.PinDialogTheme);
        final EditText input = new EditText(themed);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setHint("分钟（1–480）");
        input.setTextSize(18);
        input.setTextColor(0xFF12211D);
        input.setHintTextColor(0xFF7C8F89);
        input.setBackgroundResource(R.drawable.bg_edit);
        int inner = dp(activity, 14);
        input.setPadding(inner, inner, inner, inner);

        LinearLayout box = new LinearLayout(themed);
        box.setOrientation(LinearLayout.VERTICAL);
        int side = dp(activity, 20);
        box.setPadding(side, dp(activity, 10), side, 0);
        box.addView(input, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        final AlertDialog dialog = new AlertDialog.Builder(themed)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("开始", null)
                .setNegativeButton("取消", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    int minutes;
                    try {
                        minutes = Integer.parseInt(input.getText().toString().trim());
                    } catch (NumberFormatException e) {
                        Toast.makeText(activity, "请输入 1–480 之间的整数",
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (minutes < 1 || minutes > 480) {
                        Toast.makeText(activity, "请输入 1–480 之间的整数",
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    dialog.dismiss();
                    if (callback != null) callback.onMinutes(minutes);
                }));
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        }
    }
}
