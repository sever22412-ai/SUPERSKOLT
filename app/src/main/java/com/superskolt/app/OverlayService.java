package com.superskolt.app;

import android.app.*;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.*;
import android.widget.*;

public class OverlayService extends Service {
    private WindowManager wm;
    private View panel;
    private View calView;
    private Button startBtn;
    private TextView speedText;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private int fireX = 0, fireY = 0;
    private int camX = 1700, camY = 420;
    private int speed = 120;
    private final int pullDist = 650;

    @Override public void onCreate() {
        super.onCreate();
        String chId = "sk_ch";
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(chId, "SUPERSKOLT", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.createNotificationChannel(ch);
            Notification n = new Notification.Builder(this, chId)
                    .setContentTitle("SUPERSKOLT").setContentText("Панель активна")
                    .setSmallIcon(android.R.drawable.ic_menu_compass).build();
            startForeground(1, n);
        }
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(Color.parseColor("#CC000000"));
        root.setPadding(6, 2, 6, 2);
        root.setGravity(Gravity.CENTER_VERTICAL);

        TextView drag = new TextView(this);
        drag.setText(" ⠿ ");
        drag.setTextColor(Color.WHITE);
        drag.setTextSize(18);
        root.addView(drag);

        Button fBtn = makeBtn("F", "#555555");
        fBtn.setOnClickListener(v -> showCalibration(true));
        root.addView(fBtn);

        Button f0Btn = makeBtn("F0", "#444444");
        f0Btn.setOnClickListener(v -> {
            fireX = 0; fireY = 0;
            Toast.makeText(this, "F0: без авто-выстрела (только спуск)", Toast.LENGTH_SHORT).show();
        });
        root.addView(f0Btn);

        Button cBtn = makeBtn("C", "#555555");
        cBtn.setOnClickListener(v -> showCalibration(false));
        root.addView(cBtn);

        startBtn = makeBtn("СТАРТ", "#0066CC");
        startBtn.setOnClickListener(v -> toggleStart());
        root.addView(startBtn);

        Button minus = makeBtn("-", "#333333");
        minus.setOnClickListener(v -> { speed = Math.max(30, speed - 20); updateSpeedText(); });
        root.addView(minus);

        speedText = new TextView(this);
        speedText.setTextColor(Color.WHITE);
        speedText.setTextSize(11);
        speedText.setPadding(6, 0, 6, 0);
        root.addView(speedText);
        updateSpeedText();

        Button plus = makeBtn("+", "#333333");
        plus.setOnClickListener(v -> { speed += 20; updateSpeedText(); });
        root.addView(plus);

        Button exit = makeBtn("X", "#880000");
        exit.setOnClickListener(v -> {
            SkEngine.send("STOP");
            stopSelf();
        });
        root.addView(exit);

        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 80; lp.y = 80;

        drag.setOnTouchListener(new View.OnTouchListener() {
            int sx, sy; float tx, ty;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN: sx = lp.x; sy = lp.y; tx = e.getRawX(); ty = e.getRawY(); return true;
                    case MotionEvent.ACTION_MOVE:
                        lp.x = sx + (int)(e.getRawX() - tx);
                        lp.y = sy + (int)(e.getRawY() - ty);
                        wm.updateViewLayout(root, lp);
                        return true;
                }
                return false;
            }
        });

        panel = root;
        wm.addView(panel, lp);
    }

    private boolean running = false;

    private void toggleStart() {
        if (!SkEngine.isReady()) {
            Toast.makeText(this, "Shizuku не готов", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!running) {
            int rot = getRot();
            SkEngine.send("CONT " + fireX + " " + fireY + " " + camX + " " + camY + " " + pullDist + " " + speed + " " + rot);
            running = true;
            startBtn.setText("СТОП");
            startBtn.setBackgroundColor(Color.parseColor("#CC0000"));
        } else {
            SkEngine.send("STOP");
            running = false;
            startBtn.setText("СТАРТ");
            startBtn.setBackgroundColor(Color.parseColor("#0066CC"));
        }
    }

    private int getRot() {
        return wm.getDefaultDisplay().getRotation();
    }

    private Button makeBtn(String txt, String color) {
        Button b = new Button(this);
        b.setText(txt);
        b.setTextColor(Color.WHITE);
        b.setTextSize(11);
        b.setBackgroundColor(Color.parseColor(color));
        b.setPadding(4, 2, 4, 2);
        b.setMinimumWidth(0); b.setMinWidth(0);
        b.setMinimumHeight(0); b.setMinHeight(0);
        return b;
    }

    private void updateSpeedText() {
        if (speedText != null) speedText.setText(" " + speed + " ");
    }

    private void showCalibration(boolean forFire) {
        if (calView != null) { wm.removeView(calView); calView = null; }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#AA000000"));
        root.setPadding(12, 12, 12, 12);
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView marker = new TextView(this);
        marker.setText(forFire ? " ✛ ВЫСТРЕЛ\n(тащи на кнопку огня)" : " ✛ КАМЕРА\n(тащи на зону обзора)");
        marker.setTextColor(Color.WHITE);
        marker.setTextSize(13);
        marker.setGravity(Gravity.CENTER);
        marker.setBackgroundColor(forFire ? Color.parseColor("#CC8800") : Color.parseColor("#0088CC"));
        marker.setPadding(18, 18, 18, 18);
        root.addView(marker);

        TextView coords = new TextView(this);
        coords.setTextColor(Color.WHITE);
        coords.setTextSize(11);
        coords.setPadding(0, 6, 0, 6);
        root.addView(coords);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);

        Button save = new Button(this); save.setText("СОХРАНИТЬ"); save.setTextSize(11); row.addView(save);
        Button cancel = new Button(this); cancel.setText("ОТМЕНА"); cancel.setTextSize(11); row.addView(cancel);
        root.addView(row);

        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 800; lp.y = 250;

        View.OnTouchListener dragListener = new View.OnTouchListener() {
            float tx, ty; int sx, sy;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN: sx = lp.x; sy = lp.y; tx = e.getRawX(); ty = e.getRawY(); return true;
                    case MotionEvent.ACTION_MOVE:
                        lp.x = sx + (int)(e.getRawX() - tx);
                        lp.y = sy + (int)(e.getRawY() - ty);
                        wm.updateViewLayout(root, lp);
                        updateCoords(marker, coords);
                        return true;
                }
                return false;
            }
        };
        marker.setOnTouchListener(dragListener);
        root.setOnTouchListener(dragListener);

        save.setOnClickListener(v -> {
            int[] loc = new int[2];
            marker.getLocationOnScreen(loc);
            int cx = loc[0] + marker.getWidth() / 2;
            int cy = loc[1] + marker.getHeight() / 2;
            if (forFire) { fireX = cx; fireY = cy; Toast.makeText(this, "F: " + cx + "," + cy, Toast.LENGTH_SHORT).show(); }
            else { camX = cx; camY = cy; Toast.makeText(this, "C: " + cx + "," + cy, Toast.LENGTH_SHORT).show(); }
            wm.removeView(root);
            calView = null;
        });

        cancel.setOnClickListener(v -> { wm.removeView(root); calView = null; });

        calView = root;
        wm.addView(calView, lp);
        handler.post(() -> updateCoords(marker, coords));
    }

    private void updateCoords(View marker, TextView coords) {
        int[] loc = new int[2];
        marker.getLocationOnScreen(loc);
        int cx = loc[0] + marker.getWidth() / 2;
        int cy = loc[1] + marker.getHeight() / 2;
        coords.setText("X: " + cx + "   Y: " + cy);
    }

    @Override public void onDestroy() {
        SkEngine.send("STOP");
        if (calView != null) wm.removeView(calView);
        if (panel != null) wm.removeView(panel);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent i) { return null; }
}
