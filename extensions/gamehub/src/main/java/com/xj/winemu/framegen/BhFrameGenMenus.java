package com.xj.winemu.framegen;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Locale;

/**
 * Banner Tools "GSFG" dialog: settings for GSFG 1.1 frame generation
 * (fixed x2..x6 or adaptive), flow scale, source-FPS limit, plus engine
 * import / install / restore and a diagnostics view.
 *
 * <p>Built programmatically (no XML resource is injected into the foreign
 * GameHub package) and always rebuilt after a change, so the UI never shows
 * stale state. Settings live in {@link BhGsfgSettings} (a plain file, safe
 * across the main and :pcengine processes).
 */
public final class BhFrameGenMenus {

    private static final int COL_TEXT   = 0xFFEFEFEF;
    private static final int COL_SUB    = 0xFF9AA0AC;
    private static final int COL_OK     = 0xFF7BD88F;
    private static final int COL_WARN   = 0xFFFF6E6E;
    private static final int COL_ACCENT = 0xFF66C0F4;

    private static final String[] MODE_LABELS = {
        "Max \u00d72", "Max \u00d73", "Max \u00d74", "Max \u00d75", "Max \u00d76",
        "Adaptive (target FPS, up to \u00d76)"
    };
    private static final int[] TARGET_FPS = { 30, 45, 60, 72, 90, 120, 144 };
    private static final float[] FLOW = { 0.25f, 0.35f, 0.50f, 0.60f, 0.75f, 1.00f };
    private static final String[] FLOW_LABELS = {
        "Use the in-game preset (don't override)",
        "0.25  (fastest)", "0.35", "0.50  (balanced)", "0.60  (engine default)", "0.75", "1.00  (sharpest, slowest)"
    };
    private static final int[] SRC_LIMIT = { 0, 15, 20, 24, 25, 30, 40, 45, 60 };
    private static final String[] PRESET_LABELS = {
        "Balanced  (max \u00d72, flow 0.50)",
        "Adaptive 120  (engine picks \u00d72\u2013\u00d76 for 120 fps, flow 0.50)",
        "Performance  (adaptive 60 fps, flow 0.35)",
        "Max \u00d76  (flow 0.35)",
        "Quality  (max \u00d72, flow 0.75)"
    };
    private static final String[] PRESET_KEYS = { "balanced", "adaptive120", "performance", "max6", "quality" };

    private BhFrameGenMenus() {}

    public static void show(final Activity host) {
        if (host == null) return;
        host.runOnUiThread(new Runnable() {
            @Override public void run() { render(host); }
        });
    }

    // ── main dialog ──────────────────────────────────────────────────────

    private static void render(final Activity host) {
        try {
            final File fd = BhFrameGenController.filesDirOf(host);
            final BhGsfgSettings s = BhGsfgSettings.load(fd);
            final boolean installed = BhGsfgEngine.isInstalled(fd);
            final boolean staged = BhGsfgEngine.looksLikeGsfg(BhGsfgEngine.stagedFile(fd));

            LinearLayout box = column(host);
            box.addView(body(host,
                "GameHub's newer GameScope engine (GSFG 1.1), up to \u00d76. In the game a small \"GSFG\" chip appears at the "
              + "left edge: tap it for on/off, \u00d72\u2013\u00d76 / Auto, flow preset and FPS limit (the stock sidebar stops at "
              + "\u00d74 and does not control this engine). Takes effect when a PC game starts."));

            if (installed) {
                box.addView(colored(host, "Engine: GSFG 1.1 installed \u2713", COL_OK));
            } else if (staged) {
                box.addView(colored(host, "Engine imported, not installed \u2192 tap \"Install engine\"", COL_WARN));
            } else {
                File ext = host.getExternalFilesDir(null);
                box.addView(colored(host, "Engine not imported. Copy libGameScopeV2.so (from GameHub ORI "
                    + "files/usr/lib) to Download or to " + (ext != null ? ext.getAbsolutePath() : "Android/data/<pkg>/files")
                    + " , then tap \"Install engine\".", COL_WARN));
            }

            final CheckBox cb = new CheckBox(host);
            cb.setText("Enable GSFG 1.1");
            cb.setTextColor(COL_TEXT);
            cb.setChecked(s.enabled);
            cb.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    s.enabled = cb.isChecked();
                    s.save(fd);
                    if (s.enabled && !BhGsfgEngine.isInstalled(fd)) {
                        installAsync(host, fd, true);
                    } else {
                        render(host);
                    }
                }
            });
            box.addView(cb);

            box.addView(sectionHeader(host, "Frame generation"));
            final String modeText = s.adaptive
                ? "Adaptive: target " + s.targetFps + " fps (engine picks \u00d72\u2013\u00d76)"
                : "Max \u00d7" + s.multiplier + "  (in-game \u00d74 = \u00d7" + s.multiplier + ")";
            box.addView(row(host, "Multiplier", modeText, new View.OnClickListener() {
                @Override public void onClick(View v) { pickMode(host, fd, s); }
            }));
            box.addView(row(host, "Control",
                s.followStock ? "Follow the in-game sidebar (experimental)" : "BannerHub panel (the chip in the game)",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { pickControl(host, fd, s); }
                }));
            box.addView(row(host, "Frame generation on/off",
                s.followStock ? (s.forceOn ? "Always on" : "Follow the in-game toggle") : (s.fgOn ? "On" : "Off"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { pickForceOn(host, fd, s); }
                }));
            if (s.adaptive) {
                box.addView(row(host, "Adaptive target FPS", String.valueOf(s.targetFps), new View.OnClickListener() {
                    @Override public void onClick(View v) { pickTarget(host, fd, s); }
                }));
            }
            box.addView(row(host, "Flow scale (motion resolution)",
                (s.followStock && s.flowFromStock) ? "Use the in-game preset"
                    : String.format(Locale.US, "%.2f  (%d%%)", s.flowScale, Math.round(s.flowScale * 100f)),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { pickFlow(host, fd, s); }
                }));
            box.addView(row(host, "Source FPS limit",
                s.sourceFpsLimit == 0 ? (s.followStock ? "Use the in-game limit" : "Off") : s.sourceFpsLimit + " fps",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { pickSrcLimit(host, fd, s); }
                }));
            box.addView(row(host, "Presets (starting points)", "Balanced / Adaptive 120 / Performance / Max \u00d76 / Quality",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { pickPreset(host, fd, s); }
                }));
            box.addView(row(host, "Diagnostics", "engine, ICD, control file, copy report",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showDiagnostics(host, fd); }
                }));
            box.addView(row(host, "Root diagnostics" + (s.autoDiag ? "  (auto-capture ON)" : ""),
                "quick status, full report, capture while you play",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showRootDiagMenu(host, fd); }
                }));

            box.addView(body(host,
                "Tip: the host display runs at 120 Hz, so output tops out near 120 fps: \u00d76 only makes sense when the game itself runs at ~20 fps or less (try \u00d73 or Adaptive 120). On PanVK or other custom drivers start with a fixed Max \u00d7N - Adaptive relies on GPU timestamp queries."));

            ScrollView sv = new ScrollView(host);
            sv.addView(box);

            new AlertDialog.Builder(host)
                .setTitle("GSFG 1.1 Frame Generation")
                .setView(sv)
                .setPositiveButton("Done", null)
                .setNeutralButton("Install engine", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) { installAsync(host, fd, false); }
                })
                .setNegativeButton("Restore stock", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        BhGsfgEngine.Result r = BhGsfgEngine.restore(fd);
                        Toast.makeText(host, r.msg, Toast.LENGTH_LONG).show();
                    }
                })
                .show();
        } catch (Throwable t) {
            Toast.makeText(host, "GSFG dialog failed: " + t, Toast.LENGTH_LONG).show();
        }
    }

    // ── pickers ──────────────────────────────────────────────────────────

    private static void pickMode(final Activity host, final File fd, final BhGsfgSettings s) {
        int checked = s.adaptive ? 5 : (s.multiplier - 2);
        new AlertDialog.Builder(host)
            .setTitle("Mode")
            .setSingleChoiceItems(MODE_LABELS, checked, new android.content.DialogInterface.OnClickListener() {
                @Override public void onClick(android.content.DialogInterface d, int which) {
                    if (which == 5) { s.adaptive = true; }
                    else { s.adaptive = false; s.multiplier = which + 2; }
                    s.save(fd);
                    d.dismiss();
                    render(host);
                }
            })
            .show();
    }

    private static void pickTarget(final Activity host, final File fd, final BhGsfgSettings s) {
        String[] labels = new String[TARGET_FPS.length];
        int checked = -1;
        for (int i = 0; i < TARGET_FPS.length; i++) {
            labels[i] = TARGET_FPS[i] + " fps";
            if (TARGET_FPS[i] == s.targetFps) checked = i;
        }
        new AlertDialog.Builder(host)
            .setTitle("Adaptive target FPS")
            .setSingleChoiceItems(labels, checked, new android.content.DialogInterface.OnClickListener() {
                @Override public void onClick(android.content.DialogInterface d, int which) {
                    s.targetFps = TARGET_FPS[which];
                    s.save(fd);
                    d.dismiss();
                    render(host);
                }
            })
            .show();
    }

    private static void pickFlow(final Activity host, final File fd, final BhGsfgSettings s) {
        int checked = s.flowFromStock ? 0 : -1;
        if (!s.flowFromStock) {
            for (int i = 0; i < FLOW.length; i++) if (Math.abs(FLOW[i] - s.flowScale) < 0.005f) checked = i + 1;
        }
        new AlertDialog.Builder(host)
            .setTitle("Flow scale")
            .setSingleChoiceItems(FLOW_LABELS, checked, new android.content.DialogInterface.OnClickListener() {
                @Override public void onClick(android.content.DialogInterface d, int which) {
                    if (which == 0) {
                        s.flowFromStock = true;
                    } else {
                        s.flowFromStock = false;
                        s.flowScale = FLOW[which - 1];
                    }
                    s.save(fd);
                    d.dismiss();
                    render(host);
                }
            })
            .show();
    }

    private static void pickSrcLimit(final Activity host, final File fd, final BhGsfgSettings s) {
        String[] labels = new String[SRC_LIMIT.length];
        int checked = -1;
        for (int i = 0; i < SRC_LIMIT.length; i++) {
            labels[i] = SRC_LIMIT[i] == 0 ? "Use the in-game limit" : SRC_LIMIT[i] + " fps";
            if (SRC_LIMIT[i] == s.sourceFpsLimit) checked = i;
        }
        new AlertDialog.Builder(host)
            .setTitle("Source FPS limit")
            .setSingleChoiceItems(labels, checked, new android.content.DialogInterface.OnClickListener() {
                @Override public void onClick(android.content.DialogInterface d, int which) {
                    s.sourceFpsLimit = SRC_LIMIT[which];
                    s.save(fd);
                    d.dismiss();
                    render(host);
                }
            })
            .show();
    }

    private static void pickForceOn(final Activity host, final File fd, final BhGsfgSettings s) {
        final boolean follow = s.followStock;
        String[] labels = follow
            ? new String[] { "Follow the in-game toggle", "Always on (ignore the in-game toggle)" }
            : new String[] { "Off", "On" };
        int checked = follow ? (s.forceOn ? 1 : 0) : (s.fgOn ? 1 : 0);
        new AlertDialog.Builder(host)
            .setTitle("Frame generation on/off")
            .setSingleChoiceItems(labels, checked, new android.content.DialogInterface.OnClickListener() {
                @Override public void onClick(android.content.DialogInterface d, int which) {
                    if (follow) s.forceOn = (which == 1); else s.fgOn = (which == 1);
                    s.save(fd);
                    d.dismiss();
                    render(host);
                }
            })
            .show();
    }

    private static void pickControl(final Activity host, final File fd, final BhGsfgSettings s) {
        String[] labels = {
            "BannerHub panel (the GSFG chip in the game) - recommended",
            "Follow the in-game sidebar (experimental: x4 there = your max here)"
        };
        new AlertDialog.Builder(host)
            .setTitle("Who controls frame generation")
            .setSingleChoiceItems(labels, s.followStock ? 1 : 0, new android.content.DialogInterface.OnClickListener() {
                @Override public void onClick(android.content.DialogInterface d, int which) {
                    s.followStock = (which == 1);
                    s.save(fd);
                    d.dismiss();
                    render(host);
                }
            })
            .show();
    }

    private static void pickPreset(final Activity host, final File fd, final BhGsfgSettings s) {
        new AlertDialog.Builder(host)
            .setTitle("Preset")
            .setItems(PRESET_LABELS, new android.content.DialogInterface.OnClickListener() {
                @Override public void onClick(android.content.DialogInterface d, int which) {
                    s.applyPreset(PRESET_KEYS[which]);
                    s.save(fd);
                    render(host);
                }
            })
            .show();
    }

    // ── engine install ───────────────────────────────────────────────────

    private static void installAsync(final Activity host, final File fd, final boolean quietOnSuccess) {
        new Thread(new Runnable() {
            @Override public void run() {
                String msg;
                try {
                    if (!BhGsfgEngine.looksLikeGsfg(BhGsfgEngine.stagedFile(fd))) {
                        File ext = host.getExternalFilesDir(null);
                        for (File c : BhGsfgEngine.importCandidates(fd, ext)) {
                            if (c.isFile() && BhGsfgEngine.looksLikeGsfg(c)) {
                                if (BhGsfgEngine.importFrom(c, fd).ok) break;
                            }
                        }
                    }
                    BhGsfgEngine.Result r = BhGsfgEngine.install(fd);
                    msg = r.msg;
                } catch (Throwable t) {
                    msg = "install error: " + t;
                }
                final String m = msg;
                host.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        Toast.makeText(host, m, Toast.LENGTH_LONG).show();
                        render(host);
                    }
                });
            }
        }, "BhGsfgInstall").start();
    }

    // ── diagnostics ──────────────────────────────────────────────────────

    private static void showDiagnostics(final Activity host, final File fd) {
        BhGsfgSettings s = BhGsfgSettings.load(fd);
        final StringBuilder sb = new StringBuilder();
        sb.append("GSFG settings : ").append(s.enabled ? "enabled" : "disabled").append(" / ")
          .append(s.toBlock().describe()).append('\n');
        sb.append("control bytes : ").append(BhGsfgControlBlock.hex(s.toBlock().toBytes())).append('\n');
        sb.append(BhGsfgEngine.diagnose(fd));
        File st = new File(BhGsfgSettings.dir(fd), "status.txt");
        sb.append("\nlast session status:\n");
        sb.append(st.isFile() ? readSmall(st) : "(none yet - start a game with GSFG enabled)\n");
        sb.append("\nVerify live: logcat -s gamescope  (look for \"GSFG 1.1 interpolation multiplier set to 6x\")\n");

        showText(host, "GSFG diagnostics", sb.toString());
    }

    private static void showText(final Activity host, String title, final String text) {
        TextView tv = new TextView(host);
        tv.setText(text);
        tv.setTextColor(COL_TEXT);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tv.setTextIsSelectable(true);
        int pad = (int) (host.getResources().getDisplayMetrics().density * 12);
        tv.setPadding(pad, pad, pad, pad);
        ScrollView sv = new ScrollView(host);
        sv.addView(tv);

        new AlertDialog.Builder(host)
            .setTitle(title)
            .setView(sv)
            .setPositiveButton("Copy", new android.content.DialogInterface.OnClickListener() {
                @Override public void onClick(android.content.DialogInterface d, int w) {
                    ClipboardManager cm = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("gsfg-diagnostics", text));
                    Toast.makeText(host, "Copied", Toast.LENGTH_SHORT).show();
                }
            })
            .setNegativeButton("Close", null)
            .show();
    }

    // ── root diagnostics (built in; runs the embedded script through su) ──

    private interface RootJob { BhGsfgRoot.Out run(); }

    private static void showRootDiagMenu(final Activity host, final File fd) {
        final BhGsfgSettings s = BhGsfgSettings.load(fd);
        String[] items = {
            "Quick status of the running game (2 s)",
            "Full report (about 30-60 s)",
            "Start a capture while I play (5 min)",
            "Live findings of the last capture",
            "Stop the capture and pack .tar.gz",
            "Auto-capture every game session: " + (s.autoDiag ? "ON (tap to turn off)" : "OFF (tap to turn on)")
        };
        new AlertDialog.Builder(host)
            .setTitle("Root diagnostics")
            .setItems(items, new android.content.DialogInterface.OnClickListener() {
                @Override public void onClick(android.content.DialogInterface d, int which) {
                    switch (which) {
                        case 0:
                            runRootAsync(host, "Quick status", new RootJob() {
                                @Override public BhGsfgRoot.Out run() { return BhGsfgDiag.quick(fd); }
                            });
                            break;
                        case 1:
                            runRootAsync(host, "Full report", new RootJob() {
                                @Override public BhGsfgRoot.Out run() { return BhGsfgDiag.fullReport(fd); }
                            });
                            break;
                        case 2:
                            runRootAsync(host, "Capture", new RootJob() {
                                @Override public BhGsfgRoot.Out run() { return BhGsfgDiag.startCapture(fd, BhGsfgDiag.AUTO_CAPTURE_SECONDS); }
                            });
                            break;
                        case 3:
                            runRootAsync(host, "Live findings", new RootJob() {
                                @Override public BhGsfgRoot.Out run() { return BhGsfgDiag.liveFindings(); }
                            });
                            break;
                        case 4:
                            runRootAsync(host, "Stop and pack", new RootJob() {
                                @Override public BhGsfgRoot.Out run() { return BhGsfgDiag.stopAndPack(fd); }
                            });
                            break;
                        default:
                            s.autoDiag = !s.autoDiag;
                            s.save(fd);
                            Toast.makeText(host, "Auto-capture " + (s.autoDiag ? "ON" : "OFF"), Toast.LENGTH_SHORT).show();
                            render(host);
                            break;
                    }
                }
            })
            .show();
    }

    private static void runRootAsync(final Activity host, final String title, final RootJob job) {
        Toast.makeText(host, title + ": running as root (grant the root prompt if it appears)...", Toast.LENGTH_LONG).show();
        new Thread(new Runnable() {
            @Override public void run() {
                BhGsfgRoot.Out o;
                try {
                    o = job.run();
                } catch (Throwable t) {
                    o = new BhGsfgRoot.Out(-1, "error: " + t, false);
                }
                final String shown = formatRoot(o);
                host.runOnUiThread(new Runnable() {
                    @Override public void run() { showText(host, title, shown); }
                });
            }
        }, "BhGsfgRootJob").start();
    }

    private static String formatRoot(BhGsfgRoot.Out o) {
        if (o.code == -1) {
            return "Root is not available to BannerHub. Grant root in your root manager (Magisk / KernelSU) and retry.\n\n" + o.text;
        }
        if (o.timedOut) {
            return "Timed out (no answer from su or the script took too long).\n\n" + o.text;
        }
        return o.text + (o.code != 0 ? "\n(exit code " + o.code + ")" : "");
    }

    private static String readSmall(File f) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] b = new byte[(int) Math.min(f.length(), 4096)];
            int n = in.read(b);
            return new String(b, 0, Math.max(n, 0), "UTF-8");
        } catch (IOException e) {
            return "(unreadable)\n";
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
        }
    }

    // ── view helpers ─────────────────────────────────────────────────────

    private static int dp(Activity a, int v) {
        return Math.round(a.getResources().getDisplayMetrics().density * v);
    }

    private static LinearLayout column(Activity a) {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = dp(a, 16);
        l.setPadding(p, dp(a, 8), p, dp(a, 8));
        return l;
    }

    private static TextView body(Activity a, String text) {
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextColor(COL_SUB);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        t.setPadding(0, dp(a, 4), 0, dp(a, 8));
        return t;
    }

    private static TextView colored(Activity a, String text, int color) {
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        t.setPadding(0, dp(a, 2), 0, dp(a, 8));
        return t;
    }

    private static TextView sectionHeader(Activity a, String text) {
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextColor(COL_ACCENT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(a, 12), 0, dp(a, 4));
        return t;
    }

    private static View row(Activity a, String label, String value, View.OnClickListener click) {
        LinearLayout r = new LinearLayout(a);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(a, 8), 0, dp(a, 8));
        r.setClickable(true);
        r.setOnClickListener(click);
        TextView l = new TextView(a);
        l.setText(label);
        l.setTextColor(COL_TEXT);
        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        TextView v = new TextView(a);
        v.setText(value);
        v.setTextColor(COL_SUB);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        r.addView(l);
        r.addView(v);
        return r;
    }
}
