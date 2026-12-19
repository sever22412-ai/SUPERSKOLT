package com.superskolt.app;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import moe.shizuku.api.Shizuku;

public class MainActivity extends Activity {
    private TextView status;
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(40, 80, 40, 40);
        ll.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView tv = new TextView(this);
        tv.setText("SUPERSKOLT\n1) Включи Shizuku\n2) Дай доступ Shizuku\n3) Запусти плавающую панель");
        tv.setTextSize(16);
        tv.setPadding(0, 0, 0, 30);
        ll.addView(tv);

        status = new TextView(this);
        status.setTextSize(14);
        status.setPadding(0, 0, 0, 30);
        ll.addView(status);

        Button b1 = new Button(this);
        b1.setText("1. Разрешить Shizuku");
        b1.setOnClickListener(v -> {
            if (Shizuku.pingBinder()) {
                if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                    Shizuku.requestPermission(0);
                } else {
                    updateStatus("Shizuku: уже разрешено");
                }
            } else {
                updateStatus("Shizuku не запущен! Запусти его по Wi-Fi отладке");
            }
        });
        ll.addView(b1);

        Button b2 = new Button(this);
        b2.setText("2. Запустить панель SUPERSKOLT");
        b2.setOnClickListener(v -> {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } else {
                new Thread(() -> {
                    boolean ok = SkEngine.init(getApplicationContext());
                    handler.post(() -> {
                        if (ok) {
                            startForegroundService(new Intent(this, OverlayService.class));
                            updateStatus("SUPERSKOLT запущен");
                        } else {
                            updateStatus("Ошибка: дай доступ Shizuku или проверь Shizuku");
                        }
                    });
                }).start();
            }
        });
        ll.addView(b2);

        Shizuku.addRequestPermissionResultListener((code, res) -> {
            if (res == PackageManager.PERMISSION_GRANTED) updateStatus("Shizuku: РАЗРЕШЕНО");
            else updateStatus("Shizuku: ОТКАЗАНО");
        });

        setContentView(ll);
        updateStatus(Shizuku.pingBinder() ? "Shizuku работает" : "Shizuku не запущен");
    }

    private void updateStatus(String s) {
        handler.post(() -> status.setText(s));
    }
}
