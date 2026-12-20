// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client;

import io.github.iosmc.mod.BridgeProtocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Asynchronous token-authenticated loopback TCP client for iOS-MC Companion.
 * Holds double-buffered RGBA8888 frames for zero-allocation consumption on the render thread,
 * plus periodic keepalive ping/pong so stalled connections recover automatically.
 */
public final class BridgeClient {
    private static final Logger LOG = LoggerFactory.getLogger("iosmc");
    private static final int READ_WATCHDOG_MS = 10_000;
    private static final long PING_INTERVAL_NS = 3_000_000_000L;

    public static final class FrameSnapshot {
        public final int width;
        public final int height;
        public final int seq;
        public final int flags;
        public final byte[] rgba;

        FrameSnapshot(int width, int height, int seq, int flags, byte[] rgba) {
            this.width = width;
            this.height = height;
            this.seq = seq;
            this.flags = flags;
            this.rgba = rgba;
        }
    }

    public static final class AudioChunk {
        public final int sampleRate;
        public final int channels;
        public final byte[] pcm16;

        AudioChunk(int sampleRate, int channels, byte[] pcm16) {
            this.sampleRate = sampleRate;
            this.channels = channels;
            this.pcm16 = pcm16;
        }
    }

    private final IosMcConfig config;
    private final Object frameLock = new Object();
    private final LinkedBlockingQueue<byte[]> sendQueue = new LinkedBlockingQueue<>(128);
    private final ConcurrentLinkedQueue<AudioChunk> audioQueue = new ConcurrentLinkedQueue<>();

    private volatile boolean running;
    private volatile boolean connected;
    private volatile String status = "Idle (set token via /iosmc paste)";
    private volatile int nativeW, nativeH;
    private volatile int wantW, wantH, wantFps, wantFlags;
    private volatile long rxFrames;
    private volatile int rxFps;
    private volatile int rttMs = -1;
    private volatile int reconnectCount;

    private volatile int lastPingSeq;
    private volatile long lastPingSentNs;
    private volatile int activeCameraMode = BridgeProtocol.CAM_MODE_OFF;
    private volatile byte[] pendingCamPacket;

    private Socket activeSocket;
    private Thread netThread;

    private byte[] bufA = new byte[0];
    private byte[] bufB = new byte[0];
    private boolean writeToA = true;
    private FrameSnapshot latestFrame;
    private int lastConsumedSeq = -1;

    public BridgeClient(IosMcConfig config) {
        this.config = config;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        netThread = new Thread(this::loop, "iosmc-bridge-net");
        netThread.setDaemon(true);
        netThread.start();
    }

    public synchronized void reconnect() {
        Socket s = activeSocket;
        if (s != null) {
            try { s.close(); } catch (IOException ignored) {}
        }
        if (!running) start();
    }

    public synchronized void stop() {
        running = false;
        connected = false;
        Socket s = activeSocket;
        activeSocket = null;
        if (s != null) {
            try { s.close(); } catch (IOException ignored) {}
        }
        if (netThread != null) netThread.interrupt();
    }

    public boolean isConnected() {
        return connected;
    }

    public String status() {
        return status;
    }

    public int nativeWidth() {
        return nativeW;
    }

    public int nativeHeight() {
        return nativeH;
    }

    public long rxFrames() {
        return rxFrames;
    }

    public int rxFps() {
        return rxFps;
    }

    public int rttMs() {
        return rttMs;
    }

    public int reconnectCount() {
        return reconnectCount;
    }

    public int activeCameraMode() {
        return connected ? activeCameraMode : BridgeProtocol.CAM_MODE_OFF;
    }

    public void sendCameraFrame(int width, int height, int flags, byte[] nv12) {
        if (!connected || activeCameraMode == BridgeProtocol.CAM_MODE_OFF) return;
        pendingCamPacket = BridgeProtocol.encodeCameraFrame(width, height, flags, nv12);
    }

    public void sendMicPcm(byte[] pcm16le, int len) {
        if (!connected || len <= 0 || sendQueue.size() >= 48) return;
        sendQueue.offer(BridgeProtocol.encodeMicPcm(pcm16le, len));
    }

    public void requestStream(int w, int h, int fps, boolean audio, int orientation,
                              boolean mcCamera, boolean micReal, boolean micGame) {
        int flags = (audio ? BridgeProtocol.CFG_FLAG_AUDIO : 0)
                | BridgeProtocol.orientationFlags(orientation)
                | (mcCamera ? BridgeProtocol.CFG_FLAG_MC_CAMERA : 0)
                | (micReal ? BridgeProtocol.CFG_FLAG_MIC_REAL : 0)
                | (micGame ? BridgeProtocol.CFG_FLAG_MIC_GAME : 0);
        if (w == wantW && h == wantH && fps == wantFps && flags == wantFlags) return;
        wantW = w;
        wantH = h;
        wantFps = fps;
        wantFlags = flags;
        if (connected) {
            enqueue(BridgeProtocol.encodeConfig(w, h, fps, flags));
        }
    }

    public void sendTouch(int finger, int phase, float x, float y) {
        if (!connected) return;
        enqueue(BridgeProtocol.encodeTouch(finger, phase, x, y));
    }

    public void setVirtualGamepadAttached(boolean attach) {
        if (!connected) return;
        enqueue(BridgeProtocol.encodeGamepadDevice(0, attach));
    }

    public void sendGamepadState(int buttons, float lx, float ly, float rx, float ry, float lt, float rt) {
        if (!connected) return;
        enqueue(BridgeProtocol.encodeGamepadState(0, buttons, lx, ly, rx, ry, lt, rt));
    }

    public AudioChunk pollAudioChunk() {
        return audioQueue.poll();
    }

    public void clearAudioQueue() {
        audioQueue.clear();
    }

    public void sendConsumerKey(int usage, boolean down) {
        if (!connected) return;
        enqueue(BridgeProtocol.encodeKey(BridgeProtocol.PAGE_CONSUMER, usage, down));
    }

    public void tapHome() {
        sendConsumerKey(BridgeProtocol.USAGE_HOME, true);
        sendConsumerKey(BridgeProtocol.USAGE_HOME, false);
    }

    public void tapPower() {
        sendConsumerKey(BridgeProtocol.USAGE_POWER, true);
        sendConsumerKey(BridgeProtocol.USAGE_POWER, false);
    }

    public void tapVolumeUp() {
        sendConsumerKey(BridgeProtocol.USAGE_VOLUME_UP, true);
        sendConsumerKey(BridgeProtocol.USAGE_VOLUME_UP, false);
    }

    public void tapVolumeDown() {
        sendConsumerKey(BridgeProtocol.USAGE_VOLUME_DOWN, true);
        sendConsumerKey(BridgeProtocol.USAGE_VOLUME_DOWN, false);
    }

    /** Synthetic swipe gesture on finger 0 (runs asynchronously on a lightweight helper thread). */
    public void performSwipe(float x0, float y0, float x1, float y1, int steps, int stepMs, int holdEndMs) {
        if (!connected) return;
        Thread t = new Thread(() -> {
            try {
                sendTouch(0, BridgeProtocol.TOUCH_DOWN, x0, y0);
                for (int i = 1; i <= steps; i++) {
                    Thread.sleep(stepMs);
                    float u = (float) i / (float) steps;
                    sendTouch(0, BridgeProtocol.TOUCH_MOVE, x0 + (x1 - x0) * u, y0 + (y1 - y0) * u);
                }
                if (holdEndMs > 0) Thread.sleep(holdEndMs);
                sendTouch(0, BridgeProtocol.TOUCH_UP, x1, y1);
            } catch (InterruptedException ignored) {
                sendTouch(0, BridgeProtocol.TOUCH_CANCEL, x1, y1);
            }
        }, "iosmc-swipe");
        t.setDaemon(true);
        t.start();
    }

    public FrameSnapshot pollNewFrame() {
        synchronized (frameLock) {
            if (latestFrame == null || latestFrame.seq == lastConsumedSeq) return null;
            lastConsumedSeq = latestFrame.seq;
            return latestFrame;
        }
    }

    private void enqueue(byte[] pkt) {
        if (!sendQueue.offer(pkt)) {
            sendQueue.poll();
            sendQueue.offer(pkt);
        }
    }

    private void loop() {
        int backoffMs = 800;
        boolean everConnected = false;
        while (running) {
            String tok = config.token == null ? "" : config.token.trim();
            if (tok.isEmpty()) {
                status = "No pairing token (copy in Companion, run /iosmc paste)";
                sleepQuiet(1500);
                continue;
            }
            status = "Connecting to " + config.host + ":" + config.port + "...";
            Socket s = null;
            Thread writer = null;
            try {
                s = new Socket();
                s.connect(new InetSocketAddress(config.host, config.port), 1500);
                s.setTcpNoDelay(true);
                activeSocket = s;

                OutputStream out = s.getOutputStream();
                DataInputStream in = new DataInputStream(s.getInputStream());

                out.write(BridgeProtocol.encodeHello(tok));
                out.flush();

                s.setSoTimeout(3000);
                byte[] ack = new byte[8];
                in.readFully(ack);
                ByteBuffer ab = ByteBuffer.wrap(ack).order(ByteOrder.LITTLE_ENDIAN);
                int ackMagic = ab.getInt();
                if (ackMagic != BridgeProtocol.MAGIC_OK) {
                    throw new IOException("Handshake rejected (bad token or companion version)");
                }
                nativeW = ab.getShort() & 0xFFFF;
                nativeH = ab.getShort() & 0xFFFF;
                s.setSoTimeout(READ_WATCHDOG_MS);

                sendQueue.clear();
                sendQueue.offer(BridgeProtocol.encodeConfig(wantW, wantH, wantFps, wantFlags));
                connected = true;
                if (everConnected) reconnectCount++;
                everConnected = true;
                backoffMs = 800;
                status = "Connected (metal2vulkan)";
                LOG.info("Connected to iOS-MC Companion (native {}x{})", nativeW, nativeH);

                final Socket sockRef = s;
                writer = new Thread(() -> writerLoop(sockRef, out), "iosmc-bridge-tx");
                writer.setDaemon(true);
                writer.start();

                readLoop(in);
            } catch (IOException e) {
                status = "Reconnecting: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            } finally {
                connected = false;
                activeCameraMode = BridgeProtocol.CAM_MODE_OFF;
                pendingCamPacket = null;
                rxFps = 0;
                rttMs = -1;
                activeSocket = null;
                if (s != null) {
                    try { s.close(); } catch (IOException ignored) {}
                }
                if (writer != null) writer.interrupt();
            }
            sleepQuiet(backoffMs);
            backoffMs = Math.min(4000, backoffMs + 400);
        }
    }

    private void writerLoop(Socket s, OutputStream out) {
        long nextPingNs = System.nanoTime() + PING_INTERVAL_NS;
        int pingSeq = 1;
        try {
            while (running && connected && !s.isClosed()) {
                long pollMs = (activeCameraMode != BridgeProtocol.CAM_MODE_OFF) ? 12 : 250;
                byte[] pkt = sendQueue.poll(pollMs, TimeUnit.MILLISECONDS);
                if (pkt != null) {
                    out.write(pkt);
                    out.flush();
                }
                byte[] camPkt = pendingCamPacket;
                if (camPkt != null) {
                    pendingCamPacket = null;
                    out.write(camPkt);
                    out.flush();
                }
                long now = System.nanoTime();
                if (now >= nextPingNs) {
                    lastPingSeq = pingSeq;
                    lastPingSentNs = now;
                    out.write(BridgeProtocol.encodePing(pingSeq++));
                    out.flush();
                    nextPingNs = now + PING_INTERVAL_NS;
                }
            }
        } catch (IOException | InterruptedException ignored) {
            try { s.close(); } catch (IOException ignored2) {}
        }
    }

    private void readLoop(DataInputStream in) throws IOException {
        byte[] hdr20 = new byte[20];
        long secStart = System.nanoTime();
        int secCount = 0;
        while (running && connected) {
            in.readFully(hdr20, 0, 4);
            int magic = ByteBuffer.wrap(hdr20, 0, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            if (magic == BridgeProtocol.MAGIC_PONG) {
                in.readFully(hdr20, 4, 4);
                int seq = ByteBuffer.wrap(hdr20, 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
                if (seq == lastPingSeq && lastPingSentNs > 0L) {
                    long dtMs = Math.max(0L, (System.nanoTime() - lastPingSentNs) / 1_000_000L);
                    rttMs = (int) Math.min(9999L, dtMs);
                }
                continue;
            }
            if (magic == BridgeProtocol.MAGIC_CAM_STATE) {
                in.readFully(hdr20, 4, 4);
                activeCameraMode = ByteBuffer.wrap(hdr20, 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
                if (activeCameraMode == BridgeProtocol.CAM_MODE_OFF) {
                    pendingCamPacket = null;
                }
                LOG.info("iOS virtual camera mode -> {}", activeCameraMode);
                continue;
            }
            if (magic == BridgeProtocol.MAGIC_AUDIO) {
                in.readFully(hdr20, 4, 8);
                ByteBuffer ab = ByteBuffer.wrap(hdr20, 4, 8).order(ByteOrder.LITTLE_ENDIAN);
                int rate = ab.getShort() & 0xFFFF;
                int ch = ab.getShort() & 0xFFFF;
                int len = ab.getInt();
                if (len <= 0 || len > 65536 || (ch != 1 && ch != 2) || rate < 8000) {
                    throw new IOException("Invalid audio packet rate=" + rate + " ch=" + ch + " len=" + len);
                }
                byte[] pcm = new byte[len];
                in.readFully(pcm);
                while (audioQueue.size() >= 14) audioQueue.poll();
                audioQueue.offer(new AudioChunk(rate, ch, pcm));
                continue;
            }
            if (magic != BridgeProtocol.MAGIC_FRAME) {
                throw new IOException("Unexpected packet magic 0x" + Integer.toHexString(magic));
            }
            in.readFully(hdr20, 4, 16);
            BridgeProtocol.FrameHeader fh = BridgeProtocol.decodeFrameHeader(hdr20);
            int expected = fh.width() * fh.height() * 4;
            if (fh.width() <= 0 || fh.height() <= 0 || fh.width() > 1280 || fh.height() > 2560 || fh.byteLen() != expected) {
                throw new IOException("Invalid frame dimensions " + fh.width() + "x" + fh.height() + " len=" + fh.byteLen());
            }
            byte[] target;
            if (writeToA) {
                if (bufA.length != expected) bufA = new byte[expected];
                target = bufA;
            } else {
                if (bufB.length != expected) bufB = new byte[expected];
                target = bufB;
            }
            in.readFully(target, 0, expected);
            writeToA = !writeToA;
            synchronized (frameLock) {
                latestFrame = new FrameSnapshot(fh.width(), fh.height(), fh.seq(), fh.flags(), target);
            }
            rxFrames++;
            secCount++;
            long now = System.nanoTime();
            if (now - secStart >= 1_000_000_000L) {
                rxFps = secCount;
                secCount = 0;
                secStart = now;
            }
        }
    }

    private static void sleepQuiet(int ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }
}
