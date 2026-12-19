package com.superskolt.app;

import android.content.Context;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import rikka.shizuku.Shizuku;

public class SkEngine {
    private static Process proc;
    private static OutputStream os;
    private static volatile boolean ready = false;

    private static Process newProcessReflect(String[] cmd, String[] env, String dir) throws Exception {
        Method m = Shizuku.class.getDeclaredMethod(
                "newProcess",
                String[].class,
                String[].class,
                String.class
        );
        m.setAccessible(true);
        return (Process) m.invoke(null, cmd, env, dir);
    }

    public static synchronized boolean init(Context ctx) {
        if (ready && proc != null) return true;
        try {
            if (!Shizuku.pingBinder()) return false;

            // 1) Копируем бинарник evinject в /data/local/tmp
            Process cp = newProcessReflect(
                new String[]{"sh", "-c", "cat > /data/local/tmp/superskolt_ev && chmod 755 /data/local/tmp/superskolt_ev"},
                null, null
            );
            InputStream in = ctx.getAssets().open("evinject");
            OutputStream cout = cp.getOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) cout.write(buf, 0, n);
            cout.flush();
            cout.close();
            in.close();
            cp.waitFor();

            // 2) Запускаем бинарник
            proc = newProcessReflect(
                new String[]{"/data/local/tmp/superskolt_ev"},
                null, null
            );
            os = proc.getOutputStream();
            ready = true;

            new Thread(() -> {
                try {
                    InputStream is = proc.getInputStream();
                    byte[] b = new byte[1024];
                    while (is.read(b) >= 0) {}
                } catch (Exception ignored) {}
            }).start();

            return true;
        } catch (Exception e) {
            ready = false;
            return false;
        }
    }

    public static synchronized void send(String cmd) {
        if (!ready || os == null) return;
        try {
            os.write((cmd + "\n").getBytes());
            os.flush();
        } catch (Exception ignored) {}
    }

    public static boolean isReady() { return ready; }
}
