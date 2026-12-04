package com.xj.winemu.framegen;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Cooperative control-block writer. The launcher's in-game overlay writes the same
 * 11-byte file (verified on-device: toggling frame generation wrote enable=0 / multiplier=4
 * into bytes 2 / 8). Forcing our values every second made the two writers fight, so
 * this merges instead: the file's current bytes are the starting point and only the
 * fields the user asked this feature to control are changed.
 *
 * <ul>
 *   <li><b>enable</b> (byte 2): follows the in-game toggle, unless {@code forceOn}.</li>
 *   <li><b>multiplier</b> (byte 8), fixed mode: in-game x2 / x3 pass through (capped at the
 *       configured maximum); the in-game maximum (x4 or above) means "the configured
 *       multiplier" (up to x6). Adaptive mode ignores the in-game multiplier.</li>
 *   <li><b>flow scale</b> (bytes 3-7): ours, unless {@code flowFromStock}.</li>
 *   <li><b>source FPS limit</b> (bytes 0-1): the in-game limit unless the settings override it.</li>
 * </ul>
 * The merge is idempotent (merge(merge(x)) == merge(x)), so it never flaps and never
 * rewrites a file that already matches.
 *
 * <p>Pure Java, unit-tested off-device.
 */
public final class BhGsfgMerge {

    /** Highest multiplier the launcher's own slider offers. */
    public static final int STOCK_MAX = 4;

    private BhGsfgMerge() {}

    public static byte[] merge(BhGsfgSettings s, byte[] current) {
        byte[] cur = new byte[BhGsfgControlBlock.SIZE];
        if (current != null) System.arraycopy(current, 0, cur, 0, Math.min(current.length, cur.length));
        byte[] out = Arrays.copyOf(cur, cur.length);
        ByteBuffer b = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);

        if (!s.followStock) {
            // Authoritative mode: on-device capture showed the launcher's sidebar does not reliably reach the engine
            // (and its slider stops at x4), so the BannerHub panel / dialog own every field.
            b.putShort(0, (short) Math.max(0, Math.min(s.sourceFpsLimit, 0xFFFF)));   // 0 = unlimited
            out[2] = (byte) (s.fgOn ? 1 : 0);
            b.putFloat(3, BhGsfgControlBlock.clampFlow(s.flowScale));
            out[7] = 0;
            if (s.adaptive) {
                out[8] = 0;
                b.putShort(9, (short) Math.max(1, Math.min(0xFFFF, s.targetFps)));
            } else {
                out[8] = (byte) Math.max(BhGsfgControlBlock.MULT_MIN, Math.min(BhGsfgControlBlock.MULT_MAX, s.multiplier));
                b.putShort(9, (short) 0);
            }
            return out;
        }

        // source FPS limit
        if (s.sourceFpsLimit > 0) b.putShort(0, (short) Math.min(s.sourceFpsLimit, 0xFFFF));

        // enable
        if (s.forceOn) out[2] = 1;

        // flow scale + reserved byte
        if (!s.flowFromStock) {
            b.putFloat(3, BhGsfgControlBlock.clampFlow(s.flowScale));
            out[7] = 0;
        }

        // multiplier / adaptive
        if (s.adaptive) {
            int tgt = Math.max(1, Math.min(0xFFFF, s.targetFps));
            out[8] = 0;
            b.putShort(9, (short) tgt);
        } else {
            int stock = cur[8] & 0xFF;
            int max = Math.max(BhGsfgControlBlock.MULT_MIN, Math.min(BhGsfgControlBlock.MULT_MAX, s.multiplier));
            int eff;
            if (stock >= STOCK_MAX) eff = max;                                   // in-game max = configured max
            else if (stock >= BhGsfgControlBlock.MULT_MIN) eff = Math.min(stock, max);
            else eff = max;                                                      // unset / adaptive leftover
            out[8] = (byte) eff;
            b.putShort(9, (short) 0);
        }
        return out;
    }
}
