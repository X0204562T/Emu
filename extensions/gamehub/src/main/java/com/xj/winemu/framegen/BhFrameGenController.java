package com.xj.winemu.framegen;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Session-side controller for GSFG 1.1 (runs inside the {@code :pcengine}
 * process, driven by the existing perf-overlay lifecycle hooks on
 * PcEnginePluginHostActivity.onStart / onDestroy).
 *
 * <p>What it does while a game session is alive and GSFG is enabled:
 * <ol>
 *   <li>makes sure the GSFG 1.1 engine is installed at the frame-gen ICD path
 *       (firmware extraction can overwrite it);</li>
 *   <li>once a second, finds the game process's {@code GAMESCOPE_CONTROL_PATH}
 *       file and keeps its 11 bytes equal to the user's settings (see
 *       {@link BhGsfgControlBlock}). The engine mmaps that file and applies
 *       changes live, so no restart is needed to change multiplier / flow
 *       scale.</li>
 * </ol>
 *
 * <p>Everything is wrapped so a failure here can never take the game down.
 * With GSFG disabled this class does nothing at all (stock behaviour).
 */
public final class BhFrameGenController {

    private static final String TAG = "BhGsfg";
    private static final BhFrameGenController INSTANCE = new BhFrameGenController();

    public static BhFrameGenController get() { return INSTANCE; }

    private final Object lock = new Object();
    private final Map<String, String> lastWritten = new HashMap<String, String>();
    private volatile boolean sessionActive = false;
    private volatile File filesDir;
    /** Overridable for tests (fake /proc tree). */
    volatile File procRoot = new File("/proc");
    private Thread watcher;
    private long lastQuietLog = 0L;
    private long lastScanMs = 0L;
    private List<BhGsfgProcScan.Target> cachedTargets = new java.util.ArrayList<BhGsfgProcScan.Target>();
    private static final long TICK_MS = 250L;

    private BhFrameGenController() {}

    public static File filesDirOf(Context ctx) {
        return ctx.getFilesDir();
    }

    /** Called from BhPerfOverlay.attach (PcEnginePluginHostActivity.onStart). */
    public void onSessionStart(Context ctx) {
        try {
            if (ctx == null) return;
            File fd = filesDirOf(ctx);
            BhGsfgSettings s = BhGsfgSettings.load(fd);
            if (s.autoDiag) {
                // root diagnostics capture for this session; off the calling thread (su may prompt)
                final File fdd = fd;
                new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            BhGsfgRoot.Out o = BhGsfgDiag.startCapture(fdd, BhGsfgDiag.AUTO_CAPTURE_SECONDS);
                            Log.i(TAG, "auto diagnostics: " + o);
                        } catch (Throwable t) {
                            Log.w(TAG, "auto diagnostics failed", t);
                        }
                    }
                }, "BhGsfgAutoDiag").start();
            }
            if (!s.enabled) {
                sessionActive = false;
                return;
            }
            if (!BhGsfgEngine.isInstalled(fd)) {
                BhGsfgEngine.Result r = BhGsfgEngine.install(fd);
                Log.i(TAG, "engine (re)install at session start: " + r);
            }
            synchronized (lock) {
                filesDir = fd;
                sessionActive = true;
                if (watcher == null || !watcher.isAlive()) {
                    watcher = new Thread(new Runnable() {
                        @Override public void run() { loop(); }
                    }, "BhGsfgWatcher");
                    watcher.setDaemon(true);
                    watcher.start();
                }
            }
            Log.i(TAG, "session start: GSFG enabled, " + s.toBlock().describe());
        } catch (Throwable t) {
            Log.w(TAG, "onSessionStart failed", t);
        }
    }

    /** Called from BhPerfOverlay.revertAndDetach (PcEnginePluginHostActivity.onDestroy). */
    public void onSessionEnd() {
        sessionActive = false;
        synchronized (lock) { lastWritten.clear(); }
        cachedTargets = new java.util.ArrayList<BhGsfgProcScan.Target>();
        lastScanMs = 0L;
    }

    // ── watcher ──────────────────────────────────────────────────────────

    private void loop() {
        while (sessionActive) {
            try {
                File fd = filesDir;
                if (fd != null) tick(fd);
            } catch (Throwable t) {
                Log.w(TAG, "tick failed", t);
            }
            try {
                Thread.sleep(TICK_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    void tick(File fd) {
        BhGsfgSettings s = BhGsfgSettings.load(fd);          // re-read: live changes
        if (!s.enabled) return;
        // /proc is rescanned every 1 s while no target is known, every 3 s afterwards; the control file itself is
        // re-checked on every 250 ms tick so panel changes apply almost instantly
        long now = System.currentTimeMillis();
        long every = cachedTargets.isEmpty() ? 1000L : 3000L;
        if (now - lastScanMs >= every) {
            cachedTargets = BhGsfgProcScan.find(procRoot);
            lastScanMs = now;
        }
        List<BhGsfgProcScan.Target> targets = cachedTargets;
        if (targets.isEmpty()) {
            quietLog("no game process with a GameScope control path yet");
            return;
        }
        for (BhGsfgProcScan.Target t : targets) {
            try {
                File f = new File(t.controlPath);
                if (!f.exists()) {
                    quietLog("control file does not exist yet: " + t.controlPath);
                    continue;
                }
                byte[] want = BhGsfgMerge.merge(s, readCurrent(f));
                boolean changed = writeIfDifferent(f, want);
                String key = t.pid + ":" + t.controlPath;
                boolean first;
                synchronized (lock) {
                    first = !lastWritten.containsKey(key);
                    lastWritten.put(key, BhGsfgControlBlock.hex(want));
                }
                if (changed || first) {
                    Log.i(TAG, "control " + t + " <- " + BhGsfgControlBlock.fromBytes(want).describe()
                            + " [" + BhGsfgControlBlock.hex(want) + "]" + (changed ? " (written)" : " (already set)"));
                    writeStatus(fd, t, want, changed);
                }
            } catch (Throwable th) {
                Log.w(TAG, "control write failed for " + t, th);
            }
        }
    }

    /** First 11 bytes of the control file (zero-padded when shorter). */
    static byte[] readCurrent(File f) throws IOException {
        byte[] cur = new byte[BhGsfgControlBlock.SIZE];
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        try {
            raf.seek(0);
            int n = raf.read(cur);
            if (n < 0) n = 0;
            return cur;
        } finally {
            raf.close();
        }
    }

    /** Overwrite the first 11 bytes only when they differ; never truncates. */
    static boolean writeIfDifferent(File f, byte[] want) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(f, "rw");
        try {
            byte[] cur = new byte[want.length];
            raf.seek(0);
            int n = raf.read(cur);
            if (n == want.length && Arrays.equals(cur, want)) return false;
            raf.seek(0);
            raf.write(want);
            return true;
        } finally {
            raf.close();
        }
    }

    private void quietLog(String msg) {
        long now = System.currentTimeMillis();
        if (now - lastQuietLog > 15000L) {
            lastQuietLog = now;
            Log.i(TAG, msg);
        }
    }

    /** Tiny status file the (main-process) diagnostics dialog can show. */
    private static void writeStatus(File fd, BhGsfgProcScan.Target t, byte[] bytes, boolean changed) {
        FileOutputStream out = null;
        try {
            File dir = BhGsfgSettings.dir(fd);
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            out = new FileOutputStream(new File(dir, "status.txt"));
            String txt = "time      : " + new java.util.Date() + "\n"
                    + "target    : " + t + "\n"
                    + "bytes     : " + BhGsfgControlBlock.hex(bytes) + "\n"
                    + "decoded   : " + BhGsfgControlBlock.fromBytes(bytes).describe() + "\n"
                    + "last write: " + (changed ? "changed the file" : "already matched") + "\n";
            out.write(txt.getBytes("UTF-8"));
        } catch (IOException ignored) {
        } finally {
            if (out != null) try { out.close(); } catch (IOException ignored) {}
        }
    }
}
