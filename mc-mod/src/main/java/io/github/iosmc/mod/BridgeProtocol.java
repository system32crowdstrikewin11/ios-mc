// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Little-endian wire protocol shared with companion/java/McBridgeServer.java and iDroid's
 * kernel/hostlink.h ('IDTC' / 'IDKY' / 'IDGD' / 'IDGP') and VolumeKeys.java.
 * Pure Java for unit testability.
 */
public final class BridgeProtocol {
    public static final int PROTOCOL_VERSION = 1;
    public static final int DEFAULT_PORT = 27045;

    public static final int MAGIC_HELLO       = 0x42434D49; // 'IMCB'
    public static final int MAGIC_OK          = 0x4B4F434D; // 'MCOK'
    public static final int MAGIC_CFG         = 0x4746434D; // 'MCFG'
    public static final int MAGIC_FRAME       = 0x5246434D; // 'MCFR'
    public static final int MAGIC_PING        = 0x4950434D; // 'MCPI'
    public static final int MAGIC_PONG        = 0x4F50434D; // 'MCPO'
    public static final int MAGIC_AUDIO       = 0x5541434D; // 'MCAU' (Companion -> MC PCM16)
    public static final int MAGIC_MIC_PCM     = 0x434D434D; // 'MCMC' (MC -> Companion 48kHz mono PCM16)
    public static final int MAGIC_CAM_STATE   = 0x5343434D; // 'MCCS' (Companion -> MC)
    public static final int MAGIC_CAM_FRAME   = 0x4643434D; // 'MCCF' (MC -> Companion)
    public static final int MAGIC_TOUCH       = 0x43544449; // 'IDTC'
    public static final int MAGIC_KEY         = 0x594B4449; // 'IDKY'
    public static final int MAGIC_GAMEPAD_DEV = 0x44474449; // 'IDGD' (188 bytes total)
    public static final int MAGIC_GAMEPAD     = 0x50474449; // 'IDGP' (32 bytes total)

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

    // Gamepad button bitmasks (hostlink.h 'IDGP')
    public static final int GP_A      = 1 << 0;
    public static final int GP_B      = 1 << 1;
    public static final int GP_X      = 1 << 2;
    public static final int GP_Y      = 1 << 3;
    public static final int GP_LB     = 1 << 4;
    public static final int GP_RB     = 1 << 5;
    public static final int GP_L3     = 1 << 8;
    public static final int GP_R3     = 1 << 9;
    public static final int GP_UP     = 1 << 12;
    public static final int GP_DOWN   = 1 << 13;
    public static final int GP_LEFT   = 1 << 14;
    public static final int GP_RIGHT  = 1 << 15;
    public static final int GP_MENU   = 1 << 16;

    public static final int CFG_FLAG_AUDIO           = 1 << 0;
    public static final int CFG_FLAG_LANDSCAPE       = 1 << 1;
    public static final int CFG_FLAG_MC_CAMERA       = 1 << 2;
    public static final int CFG_FLAG_LANDSCAPE_RIGHT = 1 << 3;
    public static final int CFG_FLAG_MIC_REAL        = 1 << 4;
    public static final int CFG_FLAG_MIC_GAME        = 1 << 5;

    public static final int ORIENT_PORTRAIT        = 0;
    public static final int ORIENT_LANDSCAPE_LEFT  = 1;
    public static final int ORIENT_LANDSCAPE_RIGHT = 2;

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

    public static float clampAxis(float v) {
        if (Float.isNaN(v)) return 0f;
        return Math.max(-1f, Math.min(1f, v));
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

    public static int orientationFlags(int orientation) {
        if (orientation == ORIENT_LANDSCAPE_LEFT) return CFG_FLAG_LANDSCAPE;
        if (orientation == ORIENT_LANDSCAPE_RIGHT) return CFG_FLAG_LANDSCAPE_RIGHT;
        return 0;
    }

    public static byte[] encodeMicPcm(byte[] pcm16le, int len) {
        int n = Math.max(0, Math.min(len, pcm16le == null ? 0 : pcm16le.length));
        ByteBuffer buf = ByteBuffer.allocate(8 + n).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(MAGIC_MIC_PCM).putInt(n);
        if (n > 0) buf.put(pcm16le, 0, n);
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

    /** 188-byte IDGD virtual controller attach/detach packet (hostlink.h DeviceInfo). */
    public static byte[] encodeGamepadDevice(int slot, boolean attach) {
        ByteBuffer buf = ByteBuffer.allocate(188).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(MAGIC_GAMEPAD_DEV).putInt(slot & 0xFF);
        if (attach) {
            buf.putInt(0x045E).putInt(0x02FD).putInt(1); // Xbox Wireless Controller, flags=present
            byte[] uuid = "iosmc-virtual-gamepad-0".getBytes(StandardCharsets.UTF_8);
            byte[] name = "Xbox Wireless Controller".getBytes(StandardCharsets.UTF_8);
            byte[] u40 = new byte[40];
            byte[] n128 = new byte[128];
            System.arraycopy(uuid, 0, u40, 0, Math.min(uuid.length, 39));
            System.arraycopy(name, 0, n128, 0, Math.min(name.length, 127));
            buf.put(u40).put(n128);
        } else {
            buf.put(new byte[180]);
        }
        return buf.array();
    }

    /** 32-byte IDGP virtual controller state packet. */
    public static byte[] encodeGamepadState(int slot, int buttons, float lx, float ly, float rx, float ry, float lt, float rt) {
        ByteBuffer buf = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(MAGIC_GAMEPAD)
                .putInt(((slot & 0xFF) << 24) | (buttons & 0x00FFFFFF))
                .putFloat(clampAxis(lx))
                .putFloat(clampAxis(ly))
                .putFloat(clampAxis(rx))
                .putFloat(clampAxis(ry))
                .putFloat(clamp01(lt))
                .putFloat(clamp01(rt));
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
