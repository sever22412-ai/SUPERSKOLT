package com.superskolt.app;

import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class OverlayService extends Service implements SkEngine.Listener, DisplayManager.DisplayListener {

    private static final int C_PANEL = 0xEE12161B;
    private static final int C_BTN = 0xFF2F3640;
    private static final int C_ON = 0xFF1565C0;
    private static final int C_GO = 0xFF1E8E3E;
    private static final int C_STOP = 0xFFC62828;
    private static final int C_WARN = 0xFFEF6C00;

    private WindowManager wm;
    private DisplayManager dm;
    private SharedPreferences sp;

    private LinearLayout panel;
    private WindowManager.LayoutParams panelLp;
    private boolean panelShown;
    private TextView tvStatus, btnF, btnC, btnF0, btnTest, btnY, btnStart, btnMinus, btnPlus, tvSpeed;
    private Marker mkF, mkC;

    private boolean running, fireOn = true, yinv, calF, calC;
    private int speed = 120;
    private int rot, sw = 1, sh = 1, lastRot = -1;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int startId) { return START_NOT_STICKY; }

    @Override public void onCreate() {
        super.onCreate();
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Нет разрешения на показ поверх других окон", Toast.LENGTH_LONG).show();
            stopSelf();
            return;
        }
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        sp = getSharedPreferences("sk2", MODE_PRIVATE);
        speed = sp.getInt("speed", 120);
        yinv = sp.getBoolean("yinv", false);
        fireOn = sp.getBoolean("fire", true);
        readDisplay();
        lastRot = rot;

        buildPanel();
        mkF = new Marker("f", "F", 0xCCE53935);
        mkC = new Marker("c", "C", 0xCC1E88E5);
        dm.registerDisplayListener(this, null);
        SkEngine.addListener(this);
        if (!SkEngine.isReady()) SkEngine.init(getApplicationContext());
        refreshButtons();
        updateStatus();
    }

    @Override public void onDestroy() {
        try { SkEngine.send("STOP"); } catch (Throwable ignored) {}
        running = false;
        SkEngine.removeListener(this);
        if (dm != null) dm.unregisterDisplayListener(this);
        if (mkF != null) mkF.hide();
        if (mkC != null) mkC.hide();
        if (panelShown && wm != null) {
            try { wm.removeView(panel); } catch (Throwable ignored) {}
            panelShown = false;
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------ геометрия

    private void readDisplay() {
        Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
        DisplayMetrics m = new DisplayMetrics();
        d.getRealMetrics(m);
        sw = m.widthPixels;
        sh = m.heightPixels;
        rot = d.getRotation();
    }

    private String ok() { return (rot == 1 || rot == 3) ? "L" : "P"; }

    private float def(String name, boolean land) {
        switch (name) {
            case "fx": return land ? 0.88f : 0.80f;
            case "fy": return land ? 0.60f : 0.70f;
            case "cx": return land ? 0.72f : 0.50f;
            default:   return land ? 0.35f : 0.40f;
        }
    }

    private float frac(String name) { return sp.getFloat(name + "_" + ok(), def(name, "L".equals(ok()))); }

    private int px(String name, int dimension) { return Math.round(frac(name) * dimension); }

    private void sendGeometry() {
        readDisplay();
        SkEngine.send("SCR " + sw + " " + sh + " " + rot);
        SkEngine.send("F " + px("fx", sw) + " " + px("fy", sh));
        SkEngine.send("C " + px("cx", sw) + " " + px("cy", sh));
        SkEngine.send("SPD " + speed);
        SkEngine.send("YINV " + (yinv ? 1 : 0));
        SkEngine.send("FIRE " + (fireOn ? 1 : 0));
        updateStatus();
    }

    // ------------------------------------------------------------ UI

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void setBg(View v, int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        v.setBackground(g);
    }

    private TextView btn(String text, int minWidthDp) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(48));
        b.setMinWidth(dp(minWidthDp));
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        setBg(b, C_BTN, 10);
        return b;
    }

    private LinearLayout.LayoutParams lpm() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.setMargins(dp(3), dp(3), dp(3), dp(3));
        return p;
    }

    private WindowManager.LayoutParams overlayLp(int w, int h, int extraFlags) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, h,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | extraFlags,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        if (Build.VERSION.SDK_INT >= 30) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        } else if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        return lp;
    }

    private void buildPanel() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(8), dp(8), dp(8), dp(8));
        setBg(panel, C_PANEL, 14);

        // --- верхняя строка: ручка, статус, закрыть
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView handle = btn("⠿", 48);
        handle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        top.addView(handle, lpm());

        tvStatus = new TextView(this);
        tvStatus.setTextColor(0xFFE0E0E0);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvStatus.setTypeface(Typeface.MONOSPACE);
        tvStatus.setMaxWidth(dp(300));
        tvStatus.setMaxLines(5);
        tvStatus.setPadding(dp(6), dp(2), dp(6), dp(2));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        top.addView(tvStatus, sl);

        TextView btnX = btn("X", 48);
        setBg(btnX, C_STOP, 10);
        top.addView(btnX, lpm());
        panel.addView(top);

        // --- ряд 1: калибровка / тест
        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        btnF = btn("F", 56);
        btnC = btn("C", 56);
        btnF0 = btn("F0", 56);
        btnTest = btn("ТЕСТ", 72);
        btnY = btn("Y-ИНВ", 84);
        r1.addView(btnF, lpm());
        r1.addView(btnC, lpm());
        r1.addView(btnF0, lpm());
        r1.addView(btnTest, lpm());
        r1.addView(btnY, lpm());
        panel.addView(r1);

        // --- ряд 2: старт и скорость
        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.setGravity(Gravity.CENTER_VERTICAL);
        btnStart = btn("СТАРТ", 120);
        btnMinus = btn("−", 56);
        btnPlus = btn("+", 56);
        tvSpeed = new TextView(this);
        tvSpeed.setTextColor(0xFFFFFFFF);
        tvSpeed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        tvSpeed.setTypeface(Typeface.DEFAULT_BOLD);
        tvSpeed.setGravity(Gravity.CENTER);
        tvSpeed.setMinWidth(dp(64));
        r2.addView(btnStart, lpm());
        r2.addView(btnMinus, lpm());
        r2.addView(tvSpeed, lpm());
        r2.addView(btnPlus, lpm());
        panel.addView(r2);

        // --- перетаскивание за ⠿
        final float[] st = new float[4];
        handle.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        st[0] = e.getRawX(); st[1] = e.getRawY();
                        st[2] = panelLp.x; st[3] = panelLp.y;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        panelLp.x = (int) (st[2] + e.getRawX() - st[0]);
                        panelLp.y = (int) (st[3] + e.getRawY() - st[1]);
                        wm.updateViewLayout(panel, panelLp);
                        return true;
                    default:
                        return true;
                }
            }
        });

        btnX.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stopSelf(); }
        });
        tvStatus.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!SkEngine.isReady()) SkEngine.restart(getApplicationContext());
                SkEngine.tailLog(new SkEngine.TextCallback() {
                    @Override public void onText(String t) {
                        Toast.makeText(OverlayService.this, t.length() > 700 ? t.substring(t.length() - 700) : t, Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
        btnF.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleCal(true); }
        });
        btnC.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleCal(false); }
        });
        btnF0.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                fireOn = !fireOn;
                sp.edit().putBoolean("fire", fireOn).apply();
                SkEngine.send("FIRE " + (fireOn ? 1 : 0));
                toast(fireOn ? "Огонь (F) включён" : "F0: огонь выключен, только спуск камеры");
                refreshButtons();
            }
        });
        btnTest.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (running) { toast("Сначала СТОП"); return; }
                if (!SkEngine.isReady()) { toast("Движок не готов: " + SkEngine.state); return; }
                stopCal();
                sendGeometry();
                SkEngine.send("SWEEP");
            }
        });
        btnY.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                yinv = !yinv;
                sp.edit().putBoolean("yinv", yinv).apply();
                SkEngine.send("YINV " + (yinv ? 1 : 0));
                refreshButtons();
            }
        });
        btnStart.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleRun(); }
        });
        btnMinus.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { changeSpeed(-10); }
        });
        btnPlus.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { changeSpeed(10); }
        });
        btnMinus.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { changeSpeed(-50); return true; }
        });
        btnPlus.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { changeSpeed(50); return true; }
        });

        panelLp = overlayLp(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
        panelLp.x = dp(24);
        panelLp.y = dp(24);
        wm.addView(panel, panelLp);
        panelShown = true;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private void changeSpeed(int d) {
        speed = Math.max(10, Math.min(800, speed + d));
        sp.edit().putInt("speed", speed).apply();
        SkEngine.send("SPD " + speed);
        refreshButtons();
        updateStatus();
    }

    private void toggleCal(boolean isF) {
        if (running) { running = false; SkEngine.send("STOP"); }
        if (isF) {
            calF = !calF;
            if (calF) calC = false;
        } else {
            calC = !calC;
            if (calC) calF = false;
        }
        applyMarkers();
        sendGeometry();
        refreshButtons();
    }

    private void stopCal() {
        if (calF || calC) {
            calF = false;
            calC = false;
            applyMarkers();
            refreshButtons();
        }
    }

    private void applyMarkers() {
        if (calF) mkF.show(); else mkF.hide();
        if (calC) mkC.show(); else mkC.hide();
    }

    private void toggleRun() {
        if (running) {
            running = false;
            SkEngine.send("STOP");
        } else {
            if (!SkEngine.isReady()) {
                toast("Движок не готов: " + SkEngine.state);
                SkEngine.restart(getApplicationContext());
                return;
            }
            stopCal();
            sendGeometry();
            SkEngine.send("CONT");
            running = true;
        }
        refreshButtons();
    }

    private void refreshButtons() {
        if (btnStart == null) return;
        btnStart.setText(running ? "СТОП" : "СТАРТ");
        setBg(btnStart, running ? C_STOP : C_GO, 10);
        setBg(btnF, calF ? C_ON : C_BTN, 10);
        setBg(btnC, calC ? C_ON : C_BTN, 10);
        setBg(btnF0, fireOn ? C_BTN : C_WARN, 10);
        btnY.setText(yinv ? "Y-ИНВ ✓" : "Y-ИНВ");
        setBg(btnY, yinv ? C_ON : C_BTN, 10);
        tvSpeed.setText(String.valueOf(speed));
    }

    private void updateStatus() {
        if (tvStatus == null) return;
        String st = SkEngine.state;
        String d = SkEngine.detail;
        StringBuilder b = new StringBuilder("SK: ").append(st);
        if ("READY".equals(st)) {
            b.append(" (max ").append(SkEngine.maxInfo).append(")");
        } else if (d != null && !d.isEmpty()) {
            b.append(" — ").append(d.length() > 80 ? d.substring(0, 80) + "…" : d);
        }
        b.append("\nTOUCH: ").append(SkEngine.devPath.isEmpty() ? "—" : SkEngine.devPath);
        b.append("\nF ").append(px("fx", sw)).append(',').append(px("fy", sh));
        b.append("  C ").append(px("cx", sw)).append(',').append(px("cy", sh));
        b.append("  V").append(speed);
        b.append("\n").append(sw).append('x').append(sh).append(" rot").append(rot);
        if (!fireOn) b.append("  F0");
        if (yinv) b.append("  Y-INV");
        tvStatus.setText(b.toString());
    }

    @Override public void onStatus(String state, String detail) {
        if (running && !"READY".equals(state)) running = false;
        refreshButtons();
        updateStatus();
    }

    // ------------------------------------------------------------ смена ориентации

    @Override public void onDisplayAdded(int id) {}
    @Override public void onDisplayRemoved(int id) {}

    @Override public void onDisplayChanged(int id) {
        if (id != Display.DEFAULT_DISPLAY || dm == null) return;
        readDisplay();
        if (rot != lastRot) {
            lastRot = rot;
            if (running) { running = false; SkEngine.send("STOP"); }
            panelLp.x = dp(24);
            panelLp.y = dp(24);
            if (panelShown) wm.updateViewLayout(panel, panelLp);
            if (mkF != null) mkF.place();
            if (mkC != null) mkC.place();
            sendGeometry();
            refreshButtons();
        }
        updateStatus();
    }

    // ------------------------------------------------------------ маркеры F / C

    private class Marker {
        final String key;
        final TextView v;
        final WindowManager.LayoutParams lp;
        final int size = dp(56);
        boolean shown;

        Marker(String key, String label, int color) {
            this.key = key;
            v = new TextView(OverlayService.this);
            v.setText(label);
            v.setTextColor(0xFFFFFFFF);
            v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
            v.setTypeface(Typeface.DEFAULT_BOLD);
            v.setGravity(Gravity.CENTER);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(color);
            g.setStroke(dp(2), 0xFFFFFFFF);
            v.setBackground(g);
            lp = overlayLp(size, size, 0);
            v.setOnTouchListener(new View.OnTouchListener() {
                @Override public boolean onTouch(View view, MotionEvent e) {
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                        case MotionEvent.ACTION_MOVE: {
                            float x = Math.max(0, Math.min(sw - 1, e.getRawX()));
                            float y = Math.max(0, Math.min(sh - 1, e.getRawY()));
                            lp.x = Math.round(x) - size / 2;
                            lp.y = Math.round(y) - size / 2;
                            wm.updateViewLayout(v, lp);
                            sp.edit().putFloat(Marker.this.key + "x_" + ok(), x / sw)
                                    .putFloat(Marker.this.key + "y_" + ok(), y / sh).apply();
                            updateStatus();
                            return true;
                        }
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            sendGeometry();
                            return true;
                        default:
                            return true;
                    }
                }
            });
        }

        void place() {
            lp.x = px(key + "x", sw) - size / 2;
            lp.y = px(key + "y", sh) - size / 2;
            if (shown) wm.updateViewLayout(v, lp);
        }

        void show() {
            place();
            if (!shown) {
                wm.addView(v, lp);
                shown = true;
            }
        }

        void hide() {
            if (shown) {
                try { wm.removeView(v); } catch (Throwable ignored) {}
                shown = false;
            }
        }
    }
}
