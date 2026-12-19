package com.raccoon.printservice;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Dialog shown from the manual duplex notification: explains how to flip the
 * stack printed in the first pass and lets the user continue or cancel.
 */
public class ManualDuplexActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final String token = getIntent() == null ? null
                : getIntent().getStringExtra(ManualDuplexNotification.EXTRA_TOKEN);
        if (token == null || ManualDuplexGate.getResult(token) != ManualDuplexGate.RESULT_PENDING) {
            finish();
            return;
        }
        final boolean shortEdge = getIntent().getBooleanExtra(
                ManualDuplexNotification.EXTRA_SHORT_EDGE, false);
        setFinishOnTouchOutside(false);

        int pad = dp(22);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, dp(18), pad, dp(16));

        TextView title = new TextView(this);
        title.setText("Двусторонняя печать");
        title.setTextColor(0xFF0F172A);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        root.addView(title);

        TextView message = new TextView(this);
        message.setText("Чётные страницы уже напечатаны.\n\n"
                + (shortEdge
                ? "Переверните стопку листов по короткому краю (как блокнот)"
                : "Переверните стопку листов по длинному краю (как страницу книги)")
                + " и вставьте её обратно в лоток для бумаги.\n\n"
                + "Нажмите «Продолжить» — Raccoon напечатает нечётные страницы на обратной "
                + "стороне листов.\n\n"
                + "Если принтер подаёт бумагу иначе, проверьте результат на одном листе.");
        message.setTextColor(0xFF334155);
        message.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        message.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams messageParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        messageParams.topMargin = dp(12);
        root.addView(message, messageParams);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END);
        LinearLayout.LayoutParams buttonsParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        buttonsParams.topMargin = dp(20);

        Button cancel = new Button(this);
        cancel.setText("Отменить печать");
        cancel.setAllCaps(false);
        cancel.setTextColor(0xFF0F172A);
        cancel.setBackgroundTintList(ColorStateList.valueOf(0xFFE2E8F0));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ManualDuplexGate.cancel(token);
                ManualDuplexNotification.cancel(ManualDuplexActivity.this, token);
                finish();
            }
        });
        buttons.addView(cancel);

        Button cont = new Button(this);
        cont.setText("Продолжить");
        cont.setAllCaps(false);
        cont.setTextColor(0xFFFFFFFF);
        cont.setBackgroundTintList(ColorStateList.valueOf(0xFF0F766E));
        LinearLayout.LayoutParams contParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        contParams.leftMargin = dp(10);
        cont.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ManualDuplexGate.confirm(token);
                ManualDuplexNotification.cancel(ManualDuplexActivity.this, token);
                finish();
            }
        });
        buttons.addView(cont, contParams);
        root.addView(buttons, buttonsParams);

        setContentView(root);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
