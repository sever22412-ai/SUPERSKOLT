package com.superskolt.app;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import rikka.shizuku.Shizuku;

public class MainActivity extends Activity implements SkEngine.Listener {

    private TextView tvInfo, tvLog;

    private final Shizuku.OnRequestPermissionResultListener permL = new Shizuku.OnRequestPermissionResultListener() {
        @Override public void onRequestPermissionResult(int requestCode, int grantResult) { refresh(); }
    };
    private final Shizuku.OnBinderReceivedListener recvL = new Shizuku.OnBinderReceivedListener() {
        @Override public void onBinderReceived() { refresh(); }
    };
    private final Shizuku.OnBinderDeadListener deadL = new Shizuku.OnBinderDeadListener() {
        @Override public void onBinderDead() { refresh(); }
    };

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setMinHeight(dp(52));
        b.setOnClickListener(l);
        return b;
    }

    @Override protected void onCreate(Bundle s) {
        super.onCreate(s);
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(16));
        sv.addView(root);

        TextView title = new TextView(this);
        title.setText("SUPERSKOLT 2");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        root.addView(title);

        tvInfo = new TextView(this);
        tvInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tvInfo.setPadding(0, dp(8), 0, dp(8));
        root.addView(tvInfo);

        root.addView(button("1. Разрешение Shizuku", new View.OnClickListener() {
            @Override public void onClick(View v) { askShizuku(); }
        }));
        root.addView(button("2. Разрешение «поверх окон»", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
            }
        }));
        root.addView(button("3. ЗАПУСК панели", new View.OnClickListener() {
            @Override public void onClick(View v) { launchPanel(); }
        }));
        root.addView(button("Перезапуск движка", new View.OnClickListener() {
            @Override public void onClick(View v) { SkEngine.restart(getApplicationContext()); }
        }));
        root.addView(button("Показать лог evinject", new View.OnClickListener() {
            @Override public void onClick(View v) {
                SkEngine.tailLog(new SkEngine.TextCallback() {
                    @Override public void onText(String t) { tvLog.setText(t); }
                });
            }
        }));
        root.addView(button("Остановить всё", new View.OnClickListener() {
            @Override public void onClick(View v) {
                stopService(new Intent(MainActivity.this, OverlayService.class));
                SkEngine.shutdown();
            }
        }));

        tvLog = new TextView(this);
        tvLog.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvLog.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvLog.setPadding(0, dp(12), 0, 0);
        tvLog.setTextIsSelectable(true);
        root.addView(tvLog);

        setContentView(sv);

        try {
            Shizuku.addBinderReceivedListenerSticky(recvL);
            Shizuku.addBinderDeadListener(deadL);
            Shizuku.addRequestPermissionResultListener(permL);
        } catch (Throwable ignored) {}
        SkEngine.addListener(this);
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override protected void onDestroy() {
        try {
            Shizuku.removeBinderReceivedListener(recvL);
            Shizuku.removeBinderDeadListener(deadL);
            Shizuku.removeRequestPermissionResultListener(permL);
        } catch (Throwable ignored) {}
        SkEngine.removeListener(this);
        super.onDestroy();
    }

    @Override public void onStatus(String state, String detail) { refresh(); }

    private boolean shizukuOk() {
        try {
            return Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private void refresh() {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                boolean ping = false, perm = false;
                try {
                    ping = Shizuku.pingBinder();
                    if (ping) perm = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
                } catch (Throwable ignored) {}
                StringBuilder b = new StringBuilder();
                b.append("Shizuku: ").append(ping ? "запущен" : "НЕ запущен");
                b.append("\nРазрешение Shizuku: ").append(perm ? "есть" : "нет");
                b.append("\nПоверх окон: ").append(Settings.canDrawOverlays(MainActivity.this) ? "есть" : "нет");
                b.append("\nSK: ").append(SkEngine.state);
                if (!SkEngine.detail.isEmpty()) b.append("\n").append(SkEngine.detail);
                tvInfo.setText(b.toString());
            }
        });
    }

    private void askShizuku() {
        try {
            if (!Shizuku.pingBinder()) {
                Toast.makeText(this, "Сначала запусти Shizuku (adb по Wi-Fi)", Toast.LENGTH_LONG).show();
                return;
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Разрешение уже есть", Toast.LENGTH_SHORT).show();
                return;
            }
            if (Shizuku.shouldShowRequestPermissionRationale()) {
                Toast.makeText(this, "Отклонено навсегда: Shizuku → приложения → SUPERSKOLT 2 → разрешить", Toast.LENGTH_LONG).show();
                return;
            }
            Shizuku.requestPermission(100);
        } catch (Throwable t) {
            Toast.makeText(this, SkEngine.explain(t), Toast.LENGTH_LONG).show();
        }
    }

    private void launchPanel() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Нужно разрешение «поверх окон» (кнопка 2)", Toast.LENGTH_LONG).show();
            return;
        }
        if (!shizukuOk()) {
            Toast.makeText(this, "Нужен запущенный Shizuku и разрешение (кнопка 1)", Toast.LENGTH_LONG).show();
            return;
        }
        SkEngine.init(getApplicationContext());
        startService(new Intent(this, OverlayService.class));
        moveTaskToBack(true);
    }
}
