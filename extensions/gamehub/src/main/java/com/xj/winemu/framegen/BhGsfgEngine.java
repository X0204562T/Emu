package com.xj.winemu.framegen;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Installs the GSFG 1.1 engine (GameHub's newer {@code libGameScopeV2.so}) into
 * the imagefs of the pinned firmware.
 *
 * <p>BannerHub v6 pins firmware 1.4.2, whose frame-gen ICD is
 * {@code usr/lib/libGameScopeVK.so} (the pre-GSFG engine). The Vulkan ICD JSON
 * that the launcher builds points at that file name, so the least invasive way
 * to run GSFG 1.1 is to put the new engine's bytes at that path — no env hook,
 * no ICD edit. The stock binary is kept as {@code libGameScopeVK.so.bh_orig}
 * and can be restored at any time.
 *
 * <p>The new engine is NOT bundled: the user imports their own copy (from their
 * own GameHub install) into {@code <filesDir>/bh_gsfg/libGameScopeV2.so}.
 *
 * <p>Pure Java (java.io / java.security only) so it is testable off-device.
 */
public final class BhGsfgEngine {

    public static final String TARGET_NAME = "libGameScopeVK.so";
    public static final String ORIG_SUFFIX = ".bh_orig";
    public static final String STAGED_NAME = "libGameScopeV2.so";

    /** Libraries the engine links against that must exist in the imagefs. */
    public static final String[] REQUIRED_IMAGEFS_LIBS = {
        "libX11-xcb.so", "libX11.so", "libxcb.so", "libxcb-dri3.so", "libxcb-present.so"
    };

    private static final Charset ASCII = Charset.forName("US-ASCII");
    private static final byte[] MARK_GSFG = "GSFG 1.1".getBytes(ASCII);
    private static final byte[] MARK_ICD  = "vk_icdGetInstanceProcAddr".getBytes(ASCII);
    private static final int MAX_ENGINE_BYTES = 16 << 20;

    public static final class Result {
        public final boolean ok;
        public final String msg;
        Result(boolean ok, String msg) { this.ok = ok; this.msg = msg; }
        @Override public String toString() { return (ok ? "OK: " : "FAIL: ") + msg; }
    }

    private BhGsfgEngine() {}

    // ── paths ────────────────────────────────────────────────────────────

    public static File stagedFile(File filesDir) {
        return new File(BhGsfgSettings.dir(filesDir), STAGED_NAME);
    }

    public static File usrLib(File filesDir) { return new File(filesDir, "usr/lib"); }

    public static File target(File filesDir) { return new File(usrLib(filesDir), TARGET_NAME); }

    public static File orig(File filesDir) { return new File(usrLib(filesDir), TARGET_NAME + ORIG_SUFFIX); }

    /** Places the user may have put the engine, first readable+valid wins. */
    public static List<File> importCandidates(File filesDir, File extFilesDir) {
        List<File> c = new ArrayList<File>();
        c.add(stagedFile(filesDir));
        if (extFilesDir != null) c.add(new File(extFilesDir, STAGED_NAME));
        c.add(new File("/sdcard/Download/" + STAGED_NAME));
        c.add(new File("/storage/emulated/0/Download/" + STAGED_NAME));
        c.add(new File("/sdcard/" + STAGED_NAME));
        return c;
    }

    // ── validation ───────────────────────────────────────────────────────

    /** ELF64 little-endian AArch64 shared object that is a Vulkan ICD and contains "GSFG 1.1". */
    public static boolean looksLikeGsfg(File f) {
        if (f == null || !f.isFile() || f.length() < 4096 || f.length() > MAX_ENGINE_BYTES) return false;
        byte[] b = readAll(f);
        if (b == null || b.length < 64) return false;
        if (b[0] != 0x7F || b[1] != 'E' || b[2] != 'L' || b[3] != 'F') return false;
        if (b[4] != 2 || b[5] != 1) return false;                        // 64-bit, little endian
        int machine = (b[18] & 0xFF) | ((b[19] & 0xFF) << 8);
        if (machine != 183) return false;                                // EM_AARCH64
        return indexOf(b, MARK_GSFG) >= 0 && indexOf(b, MARK_ICD) >= 0;
    }

    // ── operations ───────────────────────────────────────────────────────

    /** Validate {@code src} and copy it to the private staging path. */
    public static Result importFrom(File src, File filesDir) {
        if (src == null || !src.isFile()) return new Result(false, "not a file: " + src);
        if (!looksLikeGsfg(src)) {
            return new Result(false, "not a GSFG 1.1 engine (needs aarch64 ELF, Vulkan ICD, \"GSFG 1.1\"): " + src);
        }
        File dst = stagedFile(filesDir);
        try {
            copyAtomic(src, dst);
        } catch (IOException e) {
            return new Result(false, "copy failed: " + e.getMessage());
        }
        return new Result(true, "imported " + src.getName() + " (" + dst.length() + " bytes, sha "
                + shortSha(dst) + ")");
    }

    /** Put the staged engine at the frame-gen ICD path (backing up the stock binary once). */
    public static Result install(File filesDir) {
        File staged = stagedFile(filesDir);
        if (!looksLikeGsfg(staged)) {
            return new Result(false, "engine not imported yet - put libGameScopeV2.so (from GameHub ORI "
                    + "files/usr/lib) in " + staged.getParent() + " or Download, then tap Install");
        }
        File libDir = usrLib(filesDir);
        if (!libDir.isDirectory()) {
            return new Result(false, "imagefs not found at " + libDir
                    + " - run a PC game once so the firmware extracts, then retry");
        }
        File tgt = target(filesDir);
        if (!tgt.isFile()) {
            return new Result(false, TARGET_NAME + " is missing in " + libDir
                    + " (this firmware may already ship the GSFG engine as libGameScopeV2.so - nothing to install)");
        }
        try {
            File bak = orig(filesDir);
            if (!bak.exists() && !sameContent(tgt, staged)) {
                copyAtomic(tgt, bak);                       // keep the stock engine, once
            }
            if (!sameContent(tgt, staged)) copyAtomic(staged, tgt);
        } catch (IOException e) {
            return new Result(false, "install failed: " + e.getMessage());
        }
        if (!sameContent(tgt, staged)) return new Result(false, "post-copy verification failed");
        return new Result(true, "GSFG 1.1 engine installed at " + tgt + " (sha " + shortSha(tgt) + ")");
    }

    /** Put the stock engine back. */
    public static Result restore(File filesDir) {
        File bak = orig(filesDir);
        if (!bak.isFile()) return new Result(false, "no backup (" + bak.getName() + ") - stock engine was never replaced");
        try {
            copyAtomic(bak, target(filesDir));
        } catch (IOException e) {
            return new Result(false, "restore failed: " + e.getMessage());
        }
        return new Result(true, "stock " + TARGET_NAME + " restored");
    }

    public static boolean isInstalled(File filesDir) {
        File staged = stagedFile(filesDir);
        File tgt = target(filesDir);
        return staged.isFile() && tgt.isFile() && sameContent(tgt, staged);
    }

    // ── diagnostics ──────────────────────────────────────────────────────

    public static String diagnose(File filesDir) {
        StringBuilder sb = new StringBuilder();
        File staged = stagedFile(filesDir);
        File tgt = target(filesDir);
        File bak = orig(filesDir);
        sb.append("staged engine : ").append(describe(staged)).append(looksLikeGsfg(staged) ? "  [valid GSFG 1.1]" : "").append('\n');
        sb.append("frame-gen ICD : ").append(describe(tgt)).append(isInstalled(filesDir) ? "  [= GSFG engine]" : "").append('\n');
        sb.append("stock backup  : ").append(describe(bak)).append('\n');
        File v2 = new File(usrLib(filesDir), "libGameScopeV2.so");
        sb.append("libGameScopeV2: ").append(describe(v2)).append("  (spoof/deep path)\n");
        for (String lib : REQUIRED_IMAGEFS_LIBS) {
            File f = new File(usrLib(filesDir), lib);
            sb.append("needs ").append(lib).append(" : ").append(f.exists() ? "present" : "MISSING").append('\n');
        }
        String[] icds = {
            "usr/home/steamuser/.config/vulkan/icd.d/GameScopeVK_icd.json",
            "usr/share/vulkan/GameScopeVK_icd.json"
        };
        for (String rel : icds) {
            File j = new File(filesDir, rel);
            sb.append("ICD ").append(rel).append(" : ");
            if (!j.isFile()) { sb.append("absent\n"); continue; }
            String txt = readText(j, 8192);
            Matcher m = Pattern.compile("\"library_path\"\\s*:\\s*\"([^\"]+)\"").matcher(txt == null ? "" : txt);
            sb.append(m.find() ? "library_path=" + m.group(1) : "(no library_path found)").append('\n');
        }
        return sb.toString();
    }

    private static String describe(File f) {
        if (f == null || !f.exists()) return "absent";
        return f.length() + " bytes, sha " + shortSha(f);
    }

    // ── file helpers ─────────────────────────────────────────────────────

    public static String sha256(File f) {
        InputStream in = null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            in = new FileInputStream(f);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format(java.util.Locale.US, "%02x", x & 0xFF));
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
        }
    }

    private static String shortSha(File f) {
        String s = sha256(f);
        return s == null ? "?" : s.substring(0, 12);
    }

    static boolean sameContent(File a, File b) {
        if (!a.isFile() || !b.isFile() || a.length() != b.length()) return false;
        String x = sha256(a);
        return x != null && x.equals(sha256(b));
    }

    static void copyAtomic(File src, File dst) throws IOException {
        File dir = dst.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        File tmp = new File(dir, dst.getName() + ".tmp");
        InputStream in = null;
        OutputStream out = null;
        try {
            in = new FileInputStream(src);
            out = new FileOutputStream(tmp);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            ((FileOutputStream) out).getFD().sync();
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
            if (out != null) try { out.close(); } catch (IOException ignored) {}
        }
        //noinspection ResultOfMethodCallIgnored
        tmp.setReadable(true, false);
        //noinspection ResultOfMethodCallIgnored
        tmp.setExecutable(true, false);
        if (!tmp.renameTo(dst)) {
            //noinspection ResultOfMethodCallIgnored
            dst.delete();
            if (!tmp.renameTo(dst)) throw new IOException("rename failed for " + dst);
        }
    }

    private static byte[] readAll(File f) {
        InputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream((int) Math.min(f.length(), MAX_ENGINE_BYTES));
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        } catch (IOException e) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
        }
    }

    private static String readText(File f, int limit) {
        byte[] b = readAll(f);
        if (b == null) return null;
        return new String(b, 0, Math.min(b.length, limit), Charset.forName("UTF-8"));
    }

    private static int indexOf(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i <= hay.length - needle.length; i++) {
            if (hay[i] != needle[0]) continue;
            for (int j = 1; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer;
            return i;
        }
        return -1;
    }
}
