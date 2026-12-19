package com.superskolt.app;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;

/** Запускает evinject через Shizuku (shell uid) и общается с ним по stdin/stdout. */
public final class SkEngine {

    public interface Listener { void onStatus(String state, String detail); }
    public interface TextCallback { void onText(String text); }

    public static final String BIN = "/data/local/tmp/superskolt_ev";
    public static final String LOG = "/data/local/tmp/superskolt.log";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();

    /** IDLE, STARTING, READY, NO_SHIZUKU, NO_PERMISSION, NO_TOUCHSCREEN, EACCES, NO_SLOTS, WRITE, DEAD */
    public static volatile String state = "IDLE";
    public static volatile String detail = "";
    public static volatile String devPath = "";
    public static volatile String maxInfo = "";

    private static Process proc;
    private static OutputStream stdin;
    private static int generation = 0;

    private SkEngine() {}

    public static void addListener(Listener l) {
        LISTENERS.add(l);
        l.onStatus(state, detail);
    }

    public static void removeListener(Listener l) { LISTENERS.remove(l); }

    private static void set(final String s, final String d) {
        state = s;
        detail = d == null ? "" : d;
        MAIN.post(new Runnable() {
            @Override public void run() {
                for (Listener l : LISTENERS) l.onStatus(state, detail);
            }
        });
    }

    public static boolean isReady() { return "READY".equals(state); }

    /** Запуск/перезапуск движка (в фоне). */
    public static void init(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        IO.execute(new Runnable() {
            @Override public void run() { doInit(app); }
        });
    }

    public static void restart(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        IO.execute(new Runnable() {
            @Override public void run() {
                killEngine();
                doInit(app);
            }
        });
    }

    public static void send(final String line) {
        IO.execute(new Runnable() {
            @Override public void run() {
                try {
                    if (stdin == null) return;
                    stdin.write((line + "\n").getBytes("UTF-8"));
                    stdin.flush();
                } catch (IOException e) {
                    set("DEAD", "запись в evinject: " + e.getMessage());
                }
            }
        });
    }

    public static void shutdown() {
        IO.execute(new Runnable() {
            @Override public void run() { killEngine(); set("IDLE", ""); }
        });
    }

    private static synchronized void killEngine() {
        generation++;
        try { if (stdin != null) { stdin.write("STOP\nQUIT\n".getBytes()); stdin.flush(); } } catch (Throwable ignored) {}
        try { if (proc != null) proc.destroy(); } catch (Throwable ignored) {}
        proc = null;
        stdin = null;
    }

    private static synchronized void doInit(Context ctx) {
        try {
            if (isReady() && proc != null && proc.isAlive()) return;
        } catch (Throwable ignored) {}
        killEngine();
        devPath = "";
        maxInfo = "";

        try {
            if (!Shizuku.pingBinder()) { set("NO_SHIZUKU", "Shizuku не запущен (нет binder)"); return; }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                set("NO_PERMISSION", "нет разрешения Shizuku — нажми «Разрешение Shizuku» в приложении");
                return;
            }
        } catch (Throwable t) {
            set("NO_SHIZUKU", explain(t));
            return;
        }

        set("STARTING", "копирую evinject в /data/local/tmp");
        try {
            try {
                Process k = newProcess(new String[]{"sh", "-c", "pkill -f '[s]uperskolt_ev' 2>/dev/null; sleep 0.2; exit 0"});
                k.waitFor();
            } catch (Throwable ignored) {}

            Process p = newProcess(new String[]{"sh", "-c",
                    "rm -f " + BIN + "; cat > " + BIN + " && chmod 755 " + BIN});
            InputStream in = ctx.getAssets().open("evinject");
            OutputStream o = p.getOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            o.flush();
            o.close();
            in.close();
            String err = readAll(p.getErrorStream());
            int rc = p.waitFor();
            if (rc != 0) { set("DEAD", "копирование evinject rc=" + rc + " " + err); return; }
        } catch (Throwable t) {
            set("DEAD", "копирование: " + explain(t));
            return;
        }

        final int gen;
        try {
            final Process p = newProcess(new String[]{"sh", "-c", "exec " + BIN + " 2>&1"});
            proc = p;
            stdin = p.getOutputStream();
            gen = ++generation;
            Thread t = new Thread(new Runnable() {
                @Override public void run() { readLoop(p, gen); }
            }, "sk-reader");
            t.setDaemon(true);
            t.start();
        } catch (Throwable t) {
            set("DEAD", "запуск: " + explain(t));
            return;
        }

        int waited = 0;
        while ("STARTING".equals(state) && waited < 5000) {
            try { Thread.sleep(50); } catch (InterruptedException e) { break; }
            waited += 50;
        }
        if ("STARTING".equals(state)) set("DEAD", "evinject не ответил за 5 c (см. лог)");
    }

    private static void readLoop(Process p, int gen) {
        String last = "";
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                last = line;
                if (gen != generation) return;
                handleLine(line);
            }
        } catch (IOException ignored) {}
        if (gen != generation) return;
        if ("READY".equals(state) || "STARTING".equals(state)) {
            set("DEAD", "evinject завершился. Последняя строка: " + last);
        }
    }

    private static void handleLine(String line) {
        if (line.startsWith("READY")) {
            devPath = kv(line, "dev");
            maxInfo = kv(line, "max");
            set("READY", line);
        } else if (line.startsWith("ERR ")) {
            String rest = line.substring(4).trim();
            int sp = rest.indexOf(' ');
            String code = sp > 0 ? rest.substring(0, sp) : rest;
            set(code, rest);
        }
    }

    private static String kv(String line, String key) {
        String k = key + "=";
        int i = line.indexOf(k);
        if (i < 0) return "";
        i += k.length();
        int e = line.indexOf(' ', i);
        return e < 0 ? line.substring(i) : line.substring(i, e);
    }

    /** Последние строки /data/local/tmp/superskolt.log. */
    public static void tailLog(final TextCallback cb) {
        new Thread(new Runnable() {
            @Override public void run() {
                String out;
                try {
                    Process p = newProcess(new String[]{"sh", "-c", "tail -n 40 " + LOG + " 2>&1"});
                    out = readAll(p.getInputStream());
                    p.waitFor();
                    if (out.trim().isEmpty()) out = "(лог пуст или ещё не создан)";
                } catch (Throwable t) {
                    out = "лог: " + explain(t);
                }
                final String res = out;
                MAIN.post(new Runnable() {
                    @Override public void run() { cb.onText(res); }
                });
            }
        }).start();
    }

    // ---------------------------------------------------------------- Shizuku

    /** Shizuku 13.x: newProcess приватный, вызываем рефлексией; запасной путь — напрямую через IShizukuService. */
    private static Process newProcess(String[] cmd) throws Exception {
        Throwable first;
        try {
            Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
            m.setAccessible(true);
            return (Process) m.invoke(null, cmd, null, null);
        } catch (InvocationTargetException e) {
            Throwable c = e.getCause() == null ? e : e.getCause();
            if (c instanceof Exception) throw (Exception) c;
            throw new Exception(c);
        } catch (Throwable t) {
            first = t;
        }
        try {
            return viaBinder(cmd);
        } catch (Throwable t2) {
            throw new Exception("newProcess недоступен: " + explain(first) + " | binder: " + explain(t2));
        }
    }

    private static Process viaBinder(String[] cmd) throws Exception {
        IBinder b = Shizuku.getBinder();
        if (b == null) throw new IllegalStateException("Shizuku binder == null");
        Class<?> stub = Class.forName("moe.shizuku.server.IShizukuService$Stub");
        Object svc = stub.getMethod("asInterface", IBinder.class).invoke(null, b);
        Class<?> iface = Class.forName("moe.shizuku.server.IShizukuService");
        Object remote = iface.getMethod("newProcess", String[].class, String[].class, String.class).invoke(svc, cmd, null, null);
        Class<?> rp = Class.forName("rikka.shizuku.ShizukuRemoteProcess");
        for (Constructor<?> c : rp.getDeclaredConstructors()) {
            Class<?>[] pt = c.getParameterTypes();
            if (pt.length == 1 && pt[0].isInstance(remote)) {
                c.setAccessible(true);
                return (Process) c.newInstance(remote);
            }
        }
        throw new NoSuchMethodException("ShizukuRemoteProcess(IRemoteProcess)");
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        return bo.toString("UTF-8");
    }

    static String explain(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null) c = c.getCause();
        return c.getClass().getSimpleName() + ": " + c.getMessage();
    }
}
