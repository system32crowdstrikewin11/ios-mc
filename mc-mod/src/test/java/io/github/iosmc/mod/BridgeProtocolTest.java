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
    void configEncodingIs16Bytes() {
        byte[] pkt = BridgeProtocol.encodeConfig(320, 692, 30, 0);
        assertEquals(16, pkt.length);
        ByteBuffer b = ByteBuffer.wrap(pkt).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(BridgeProtocol.MAGIC_CFG, b.getInt());
        assertEquals(320, b.getShort() & 0xFFFF);
        assertEquals(692, b.getShort() & 0xFFFF);
        assertEquals(30, b.getShort() & 0xFFFF);
        assertEquals(0, b.getShort() & 0xFFFF);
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
}
