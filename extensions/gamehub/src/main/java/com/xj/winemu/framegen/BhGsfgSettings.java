package com.xj.winemu.framegen;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Properties;

/**
 * Global GSFG 1.1 settings, kept in a tiny properties file under
 * {@code <filesDir>/bh_gsfg/gsfg.properties}.
 *
 * <p>Deliberately NOT SharedPreferences: the settings UI runs in the main
 * process while the game session (and the control-file writer) lives in the
 * {@code :pcengine} process, and MODE_PRIVATE SharedPreferences are not
 * multi-process coherent. A plain file written atomically (tmp + rename) and
 * re-read on every tick has no such staleness.
 *
 * <p>Pure Java (no Android deps) so it is unit-testable off-device.
 */
public final class BhGsfgSettings {

    public static final String DIR  = "bh_gsfg";
    public static final String FILE = "gsfg.properties";

    public boolean enabled        = false;
    /** false = fixed multiplier (2..6), true = adaptive (target FPS, up to 6x). */
    public boolean adaptive       = false;
    public int     multiplier     = 2;
    public int     targetFps      = BhGsfgControlBlock.DEFAULT_ADAPTIVE_TARGET;
    public float   flowScale      = 0.5f;
    /** 0 = follow the in-game FPS limit; > 0 = override it with this value. */
    public int     sourceFpsLimit = 0;
    /** false (default): the in-game frame-gen toggle decides on/off. true: always on. */
    public boolean forceOn        = false;
    /** true: leave flow scale / preset bytes to the in-game preset slider. */
    public boolean flowFromStock  = false;
    /** true: start a root diagnostics capture automatically at every game session start. */
    public boolean autoDiag       = false;
    /** Authoritative mode (default): frame generation on/off. Set from the in-game GSFG panel or the dialog. */
    public boolean fgOn           = true;
    /** false (default): the BannerHub panel / dialog own every control-file field. true: follow the in-game sidebar. */
    public boolean followStock    = false;

    public static File dir(File filesDir) {
        return new File(filesDir, DIR);
    }

    public static File file(File filesDir) {
        return new File(dir(filesDir), FILE);
    }

    public static BhGsfgSettings load(File filesDir) {
        BhGsfgSettings s = new BhGsfgSettings();
        File f = file(filesDir);
        if (filesDir == null || !f.isFile()) return s;
        Properties p = new Properties();
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            p.load(in);
        } catch (IOException e) {
            return s;
        } finally {
            closeQuietly(in);
        }
        s.enabled        = "true".equalsIgnoreCase(trim(p.getProperty("enabled")));
        s.adaptive       = "adaptive".equalsIgnoreCase(trim(p.getProperty("mode")));
        s.multiplier     = clamp(parseInt(p.getProperty("multiplier"), 2),
                                 BhGsfgControlBlock.MULT_MIN, BhGsfgControlBlock.MULT_MAX);
        s.targetFps      = clamp(parseInt(p.getProperty("targetFps"),
                                 BhGsfgControlBlock.DEFAULT_ADAPTIVE_TARGET), 15, 480);
        s.flowScale      = BhGsfgControlBlock.clampFlow(parseFloat(p.getProperty("flowScale"), 0.5f));
        s.sourceFpsLimit = clamp(parseInt(p.getProperty("sourceFpsLimit"), 0), 0, 480);
        s.forceOn        = "true".equalsIgnoreCase(trim(p.getProperty("forceOn")));
        s.flowFromStock  = "true".equalsIgnoreCase(trim(p.getProperty("flowFromStock")));
        s.autoDiag       = "true".equalsIgnoreCase(trim(p.getProperty("autoDiag")));
        s.fgOn           = !"false".equalsIgnoreCase(trim(p.getProperty("fgOn")));      // default true
        s.followStock    = "true".equalsIgnoreCase(trim(p.getProperty("followStock")));
        return s;
    }

    /** Atomic write (tmp + rename). Returns false on any IO failure. */
    public boolean save(File filesDir) {
        if (filesDir == null) return false;
        File d = dir(filesDir);
        if (!d.isDirectory() && !d.mkdirs()) return false;
        Properties p = new Properties();
        p.setProperty("enabled", String.valueOf(enabled));
        p.setProperty("mode", adaptive ? "adaptive" : "fixed");
        p.setProperty("multiplier", String.valueOf(multiplier));
        p.setProperty("targetFps", String.valueOf(targetFps));
        p.setProperty("flowScale", String.format(java.util.Locale.US, "%.2f", flowScale));
        p.setProperty("sourceFpsLimit", String.valueOf(sourceFpsLimit));
        p.setProperty("forceOn", String.valueOf(forceOn));
        p.setProperty("flowFromStock", String.valueOf(flowFromStock));
        p.setProperty("autoDiag", String.valueOf(autoDiag));
        p.setProperty("fgOn", String.valueOf(fgOn));
        p.setProperty("followStock", String.valueOf(followStock));
        File tmp = new File(d, FILE + ".tmp");
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(tmp);
            p.store(out, "BannerHub GSFG 1.1");
            out.flush();
            out.getFD().sync();
        } catch (IOException e) {
            return false;
        } finally {
            closeQuietly(out);
        }
        File dst = file(filesDir);
        if (!tmp.renameTo(dst)) {
            // some filesystems refuse rename-over; fall back to delete + rename
            //noinspection ResultOfMethodCallIgnored
            dst.delete();
            return tmp.renameTo(dst);
        }
        return true;
    }

    public BhGsfgControlBlock toBlock() {
        BhGsfgControlBlock c = new BhGsfgControlBlock();
        c.enabled        = fgOn;
        c.flowScale      = flowScale;
        c.sourceFpsLimit = sourceFpsLimit;
        if (adaptive) {
            c.multiplier = 0;
            c.targetFps  = targetFps;
        } else {
            c.multiplier = multiplier;
            c.targetFps  = 0;
        }
        return c;
    }

    // ── presets (starting points tuned for a Mali-G610, NOT measured) ─────

    public void applyPreset(String name) {
        fgOn = true;
        if ("quality".equals(name)) {
            adaptive = false; multiplier = 2; flowScale = 0.75f; sourceFpsLimit = 0;
        } else if ("performance".equals(name)) {
            adaptive = true; targetFps = 60; flowScale = 0.35f; sourceFpsLimit = 0;
        } else if ("adaptive120".equals(name)) {
            adaptive = true; targetFps = 120; flowScale = 0.5f; sourceFpsLimit = 0;
        } else if ("max6".equals(name)) {
            adaptive = false; multiplier = 6; flowScale = 0.35f; sourceFpsLimit = 0;
        } else { // "balanced"
            adaptive = false; multiplier = 2; flowScale = 0.5f; sourceFpsLimit = 0;
        }
    }

    // ── helpers ──────────────────────────────────────────────────────────

    private static String trim(String s) { return s == null ? "" : s.trim(); }

    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(trim(s)); } catch (NumberFormatException e) { return def; }
    }

    private static float parseFloat(String s, float def) {
        try { return Float.parseFloat(trim(s)); } catch (NumberFormatException e) { return def; }
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) try { c.close(); } catch (IOException ignored) {}
    }
}
