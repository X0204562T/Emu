package com.xj.winemu.framegen;

import android.app.Activity;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.Locale;

/**
 * In-game GSFG control panel (our own "sidebar"). The launcher's built-in sidebar lives in the closed plugin:
 * its frame-generation slider stops at x4 and, per on-device capture, its enable / multiplier changes do not
 * reliably reach the engine. This panel writes the same settings file the dialog uses
 * ({@link BhGsfgSettings}); the session watcher applies them to the control file within ~250 ms.
 *
 * <p>Same attach technique as the existing perf overlay (an application-panel sub-window using the activity's
 * window token, deferred until the decor view has one), so it behaves the same on 6.3.1. A small chip sits at the
 * left edge ("GSFG x6" / "GSFG Auto" / "GSFG OFF"); tapping it expands: on/off, multiplier x2-x6 / Auto,
 * flow preset (Eco ... Max) and FPS limit. A touch outside collapses it.
 */
public final class BhFrameGenPanel {

    private static final String TAG = "BhGsfgPanel";

    private static final int COL_BG     = 0xEE161B22;
    private static final int COL_CHIP   = 0xFF2B3340;
    private static final int COL_SEL    = 0xFF1E88E5;
    private static final int COL_ON     = 0xFF2E7D32;
    private static final int COL_OFF    = 0xFFC62828;
    private static final int COL_TEXT   = 0xFFEFEFEF;
    private static final int COL_SUB    = 0xFF9AA0AC;

    static final String[] FLOW_NAMES  = { "Eco", "Flow", "Bal", "Boost", "Clear", "Max" };
    static final float[]  FLOW_VALUES = { 0.25f, 0.35f, 0.50f, 0.60f, 0.75f, 1.00f };
    static final int[]    LIMITS      = { 0, 20, 24, 30, 40, 45, 60 };
    static final int      AUTO_TARGET = 120;

    private static Panel current;

    private BhFrameGenPanel() {}

    public static void attach(final Activity activity) {
        try {
            if (activity == null) return;
            File fd = BhFrameGenController.filesDirOf(activity);
            BhGsfgSettings s = BhGsfgSettings.load(fd);
            if (!s.enabled) {
                detach(activity);
                return;
            }
            Panel cur = current;
            if (cur != null && cur.act == activity && cur.attached) {
                cur.refresh();
                return;
            }
            if (cur != null) cur.detach();
            final Panel p = new Panel(activity, fd);
            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (decor == null) return;
            Runnable doAttach = new Runnable() {
                @Override public void run() {
                    if (p.attachToWindow()) current = p;
                }
            };
            if (decor.getWindowToken() != null) doAttach.run();
            else decor.post(doAttach);
        } catch (Throwable t) {
            Log.w(TAG, "attach failed", t);
        }
    }

    public static void detach(final Activity activity) {
        try {
            final Panel p = current;
            if (p == null || (activity != null && p.act != activity)) return;
            current = null;
            Runnable r = new Runnable() {
                @Override public void run() { p.detach(); }
            };
            if (Looper.myLooper() == Looper.getMainLooper()) r.run();
            else p.act.runOnUiThread(r);
        } catch (Throwable t) {
            Log.w(TAG, "detach failed", t);
        }
    }

    /** Label for the collapsed chip, e.g. "GSFG x6". Pure; unit-tested. */
    static String chipLabel(BhGsfgSettings s) {
        if (s.followStock) return "GSFG (sidebar)";
        if (!s.fgOn) return "GSFG OFF";
        return s.adaptive ? "GSFG Auto" : "GSFG \u00d7" + s.multiplier;
    }

    // ── the panel ────────────────────────────────────────────────────────

    private static final class Panel {
        final Activity act;
        final File fd;
        WindowManager wm;
        WindowManager.LayoutParams params;
        LinearLayout root;
        TextView chip;
        LinearLayout body;
        boolean expanded;
        boolean attached;

        TextView fgBtn;
        TextView[] multBtns = new TextView[6];
        TextView[] flowBtns = new TextView[FLOW_NAMES.length];
        TextView[] limitBtns = new TextView[LIMITS.length];

        Panel(Activity a, File fd) {
            this.act = a;
            this.fd = fd;
        }

        int dp(int v) {
            return Math.round(act.getResources().getDisplayMetrics().density * v);
        }

        boolean attachToWindow() {
            try {
                wm = act.getWindowManager();
                IBinder token = act.getWindow() != null && act.getWindow().getDecorView() != null
                        ? act.getWindow().getDecorView().getWindowToken() : null;
                if (wm == null || token == null) return false;

                root = new LinearLayout(act);
                root.setOrientation(LinearLayout.VERTICAL);

                chip = chip("GSFG", COL_BG, COL_TEXT);
                chip.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { setExpanded(!expanded); }
                });
                root.addView(chip);

                body = new LinearLayout(act);
                body.setOrientation(LinearLayout.VERTICAL);
                body.setBackground(round(COL_BG, 12));
                body.setPadding(dp(10), dp(8), dp(10), dp(10));
                body.setVisibility(View.GONE);
                buildBody();
                root.addView(body);

                root.setOnTouchListener(new View.OnTouchListener() {
                    @Override public boolean onTouch(View v, MotionEvent e) {
                        if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE && expanded) setExpanded(false);
                        return false;
                    }
                });

                params = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                        PixelFormat.TRANSLUCENT);
                params.gravity = Gravity.TOP | Gravity.START;
                params.token = token;
                params.x = dp(2);
                params.y = dp(96);
                wm.addView(root, params);
                attached = true;
                refresh();
                Log.i(TAG, "panel attached");
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "attachToWindow failed", t);
                return false;
            }
        }

        void detach() {
            try {
                if (attached && wm != null && root != null) wm.removeView(root);
            } catch (Throwable ignored) {
            }
            attached = false;
        }

        void setExpanded(boolean e) {
            expanded = e;
            body.setVisibility(e ? View.VISIBLE : View.GONE);
            refresh();
        }

        // ── layout ──

        void buildBody() {
            // row 1: title + on/off
            LinearLayout top = row();
            TextView title = label("GSFG 1.1");
            title.setTextColor(COL_TEXT);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            fgBtn = chip("ON", COL_ON, COL_TEXT);
            fgBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    BhGsfgSettings s = BhGsfgSettings.load(fd);
                    s.fgOn = !s.fgOn;
                    s.save(fd);
                    refresh();
                }
            });
            top.addView(fgBtn);
            body.addView(top);

            // multiplier
            body.addView(label("Multiplier"));
            LinearLayout mr = row();
            for (int i = 0; i < 6; i++) {
                final int idx = i;
                multBtns[i] = chip(i < 5 ? "\u00d7" + (i + 2) : "Auto", COL_CHIP, COL_TEXT);
                multBtns[i].setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        BhGsfgSettings s = BhGsfgSettings.load(fd);
                        if (idx == 5) {
                            s.adaptive = true;
                            s.targetFps = AUTO_TARGET;
                        } else {
                            s.adaptive = false;
                            s.multiplier = idx + 2;
                        }
                        s.fgOn = true;
                        s.save(fd);
                        refresh();
                    }
                });
                mr.addView(multBtns[i]);
            }
            body.addView(mr);

            // flow preset
            body.addView(label("Flow scale / preset"));
            LinearLayout fr = row();
            for (int i = 0; i < FLOW_NAMES.length; i++) {
                final int idx = i;
                flowBtns[i] = chip(FLOW_NAMES[i], COL_CHIP, COL_TEXT);
                flowBtns[i].setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        BhGsfgSettings s = BhGsfgSettings.load(fd);
                        s.flowFromStock = false;
                        s.flowScale = FLOW_VALUES[idx];
                        s.save(fd);
                        refresh();
                    }
                });
                fr.addView(flowBtns[i]);
            }
            body.addView(fr);

            // fps limit
            body.addView(label("Game FPS limit"));
            LinearLayout lr = row();
            for (int i = 0; i < LIMITS.length; i++) {
                final int idx = i;
                limitBtns[i] = chip(LIMITS[i] == 0 ? "Off" : String.valueOf(LIMITS[i]), COL_CHIP, COL_TEXT);
                limitBtns[i].setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        BhGsfgSettings s = BhGsfgSettings.load(fd);
                        s.sourceFpsLimit = LIMITS[idx];
                        s.save(fd);
                        refresh();
                    }
                });
                lr.addView(limitBtns[i]);
            }
            body.addView(lr);

            TextView hint = label("Applies within a fraction of a second. Output tops out near the display rate - "
                    + "pick the multiplier that lands near 120 fps (about \u00d73 for a 36 fps game).");
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
            body.addView(hint);
        }

        void refresh() {
            try {
                BhGsfgSettings s = BhGsfgSettings.load(fd);
                chip.setText(chipLabel(s));
                chip.setBackground(round(s.followStock ? COL_BG : (s.fgOn ? COL_ON : COL_OFF), 10));
                if (!expanded) return;
                fgBtn.setText(s.fgOn ? "ON" : "OFF");
                fgBtn.setBackground(round(s.fgOn ? COL_ON : COL_OFF, 8));
                for (int i = 0; i < 6; i++) {
                    boolean sel = i == 5 ? s.adaptive : (!s.adaptive && s.multiplier == i + 2);
                    multBtns[i].setBackground(round(sel ? COL_SEL : COL_CHIP, 8));
                }
                for (int i = 0; i < FLOW_NAMES.length; i++) {
                    boolean sel = !s.flowFromStock && Math.abs(s.flowScale - FLOW_VALUES[i]) < 0.02f;
                    flowBtns[i].setBackground(round(sel ? COL_SEL : COL_CHIP, 8));
                }
                for (int i = 0; i < LIMITS.length; i++) {
                    limitBtns[i].setBackground(round(s.sourceFpsLimit == LIMITS[i] ? COL_SEL : COL_CHIP, 8));
                }
            } catch (Throwable t) {
                Log.w(TAG, "refresh failed", t);
            }
        }

        // ── view helpers ──

        LinearLayout row() {
            LinearLayout r = new LinearLayout(act);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            return r;
        }

        TextView label(String text) {
            TextView t = new TextView(act);
            t.setText(text);
            t.setTextColor(COL_SUB);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            t.setPadding(0, dp(6), 0, dp(2));
            return t;
        }

        TextView chip(String text, int bg, int fg) {
            TextView t = new TextView(act);
            t.setText(text);
            t.setTextColor(fg);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(9), dp(6), dp(9), dp(6));
            t.setBackground(round(bg, 8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(2), dp(2), dp(2), dp(2));
            t.setLayoutParams(lp);
            return t;
        }

        GradientDrawable round(int color, int radiusDp) {
            GradientDrawable g = new GradientDrawable();
            g.setColor(color);
            g.setCornerRadius(dp(radiusDp));
            return g;
        }
    }
}
