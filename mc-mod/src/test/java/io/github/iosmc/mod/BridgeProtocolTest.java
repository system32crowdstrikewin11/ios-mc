// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class BridgeProtocolTest {
    @Test
    void helloEncodingMatchesCompanionSpec() {
        byte[] pkt = BridgeProtocol.encodeHello("0123456789abcdef0123456789abcdef");
        assertEquals(40, pkt.length);
        ByteBuffer b = ByteBuffer.wrap(pkt).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(BridgeProtocol.MAGIC_HELLO, b.getInt());
        assertEquals(1, b.getShort() & 0xFFFF);
        assertEquals(32, b.getShort() & 0xFFFF);
    }

    @Test
    void configEncodingIncludesAudioFlag() {
        byte[] pkt = BridgeProtocol.encodeConfig(320, 692, 30, BridgeProtocol.CFG_FLAG_AUDIO);
        assertEquals(16, pkt.length);
        ByteBuffer b = ByteBuffer.wrap(pkt).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(BridgeProtocol.MAGIC_CFG, b.getInt());
        assertEquals(320, b.getShort() & 0xFFFF);
        assertEquals(692, b.getShort() & 0xFFFF);
        assertEquals(30, b.getShort() & 0xFFFF);
        assertEquals(BridgeProtocol.CFG_FLAG_AUDIO, b.getShort() & 0xFFFF);
        assertEquals(0, b.getInt());
    }

    @Test
    void touchClampsNormalizedCoordinates() {
        byte[] pkt = BridgeProtocol.encodeTouch(0, BridgeProtocol.TOUCH_DOWN, -0.5f, 1.8f);
        assertEquals(20, pkt.length);
        ByteBuffer b = ByteBuffer.wrap(pkt).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(BridgeProtocol.MAGIC_TOUCH, b.getInt());
        assertEquals(0, b.getInt());
        assertEquals(BridgeProtocol.TOUCH_DOWN, b.getInt());
        assertEquals(0.0f, b.getFloat(), 1e-6f);
        assertEquals(1.0f, b.getFloat(), 1e-6f);
    }

    @Test
    void volumeKeyEncodingMatchesHidConsumerUsages() {
        byte[] up = BridgeProtocol.encodeKey(BridgeProtocol.PAGE_CONSUMER, BridgeProtocol.USAGE_VOLUME_UP, true);
        ByteBuffer b = ByteBuffer.wrap(up).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(BridgeProtocol.MAGIC_KEY, b.getInt());
        assertEquals(0x0C, b.getInt());
        assertEquals(0xE9, b.getInt());
        assertEquals(1, b.getInt());
        assertEquals(0, b.getInt());
    }

    @Test
    void frameHeaderRoundTrip() {
        ByteBuffer b = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(BridgeProtocol.MAGIC_FRAME)
                .putShort((short) 640)
                .putShort((short) 1384)
                .putInt(42)
                .putInt(BridgeProtocol.FRAME_FLAG_GPU | BridgeProtocol.FRAME_FLAG_UPRIGHT)
                .putInt(640 * 1384 * 4);
        BridgeProtocol.FrameHeader h = BridgeProtocol.decodeFrameHeader(b.array());
        assertEquals(640, h.width());
        assertEquals(1384, h.height());
        assertEquals(42, h.seq());
        assertEquals(3, h.flags());
        assertEquals(640 * 1384 * 4, h.byteLen());
    }

    @Test
    void phoneColorDefaultsToPurpleAndCyclesCleanly() {
        assertEquals(IosPhoneColor.PURPLE, IosPhoneColor.byId(null));
        assertEquals(IosPhoneColor.PURPLE, IosPhoneColor.byId("unknown"));
        assertEquals(IosPhoneColor.MIDNIGHT, IosPhoneColor.byId("MIDNIGHT"));
        IosPhoneColor cur = IosPhoneColor.PURPLE;
        for (int i = 0; i < IosPhoneColor.values().length; i++) {
            cur = cur.next();
        }
        assertEquals(IosPhoneColor.PURPLE, cur);
    }

    @Test
    void orientationAndMicFlagsEncodeCleanly() {
        assertEquals(0, BridgeProtocol.orientationFlags(BridgeProtocol.ORIENT_PORTRAIT));
        assertEquals(BridgeProtocol.CFG_FLAG_LANDSCAPE, BridgeProtocol.orientationFlags(BridgeProtocol.ORIENT_LANDSCAPE_LEFT));
        assertEquals(BridgeProtocol.CFG_FLAG_LANDSCAPE_RIGHT, BridgeProtocol.orientationFlags(BridgeProtocol.ORIENT_LANDSCAPE_RIGHT));

        byte[] pcm = new byte[]{1, 2, 3, 4};
        byte[] pkt = BridgeProtocol.encodeMicPcm(pcm, 4);
        assertEquals(12, pkt.length);
        ByteBuffer b = ByteBuffer.wrap(pkt).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(BridgeProtocol.MAGIC_MIC_PCM, b.getInt());
        assertEquals(4, b.getInt());
        assertEquals(1, b.get());
        assertEquals(2, b.get());
    }
}
