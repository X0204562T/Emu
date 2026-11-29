package com.xj.winemu.framegen;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * Finds the control file the GameScope engine mmaps, by looking at the Wine /
 * game processes that belong to this app (same uid, so /proc is readable).
 *
 * <ol>
 *   <li>Primary: the process environment carries
 *       {@code GAMESCOPE_CONTROL_PATH=<file>} (that is exactly what the engine
 *       reads).</li>
 *   <li>Fallback: the process loads a GameScope ICD ({@code VK_ICD_FILENAMES}
 *       mentions GameScope) but exports no control path; then look in
 *       {@code /proc/PID/maps} for a tiny MAP_SHARED file mapping outside the
 *       system partitions (the engine maps its control file read-only+shared).</li>
 * </ol>
 *
 * <p>Pure Java; the proc root is a parameter so it can be tested with a fake tree.
 */
public final class BhGsfgProcScan {

    public static final String CONTROL_ENV = "GAMESCOPE_CONTROL_PATH";

    public static final class Target {
        public final int pid;
        public final String controlPath;
        /** "env" or "maps". */
        public final String how;
        public final String driverPath; // GAMESCOPE_DRIVER_PATH when present (diagnostics)

        Target(int pid, String controlPath, String how, String driverPath) {
            this.pid = pid;
            this.controlPath = controlPath;
            this.how = how;
            this.driverPath = driverPath;
        }

        @Override public String toString() {
            return "pid=" + pid + " via=" + how + " control=" + controlPath
                    + (driverPath != null ? " driver=" + driverPath : "");
        }
    }

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int ENV_LIMIT  = 1 << 20;
    private static final int MAPS_LIMIT = 4 << 20;

    private BhGsfgProcScan() {}

    public static List<Target> find(File procRoot) {
        List<Target> out = new ArrayList<Target>();
        File[] kids = procRoot == null ? null : procRoot.listFiles();
        if (kids == null) return out;
        for (File dir : kids) {
            int pid = parsePid(dir.getName());
            if (pid <= 0) continue;
            byte[] env = readLimited(new File(dir, "environ"), ENV_LIMIT);
            if (env == null || env.length == 0) continue;

            String driver = envValue(env, "GAMESCOPE_DRIVER_PATH");
            String ctl = envValue(env, CONTROL_ENV);
            if (ctl != null && ctl.length() > 0) {
                out.add(new Target(pid, ctl, "env", driver));
                continue;
            }
            String icd = envValue(env, "VK_ICD_FILENAMES");
            if (icd != null && icd.indexOf("GameScope") >= 0) {
                String viaMaps = controlFromMaps(new File(dir, "maps"));
                if (viaMaps != null) out.add(new Target(pid, viaMaps, "maps", driver));
            }
        }
        return out;
    }

    /** Value of KEY in a NUL-separated environ blob, or null. */
    public static String envValue(byte[] environ, String key) {
        if (environ == null) return null;
        byte[] k = (key + "=").getBytes(UTF8);
        int i = 0;
        while (i < environ.length) {
            int j = i;
            while (j < environ.length && environ[j] != 0) j++;
            if (j - i >= k.length && startsWith(environ, i, k)) {
                return new String(environ, i + k.length, j - i - k.length, UTF8);
            }
            i = j + 1;
        }
        return null;
    }

    /** First small shared file mapping outside system dirs; null if none / ambiguous. */
    static String controlFromMaps(File maps) {
        byte[] raw = readLimited(maps, MAPS_LIMIT);
        if (raw == null) return null;
        String[] lines = new String(raw, UTF8).split("\n");
        String found = null;
        for (String ln : lines) {
            // addr-range perms offset dev inode [path]
            String[] t = ln.trim().split("\\s+", 6);
            if (t.length < 6) continue;
            String perms = t[1];
            String path = t[5];
            if (perms.length() < 4 || perms.charAt(3) != 's') continue;
            if (!path.startsWith("/") || path.endsWith("(deleted)")) continue;
            if (path.startsWith("/dev/") || path.startsWith("/system/") || path.startsWith("/vendor/")
                    || path.startsWith("/apex/") || path.startsWith("/proc/") || path.startsWith("/sys/")
                    || path.startsWith("/product/") || path.startsWith("/system_ext/")) continue;
            long span;
            try {
                String[] r = t[0].split("-");
                span = Long.parseLong(r[1], 16) - Long.parseLong(r[0], 16);
            } catch (RuntimeException e) {
                continue;
            }
            if (span > 0x1000) continue;
            File f = new File(path);
            long len = f.length();
            if (len <= 0 || len > 64) continue;
            if (found != null && !found.equals(path)) return null; // ambiguous
            found = path;
        }
        return found;
    }

    private static boolean startsWith(byte[] a, int off, byte[] p) {
        if (a.length - off < p.length) return false;
        for (int i = 0; i < p.length; i++) if (a[off + i] != p[i]) return false;
        return true;
    }

    private static int parsePid(String name) {
        if (name.length() == 0 || name.length() > 9) return -1;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < '0' || c > '9') return -1;
        }
        try { return Integer.parseInt(name); } catch (NumberFormatException e) { return -1; }
    }

    /** /proc files report size 0, so read the stream to EOF (bounded). */
    static byte[] readLimited(File f, int limit) {
        InputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() >= limit) break;
            }
            return bo.toByteArray();
        } catch (IOException e) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
        }
    }
}
