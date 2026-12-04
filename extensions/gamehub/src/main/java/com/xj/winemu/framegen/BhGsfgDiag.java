package com.xj.winemu.framegen;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Built-in root diagnostics. The same shell script that used to be run by hand from a file
 * manager (tools/gsfg_diag.sh) is embedded in the app ({@link BhGsfgDiagScript}), written to
 * {@code <filesDir>/bh_gsfg/gsfg_diag.sh} and executed through {@code su}.
 *
 * <p>Reports and captures land in {@code /sdcard/Download/gsfg_diag/} (the shell runs as root
 * so it can write there); results are read back through root as well.
 *
 * <p>Pure Java apart from the file paths, so it is testable off-device.
 */
public final class BhGsfgDiag {

    public static final String OUT_DIR = "/sdcard/Download/gsfg_diag";
    public static final int AUTO_CAPTURE_SECONDS = 300;

    /** Prefix prepended to the shell command; tests use it to point the script at a fake tree. */
    static volatile String envPrefix = "";
    /** Where captures are read back from (tests override it). */
    static volatile String outDir = OUT_DIR;

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private BhGsfgDiag() {}

    public static File scriptFile(File filesDir) {
        return new File(BhGsfgSettings.dir(filesDir), "gsfg_diag.sh");
    }

    /** Writes the embedded script when missing or different. */
    public static void installScript(File filesDir) throws IOException {
        File f = scriptFile(filesDir);
        byte[] want = BhGsfgDiagScript.TEXT.getBytes(UTF8);
        if (f.isFile() && f.length() == want.length) {
            byte[] have = new byte[want.length];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                int off = 0, n;
                while (off < have.length && (n = in.read(have, off, have.length - off)) > 0) off += n;
                if (off == have.length && java.util.Arrays.equals(have, want)) return;
            } finally {
                in.close();
            }
        }
        File dir = f.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        File tmp = new File(dir, "gsfg_diag.sh.tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write(want);
            out.flush();
            out.getFD().sync();
        } finally {
            out.close();
        }
        //noinspection ResultOfMethodCallIgnored
        tmp.setReadable(true, false);
        if (!tmp.renameTo(f)) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            if (!tmp.renameTo(f)) throw new IOException("rename failed for " + f);
        }
    }

    /** Runs the embedded script as root with the given arguments. */
    public static BhGsfgRoot.Out run(File filesDir, String args, long timeoutMs) {
        try {
            installScript(filesDir);
        } catch (IOException e) {
            return fail("cannot write the diagnostics script: " + e.getMessage());
        }
        String cmd = envPrefix + "sh '" + scriptFile(filesDir).getPath().replace("'", "'\\''") + "' " + args;
        return BhGsfgRoot.exec(cmd, timeoutMs);
    }

    public static BhGsfgRoot.Out quick(File filesDir) {
        BhGsfgRoot.Out o = run(filesDir, "quick", 45000L);
        return o.ok() ? new BhGsfgRoot.Out(0, decorateQuick(o.text), false) : o;
    }

    public static BhGsfgRoot.Out fullReport(File filesDir) {
        return run(filesDir, "static", 240000L);
    }

    public static BhGsfgRoot.Out startCapture(File filesDir, int seconds) {
        return run(filesDir, "watch " + Math.max(30, Math.min(3600, seconds)), 45000L);
    }

    public static BhGsfgRoot.Out stopAndPack(File filesDir) {
        BhGsfgRoot.Out a = run(filesDir, "stop", 30000L);
        try { Thread.sleep(4000L); } catch (InterruptedException ignored) {}
        BhGsfgRoot.Out b = run(filesDir, "pack", 60000L);
        return new BhGsfgRoot.Out(b.code, a.text + b.text, b.timedOut);
    }

    /** Newest capture's findings plus the packed archives. */
    public static BhGsfgRoot.Out liveFindings() {
        String d = outDir;
        String sh = envPrefix + "D=\"$(ls -dt " + d + "/watch_* 2>/dev/null | head -1)\"; "
            + "if [ -n \"$D\" ]; then echo \"capture: $D\"; "
            + "if [ -f " + d + "/.workerpid ] && kill -0 \"$(cat " + d + "/.workerpid)\" 2>/dev/null; then echo 'state: RUNNING'; else echo 'state: finished'; fi; "
            + "cat \"$D/live_findings.txt\" 2>/dev/null; else echo 'no capture yet - start one first'; fi; "
            + "echo; echo 'archives:'; ls -t " + d + "/*.tar.gz 2>/dev/null | head -3";
        return BhGsfgRoot.exec(sh, 30000L);
    }

    /** Adds the decoded control block and plain-language hints to the script's quick output. */
    public static String decorateQuick(String raw) {
        StringBuilder sb = new StringBuilder(raw);
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
        BhGsfgControlBlock c = null;
        Matcher m = Pattern.compile("CTLHEX:\\s*((?:[0-9a-fA-F]{2}\\s*){11})").matcher(raw);
        if (m.find()) {
            String[] hex = m.group(1).trim().split("\\s+");
            byte[] b = new byte[hex.length];
            for (int i = 0; i < hex.length; i++) b[i] = (byte) Integer.parseInt(hex[i], 16);
            c = BhGsfgControlBlock.fromBytes(b);
        }
        sb.append("\n--- reading ---\n");
        if (raw.contains("NOGAME")) {
            sb.append("No running game with the GameScope engine: start the game, leave it running (Home, do not close), then run this again.\n");
        }
        if (raw.contains("NOT the new engine")) {
            sb.append("The OLD engine is loaded in the game: tap \"Install engine\" (replaces libGameScopeV2 and libGameScopeVK), then restart the game.\n");
        } else if (raw.contains("GSFG 1.1 (new) loaded")) {
            sb.append("New GSFG 1.1 engine is loaded.\n");
        }
        if (c != null) {
            sb.append("Control file now: ").append(c.describe()).append('\n');
            if (!c.enabled) {
                sb.append("Interpolation flag is OFF: turn frame generation ON in the in-game overlay (or set \"Always on\" in the GSFG dialog).\n");
            }
            if (c.enabled && c.multiplier == 0) {
                sb.append("Adaptive mode: the engine measures GPU time with timestamp queries; if the driver has none it can fall back to no generation - try a fixed Max x-N.\n");
            }
        }
        Matcher xe = Pattern.compile("XERR:\\s*total=(\\d+)\\s+last10s=(-?\\d+)").matcher(raw);
        if (xe.find()) {
            int total = Integer.parseInt(xe.group(1));
            int last = Integer.parseInt(xe.group(2));
            if (last >= 5) {
                sb.append("X server: ").append(last).append(" descriptor-set failures in the last 10 s (VK_ERROR_FRAGMENTED_POOL): each drops a frame "
                        + "= black flicker. Seen with PanVK as the host driver at a high present rate. Try a lower multiplier or the system driver.\n");
            } else if (last == 0 && total > 0) {
                sb.append("X server: no descriptor-set failures in the last 10 s (").append(total).append(" earlier in the buffer) - this setting looks clean.\n");
            } else if (last < 0 && total >= 20) {
                sb.append("X server: ").append(total).append(" descriptor-set failures in the logcat buffer (cannot tell how recent): black-frame flicker source.\n");
            }
        }
        if (raw.matches("(?s).*DRIVER: .*(panfrost|panvk|freedreno|turnip).*")) {
            sb.append("A custom driver file is in use (PanVK / renamed driver). To isolate problems, test once with the system driver.\n");
        } else if (raw.contains("DRIVER: system HAL")) {
            sb.append("System (stock Mali) driver in use.\n");
        }
        return sb.toString();
    }

    private static BhGsfgRoot.Out fail(String msg) {
        return new BhGsfgRoot.Out(-1, msg, false);
    }
}
