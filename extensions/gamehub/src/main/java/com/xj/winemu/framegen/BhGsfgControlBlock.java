package com.xj.winemu.framegen;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The 11-byte control block that GameHub's libGameScopeV2.so (GSFG 1.1) maps
 * from the file named by {@code GAMESCOPE_CONTROL_PATH} (PROT_READ, MAP_SHARED,
 * read live every frame — no inotify, no reopen).
 *
 * <p>Layout, reverse-engineered from the engine's AArch64 code
 * (ConfigureFrameInterpolation / the "Source FPS limit" path), little endian:
 * <pre>
 *   off  size  field
 *   0    u16   source FPS limit (0 = unlimited)
 *   2    u8    interpolation enabled (any non-zero value)
 *   3    f32   flow scale; the engine clamps it to [0.2, 1.0], NaN/inf -> 0.6,
 *              motion resolution = scale * 100 %
 *   7    u8    reserved (not read by the analysed build)
 *   8    u8    multiplier, clamped by the engine to [2, 6];
 *              0 = adaptive mode (uses the target FPS below)
 *   9    u16   adaptive target FPS (only consulted when byte 8 == 0)
 * </pre>
 * Adaptive mode picks the highest multiplier (up to 6x) the GPU can sustain to
 * reach the target FPS; fixed mode always generates (multiplier - 1) frames.
 *
 * <p>Pure Java, no Android dependencies, so it is unit-testable off-device.
 */
public final class BhGsfgControlBlock {

    public static final int SIZE = 11;

    public static final int   MULT_MIN = 2;
    public static final int   MULT_MAX = 6;
    public static final float FLOW_MIN = 0.2f;
    public static final float FLOW_MAX = 1.0f;
    public static final int   DEFAULT_ADAPTIVE_TARGET = 60;

    public int     sourceFpsLimit = 0;
    public boolean enabled        = false;
    public float   flowScale      = 0.5f;
    /** 0 = adaptive (see {@link #targetFps}), otherwise 2..6. */
    public int     multiplier     = 2;
    public int     targetFps      = 0;

    public byte[] toBytes() {
        ByteBuffer b = ByteBuffer.allocate(SIZE).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort(0, (short) clamp(sourceFpsLimit, 0, 0xFFFF));
        b.put(2, (byte) (enabled ? 1 : 0));
        b.putFloat(3, clampFlow(flowScale));
        b.put(7, (byte) 0);
        if (multiplier <= 0) {
            int tgt = clamp(targetFps, 1, 0xFFFF);
            if (targetFps <= 0) tgt = DEFAULT_ADAPTIVE_TARGET;
            b.put(8, (byte) 0);
            b.putShort(9, (short) tgt);
        } else {
            b.put(8, (byte) clamp(multiplier, MULT_MIN, MULT_MAX));
            b.putShort(9, (short) 0);
        }
        return b.array();
    }

    /** Decode (diagnostics only). Returns null when the buffer is too short. */
    public static BhGsfgControlBlock fromBytes(byte[] raw) {
        if (raw == null || raw.length < SIZE) return null;
        ByteBuffer b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        BhGsfgControlBlock c = new BhGsfgControlBlock();
        c.sourceFpsLimit = b.getShort(0) & 0xFFFF;
        c.enabled        = b.get(2) != 0;
        c.flowScale      = b.getFloat(3);
        c.multiplier     = b.get(8) & 0xFF;
        c.targetFps      = b.getShort(9) & 0xFFFF;
        return c;
    }

    /** Human-readable summary, e.g. "on x6 flow=0.50 srcLimit=off". */
    public String describe() {
        StringBuilder sb = new StringBuilder();
        sb.append(enabled ? "on " : "off ");
        if (multiplier <= 0) sb.append("adaptive->").append(targetFps).append("fps");
        else sb.append('x').append(multiplier);
        sb.append(" flow=").append(String.format(java.util.Locale.US, "%.2f", flowScale));
        sb.append(" srcLimit=").append(sourceFpsLimit == 0 ? "off" : String.valueOf(sourceFpsLimit));
        return sb.toString();
    }

    public static String hex(byte[] raw) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; raw != null && i < raw.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format(java.util.Locale.US, "%02x", raw[i] & 0xFF));
        }
        return sb.toString();
    }

    public static float clampFlow(float f) {
        if (Float.isNaN(f) || Float.isInfinite(f)) return 0.6f;
        return Math.max(FLOW_MIN, Math.min(FLOW_MAX, f));
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
