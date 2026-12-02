package com.xj.winemu.framegen;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;

/**
 * Minimal root shell runner that, unlike the overlay's fire-and-forget helper, captures the
 * output. Spawns {@code su}, feeds the script on stdin, merges stderr into stdout, waits with a
 * timeout (the first call may sit on the root-grant prompt) and never throws.
 *
 * <p>Pure Java; the {@code su} binary name is overridable so it can be tested off-device.
 */
public final class BhGsfgRoot {

    public static final class Out {
        public final int code;          // process exit code, -1 when it could not run, -2 on timeout
        public final String text;
        public final boolean timedOut;

        Out(int code, String text, boolean timedOut) {
            this.code = code;
            this.text = text == null ? "" : text;
            this.timedOut = timedOut;
        }

        public boolean ok() { return code == 0; }

        @Override public String toString() { return "exit=" + code + (timedOut ? " (timeout)" : ""); }
    }

    /** Overridable for tests. */
    static volatile String su = "su";

    private static final int MAX_CHARS = 400000;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private BhGsfgRoot() {}

    /** True when a root shell can be obtained (may show the grant prompt, so allow time). */
    public static boolean available() {
        return exec("id", 30000L).code == 0;
    }

    public static Out exec(String script, long timeoutMs) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(su);
            pb.redirectErrorStream(true);
            p = pb.start();
            OutputStream os = p.getOutputStream();
            os.write((script + "\nexit\n").getBytes(UTF8));
            os.flush();
            os.close();

            final Process proc = p;
            final StringBuilder sb = new StringBuilder();
            Thread reader = new Thread(new Runnable() {
                @Override public void run() {
                    InputStream in = proc.getInputStream();
                    byte[] buf = new byte[8192];
                    try {
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            synchronized (sb) {
                                if (sb.length() < MAX_CHARS) sb.append(new String(buf, 0, n, UTF8));
                            }
                        }
                    } catch (IOException ignored) {
                    }
                }
            }, "BhGsfgRootReader");
            reader.setDaemon(true);
            reader.start();

            long deadline = System.currentTimeMillis() + Math.max(1000L, timeoutMs);
            int code = Integer.MIN_VALUE;
            while (System.currentTimeMillis() < deadline) {
                try {
                    code = p.exitValue();
                    break;
                } catch (IllegalThreadStateException stillRunning) {
                    try { Thread.sleep(50L); } catch (InterruptedException e) { break; }
                }
            }
            boolean timedOut = code == Integer.MIN_VALUE;
            if (timedOut) {
                p.destroy();
                code = -2;
            }
            try { reader.join(2000L); } catch (InterruptedException ignored) {}
            String text;
            synchronized (sb) { text = sb.toString(); }
            return new Out(code, text, timedOut);
        } catch (Throwable t) {
            return new Out(-1, "su failed: " + t, false);
        } finally {
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) {}
            }
        }
    }
}
