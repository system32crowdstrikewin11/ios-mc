// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Little-endian wire protocol shared with companion/java/McBridgeServer.java and iDroid's
 * kernel/hostlink.h ('IDTC' / 'IDKY') and VolumeKeys.java (Consumer page HID usages).
 * Pure Java for unit testability.
 */
public final class BridgeProtocol {
    public static final int PROTOCOL_VERSION = 1;
    public static final int DEFAULT_PORT = 27045;

    public static final int MAGIC_HELLO     = 0x42434D49; // 'IMCB'
    public static final int MAGIC_OK        = 0x4B4F434D; // 'MCOK'
    public static final int MAGIC_CFG       = 0x4746434D; // 'MCFG'
    public static final int MAGIC_FRAME     = 0x5246434D; // 'MCFR'
    public static final int MAGIC_PING      = 0x4950434D; // 'MCPI'
    public static final int MAGIC_PONG      = 0x4F50434D; // 'MCPO'
    public static final int MAGIC_CAM_STATE = 0x5343434D; // 'MCCS' (Companion -> MC)
    public static final int MAGIC_CAM_FRAME = 0x4643434D; // 'MCCF' (MC -> Companion)
    public static final int MAGIC_TOUCH     = 0x43544449; // 'IDTC'
    public static final int MAGIC_KEY       = 0x594B4449; // 'IDKY'

    public static final int TOUCH_DOWN   = 0;
    public static final int TOUCH_MOVE   = 1;
    public static final int TOUCH_UP     = 2;
    public static final int TOUCH_CANCEL = 3;

    // HID Consumer Page (0x0C) usages verified against iDroid VolumeKeys.java:9
    public static final int PAGE_CONSUMER     = 0x0C;
    public static final int USAGE_POWER       = 0x30;
    public static final int USAGE_HOME        = 0x40;
    public static final int USAGE_VOLUME_UP   = 0xE9;
    public static final int USAGE_VOLUME_DOWN = 0xEA;

    public static final int CFG_FLAG_AUDIO     = 1 << 0;
    public static final int CFG_FLAG_LANDSCAPE = 1 << 1;
    public static final int CFG_FLAG_MC_CAMERA = 1 << 2;

    public static final int FRAME_FLAG_GPU     = 1 << 0;
    public static final int FRAME_FLAG_UPRIGHT = 1 << 1;

    public static final int CAM_MODE_OFF        = 0;
    public static final int CAM_MODE_BACK       = 5;
    public static final int CAM_MODE_BACK_WIDE  = 6;
    public static final int CAM_MODE_FRONT      = 7;

    public static final int VCAM_WIDTH  = 640;
    public static final int VCAM_HEIGHT = 480;
    public static final int VCAM_NV12_LEN = VCAM_WIDTH * VCAM_HEIGHT * 3 / 2;

    private BridgeProtocol() {}

    public static float clamp01(float v) {
        if (Float.isNaN(v) || v < 0f) return 0f;
        return Math.min(1f, v);
    }

    public static byte[] encodeHello(String token) {
        byte[] tok = (token == null ? "" : token.trim()).getBytes(StandardCharsets.US_ASCII);
        ByteBuffer buf = ByteBuffer.allocate(8 + tok.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(MAGIC_HELLO)
                .putShort((short) PROTOCOL_VERSION)
                .putShort((short) tok.length)
                .put(tok);
        return buf.array();
    }

    public static byte[] encodeConfig(int width, int height, int maxFps, int flags) {
        ByteBuffer buf = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(MAGIC_CFG)
                .putShort((short) Math.max(0, width))
                .putShort((short) Math.max(0, height))
                .putShort((short) Math.max(0, Math.min(60, maxFps)))
                .putShort((short) flags)
                .putInt(0);
        return buf.array();
    }

    public static byte[] encodeTouch(int finger, int phase, float x, float y) {
        ByteBuffer buf = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(MAGIC_TOUCH)
                .putInt(finger)
                .putInt(phase)
                .putFloat(clamp01(x))
                .putFloat(clamp01(y));
        return buf.array();
    }

    public static byte[] encodeKey(int usagePage, int usage, boolean down) {
        ByteBuffer buf = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(MAGIC_KEY)
                .putInt(usagePage)
                .putInt(usage)
                .putInt(down ? 1 : 0)
                .putInt(0);
        return buf.array();
    }

    public static byte[] encodePing(int seq) {
        ByteBuffer buf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(MAGIC_PING).putInt(seq);
        return buf.array();
    }

    public static byte[] encodeCameraFrame(int width, int height, int flags, byte[] nv12) {
        ByteBuffer buf = ByteBuffer.allocate(16 + nv12.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(MAGIC_CAM_FRAME)
                .putShort((short) width)
                .putShort((short) height)
                .putInt(flags)
                .putInt(nv12.length)
                .put(nv12);
        return buf.array();
    }

    public record FrameHeader(int width, int height, int seq, int flags, int byteLen) {}

    public static FrameHeader decodeFrameHeader(byte[] hdr20) {
        if (hdr20 == null || hdr20.length < 20) {
            throw new IllegalArgumentException("short frame header");
        }
        ByteBuffer b = ByteBuffer.wrap(hdr20).order(ByteOrder.LITTLE_ENDIAN);
        int magic = b.getInt();
        if (magic != MAGIC_FRAME) {
            throw new IllegalArgumentException("unexpected magic: 0x" + Integer.toHexString(magic));
        }
        int w = b.getShort() & 0xFFFF;
        int h = b.getShort() & 0xFFFF;
        int seq = b.getInt();
        int flags = b.getInt();
        int len = b.getInt();
        return new FrameHeader(w, h, seq, flags, len);
    }
}
