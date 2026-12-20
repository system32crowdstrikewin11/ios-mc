// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.companion;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;

/**
 * Opt-in, token-authenticated localhost TCP bridge (127.0.0.1:27045) for the Minecraft 1.21.1
 * Fabric client mod. Streams GPU-rendered metal2vulkan frames tapped from DisplayLink, keeps
 * iOS AudioLink active in the background while Minecraft is displaying the phone, lets gpu-host
 * sleep when the iPhone is holstered, and relays touch/HID inputs to ikernel's panel.sock.
 */
final class McBridgeServer {
    private static final String TAG = "iOSMCBridge";
    static final String PREF_ENABLED = "mc_bridge_enabled";
    static final String PREF_TOKEN = "mc_bridge_token";
    static final String PREF_MIC_REAL = "mc_mic_real";
    static final String PREF_MIC_GAME = "mc_mic_game";
    static final int DEFAULT_PORT = 27045;

    private static final int MAGIC_HELLO = 0x42434D49; // 'IMCB'
    private static final int MAGIC_OK    = 0x4B4F434D; // 'MCOK'
    private static final int MAGIC_CFG   = 0x4746434D; // 'MCFG'
    private static final int MAGIC_FRAME = 0x5246434D; // 'MCFR'
    private static final int MAGIC_PING      = 0x4950434D; // 'MCPI'
    private static final int MAGIC_PONG      = 0x4F50434D; // 'MCPO'
    private static final int MAGIC_AUDIO       = 0x5541434D; // 'MCAU'
    private static final int MAGIC_MIC_PCM     = 0x434D434D; // 'MCMC' (MC -> Companion 48kHz mono PCM16)
    private static final int MAGIC_CAM_STATE   = 0x5343434D; // 'MCCS'
    private static final int MAGIC_CAM_FRAME   = 0x4643434D; // 'MCCF'
    private static final int MAGIC_GAMEPAD_DEV = 0x44474449; // 'IDGD'
    private static final int MAGIC_GAMEPAD     = 0x50474449; // 'IDGP'
    private static final int MAGIC_TOUCH = 0x43544449; // 'IDTC' (kernel/hostlink.h)
    private static final int MAGIC_KEY   = 0x594B4449; // 'IDKY' (kernel/hostlink.h)
    private static final int MAGIC_TIME  = 0x4D544449; // 'IDTM' (kernel/hostlink.h)
    private static final int MAGIC_NOPIC = 0x504E4449; // 'IDNP' (kernel/hostlink.h)

    private static final int CFG_FLAG_AUDIO           = 1 << 0;
    private static final int CFG_FLAG_LANDSCAPE       = 1 << 1;
    private static final int CFG_FLAG_MC_CAMERA       = 1 << 2;
    private static final int CFG_FLAG_LANDSCAPE_RIGHT = 1 << 3;
    private static final int CFG_FLAG_MIC_REAL        = 1 << 4;
    private static final int CFG_FLAG_MIC_GAME        = 1 << 5;

    private static final int ORIENT_PORTRAIT        = 0;
    private static final int ORIENT_LANDSCAPE_LEFT  = 1;
    private static final int ORIENT_LANDSCAPE_RIGHT = 2;

    private static final Object LOCK = new Object();
    private static final Object STREAM_LOCK = new Object();
    private static Context appContext;
    private static volatile boolean running;
    private static volatile boolean clientConnected;
    private static volatile boolean mainForeground;
    private static volatile int reqW, reqH, reqFps;
    private static volatile boolean reqAudio;
    private static volatile int reqOrient = ORIENT_PORTRAIT;
    private static volatile boolean reqMcCamera = true;
    private static volatile boolean reqMicReal = true;
    private static volatile boolean reqMicGame = false;
    private static volatile int activeW, activeH, activeFps;
    private static volatile boolean activeAudio;
    private static OutputStream activeOut;
    private static Object activeWriteLock;
    private static ServerSocket server;
    private static Socket activeClient;
    private static Thread acceptThread;
    private static BridgeAudioStream bridgeAudio;

    private McBridgeServer() {}

    static boolean isEnabled(Context c) {
        return c.getSharedPreferences("panel", Context.MODE_PRIVATE).getBoolean(PREF_ENABLED, false);
    }

    static void setEnabled(Context c, boolean enabled) {
        c.getSharedPreferences("panel", Context.MODE_PRIVATE).edit().putBoolean(PREF_ENABLED, enabled).apply();
        if (enabled) start(c);
        else stop();
    }

    static boolean isMicRealEnabled(Context c) {
        return c.getSharedPreferences("panel", Context.MODE_PRIVATE).getBoolean(PREF_MIC_REAL, true);
    }

    static void setMicRealEnabled(Context c, boolean enabled) {
        c.getSharedPreferences("panel", Context.MODE_PRIVATE).edit().putBoolean(PREF_MIC_REAL, enabled).apply();
        reqMicReal = enabled;
        MicLink.setRouting(reqMicReal, reqMicGame);
    }

    static boolean isMicGameEnabled(Context c) {
        return c.getSharedPreferences("panel", Context.MODE_PRIVATE).getBoolean(PREF_MIC_GAME, false);
    }

    static void setMicGameEnabled(Context c, boolean enabled) {
        c.getSharedPreferences("panel", Context.MODE_PRIVATE).edit().putBoolean(PREF_MIC_GAME, enabled).apply();
        reqMicGame = enabled;
        MicLink.setRouting(reqMicReal, reqMicGame);
    }

    static synchronized String token(Context c) {
        SharedPreferences prefs = c.getSharedPreferences("panel", Context.MODE_PRIVATE);
        String tok = prefs.getString(PREF_TOKEN, null);
        if (tok == null || tok.length() != 32) {
            tok = regenerateToken(c);
        }
        return tok;
    }

    static synchronized String regenerateToken(Context c) {
        byte[] raw = new byte[16];
        new SecureRandom().nextBytes(raw);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : raw) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        String tok = sb.toString();
        c.getSharedPreferences("panel", Context.MODE_PRIVATE).edit().putString(PREF_TOKEN, tok).apply();
        disconnectClient();
        return tok;
    }

    static void copyTokenToClipboard(Context c) {
        ClipboardManager cm = c.getSystemService(ClipboardManager.class);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("iOS-MC Bridge Token", token(c)));
        }
    }

    /** Applies fullscreen-safe low-res scaling preset: 390pt @ 2x (stock iPhone 14 width) + 60 Hz cap. */
    static void applyLowResPreset(Context c) {
        c.getSharedPreferences(PhoneDisplay.PREFS, Context.MODE_PRIVATE).edit()
                .putInt(PhoneDisplay.WIDTH, 390)
                .putInt(PhoneDisplay.SCALE, 2)
                .commit();
        Gpu.RefreshMode.HZ60.save(c);
    }

    /** Tracks whether MainActivity is foregrounded so enlarged Companion has zero bridge GL/audio overhead. */
    static void setMainForeground(boolean foreground) {
        synchronized (LOCK) {
            mainForeground = foreground;
            reconcileStreamLocked();
        }
    }

    private static void syncBridgeAudioLocked() {
        boolean want = running && clientConnected && activeAudio && !mainForeground
                && appContext != null && activeOut != null && activeWriteLock != null;
        if (want) {
            if (bridgeAudio == null) {
                BridgeAudioStream a = new BridgeAudioStream(appContext, activeOut, activeWriteLock);
                a.start();
                bridgeAudio = a;
                Log.i(TAG, "Foreground OpenAL audio bridge stream started");
            }
        } else if (bridgeAudio != null) {
            bridgeAudio.stop();
            bridgeAudio = null;
            Log.i(TAG, "Foreground OpenAL audio bridge stream stopped");
        }
    }

    private static void reconcileStreamLocked() {
        // Pause GLES frame tap when iPhone is holstered OR while Companion itself is enlarged/foregrounded.
        boolean streamOn = running && clientConnected && !mainForeground && reqW > 0 && reqH > 0 && reqFps > 0;
        activeW = streamOn ? reqW : 0;
        activeH = streamOn ? reqH : 0;
        activeFps = streamOn ? Math.max(1, Math.min(60, reqFps)) : 0;
        activeAudio = streamOn && reqAudio;
        DisplayLink.setBridgeConfig(streamOn, activeW, activeH, activeFps);
        syncBridgeAudioLocked();
        synchronized (STREAM_LOCK) {
            STREAM_LOCK.notifyAll();
        }
    }

    static boolean isVirtualCameraActive() {
        return running && clientConnected && !mainForeground && reqMcCamera;
    }

    static void onIosCameraModeChanged(int mode) {
        final OutputStream out;
        final Object wlock;
        synchronized (LOCK) {
            out = activeOut;
            wlock = activeWriteLock;
        }
        if (out == null || wlock == null || !clientConnected) return;
        final byte[] pkt = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(MAGIC_CAM_STATE).putInt(mode).array();
        new Thread(() -> {
            try {
                synchronized (wlock) {
                    out.write(pkt);
                    out.flush();
                }
            } catch (IOException ignored) {}
        }, "mc-cam-state-tx").start();
    }

    /** Synthetic 152-byte MotionSample for MotionLink so iOS auto-rotates to match Minecraft's phone orientation. */
    static byte[] virtualMotionSample() {
        if (!running || !clientConnected || mainForeground) return null;
        final int orient = reqOrient;
        final long now = android.os.SystemClock.elapsedRealtimeNanos();
        // Valid bits: Accelerometer (0), Gyro (1), Gravity (3), Linear (4), Rotation (5)
        final int mask = (1 << 0) | (1 << 1) | (1 << 3) | (1 << 4) | (1 << 5);
        final float gx = orient == ORIENT_LANDSCAPE_LEFT ? 9.80665f
                : (orient == ORIENT_LANDSCAPE_RIGHT ? -9.80665f : 0f);
        final float gy = orient == ORIENT_PORTRAIT ? 9.80665f : 0f;
        final float gz = 0f;
        ByteBuffer data = ByteBuffer.allocate(152).order(ByteOrder.LITTLE_ENDIAN);
        data.putInt(mask).putInt(3).putLong(now);
        for (int i = 0; i < 6; i++) data.putLong(now);
        // Accelerometer, Gyro, Magnetometer, Gravity, Linear
        data.putFloat(gx).putFloat(gy).putFloat(gz);
        data.putFloat(0f).putFloat(0f).putFloat(0f);
        data.putFloat(0f).putFloat(0f).putFloat(0f);
        data.putFloat(gx).putFloat(gy).putFloat(gz);
        data.putFloat(0f).putFloat(0f).putFloat(0f);
        // CMQuaternion [x, y, z, w]: Portrait upright, Landscape Left (90 deg CCW), Landscape Right (90 deg CW)
        if (orient == ORIENT_LANDSCAPE_LEFT) {
            data.putFloat(0.5f).putFloat(-0.5f).putFloat(0.5f).putFloat(0.5f);
        } else if (orient == ORIENT_LANDSCAPE_RIGHT) {
            data.putFloat(0.5f).putFloat(0.5f).putFloat(-0.5f).putFloat(0.5f);
        } else {
            data.putFloat(0.70710678f).putFloat(0f).putFloat(0f).putFloat(0.70710678f);
        }
        data.putFloat(-1f).putFloat(-1f);
        return data.array();
    }

    private static void applyStreamState(int w, int h, int fps, boolean audio, int orient,
                                         boolean mcCamera, boolean micReal, boolean micGame) {
        synchronized (LOCK) {
            reqW = w;
            reqH = h;
            reqFps = fps;
            reqAudio = audio;
            reqOrient = orient;
            reqMcCamera = mcCamera;
            reqMicReal = micReal;
            reqMicGame = micGame;
            reconcileStreamLocked();
        }
        MicLink.setRouting(micReal, micGame);
        if (isVirtualCameraActive()) {
            CameraLink.onBridgeVirtualCameraReady();
        }
    }

    static String statusSummary(Context c) {
        if (!isEnabled(c)) return "Off (opt-in localhost bridge)";
        if (clientConnected) {
            if (activeW > 0 && activeH > 0) {
                return String.format(Locale.US, "Connected · %dx%d @ %d fps · Audio %s (127.0.0.1:%d)",
                        activeW, activeH, activeFps, activeAudio ? "On" : "Muted", DEFAULT_PORT);
            }
            return "Connected · Idle (iPhone holstered)";
        }
        return "Listening on 127.0.0.1:" + DEFAULT_PORT + " · Waiting for Minecraft";
    }

    static void syncWithPreference(Context c) {
        if (isEnabled(c)) start(c);
        else stop();
    }

    static void start(Context c) {
        Context app = c.getApplicationContext();
        reqMicReal = isMicRealEnabled(app);
        reqMicGame = isMicGameEnabled(app);
        MicLink.setRouting(reqMicReal, reqMicGame);
        MicLink.setBridgeBackground(app, true);
        synchronized (LOCK) {
            appContext = app;
            if (running) return;
            running = true;
            acceptThread = new Thread(McBridgeServer::acceptLoop, "mc-bridge-accept");
            acceptThread.start();
        }
    }

    static void stop() {
        ServerSocket ss;
        Socket cl;
        Context app;
        synchronized (LOCK) {
            running = false;
            clientConnected = false;
            activeAudio = false;
            syncBridgeAudioLocked();
            ss = server;
            server = null;
            cl = activeClient;
            activeClient = null;
            app = appContext;
        }
        MicLink.clearGameAudio();
        MicLink.setBridgeBackground(app, false);
        activeW = activeH = activeFps = 0;
        DisplayLink.setBridgeConfig(false, 0, 0, 0);
        synchronized (STREAM_LOCK) {
            STREAM_LOCK.notifyAll();
        }
        closeQuiet(cl);
        closeQuiet(ss);
    }

    private static void disconnectClient() {
        Socket cl;
        synchronized (LOCK) {
            cl = activeClient;
            activeClient = null;
        }
        closeQuiet(cl);
    }

    private static void acceptLoop() {
        try {
            InetAddress lo = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
            ServerSocket ss = new ServerSocket(DEFAULT_PORT, 4, lo);
            ss.setReuseAddress(true);
            synchronized (LOCK) {
                if (!running) {
                    closeQuiet(ss);
                    return;
                }
                server = ss;
            }
            Log.i(TAG, "Minecraft bridge listening on 127.0.0.1:" + DEFAULT_PORT);
            while (running) {
                Socket s = ss.accept();
                s.setTcpNoDelay(true);
                handleClient(s);
            }
        } catch (IOException e) {
            if (running) Log.w(TAG, "bridge accept loop ended", e);
        } finally {
            clientConnected = false;
            synchronized (LOCK) {
                activeOut = null;
                activeWriteLock = null;
            }
            applyStreamState(0, 0, 0, false, ORIENT_PORTRAIT, true, reqMicReal, false);
        }
    }

    private static void handleClient(Socket s) {
        Socket prev;
        synchronized (LOCK) {
            prev = activeClient;
            activeClient = s;
        }
        closeQuiet(prev);

        final Object writeLock = new Object();
        final PanelRelay panelRelay = new PanelRelay(appContext);
        Thread frameSender = null;
        try {
            s.setSoTimeout(3000);
            DataInputStream in = new DataInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();

            byte[] hello = new byte[8];
            in.readFully(hello);
            ByteBuffer hb = ByteBuffer.wrap(hello).order(ByteOrder.LITTLE_ENDIAN);
            int magic = hb.getInt();
            int version = hb.getShort() & 0xFFFF;
            int tokLen = hb.getShort() & 0xFFFF;
            if (magic != MAGIC_HELLO || version != 1 || tokLen <= 0 || tokLen > 128) {
                Log.w(TAG, "bridge handshake invalid");
                return;
            }
            byte[] gotTok = new byte[tokLen];
            in.readFully(gotTok);
            byte[] wantTok = token(appContext).getBytes(StandardCharsets.US_ASCII);
            if (!MessageDigest.isEqual(gotTok, wantTok)) {
                Log.w(TAG, "bridge token mismatch");
                try { Thread.sleep(500); } catch (InterruptedException ignored) {}
                return;
            }
            s.setSoTimeout(0);

            long frameSz = DisplayLink.frameSize();
            int natW = (int) (frameSz >>> 32);
            int natH = (int) (frameSz & 0xFFFFFFFFL);
            ByteBuffer ok = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(MAGIC_OK).putShort((short) natW).putShort((short) natH);
            synchronized (writeLock) {
                out.write(ok.array());
                out.flush();
            }

            synchronized (LOCK) {
                activeOut = out;
                activeWriteLock = writeLock;
            }
            clientConnected = true;
            applyStreamState(320, 692, 30, true, ORIENT_PORTRAIT, true, isMicRealEnabled(appContext), isMicGameEnabled(appContext));
            int curCamMode = CameraLink.activeMode();
            if (curCamMode != 0) {
                onIosCameraModeChanged(curCamMode);
            }
            Log.i(TAG, "Minecraft client authenticated");

            final Socket clientSock = s;
            frameSender = new Thread(() -> sendFramesLoop(clientSock, out, writeLock), "mc-bridge-frames");
            frameSender.start();

            byte[] word = new byte[4];
            byte[] body12 = new byte[12];
            byte[] body16 = new byte[16];
            while (running && !s.isClosed()) {
                in.readFully(word);
                int pktMagic = ByteBuffer.wrap(word).order(ByteOrder.LITTLE_ENDIAN).getInt();
                if (pktMagic == MAGIC_CFG) {
                    in.readFully(body12);
                    ByteBuffer b = ByteBuffer.wrap(body12).order(ByteOrder.LITTLE_ENDIAN);
                    int rw = b.getShort() & 0xFFFF;
                    int rh = b.getShort() & 0xFFFF;
                    int fps = b.getShort() & 0xFFFF;
                    int flags = b.getShort() & 0xFFFF;
                    b.getInt();   // reserved
                    int orient = (flags & CFG_FLAG_LANDSCAPE_RIGHT) != 0 ? ORIENT_LANDSCAPE_RIGHT
                            : ((flags & CFG_FLAG_LANDSCAPE) != 0 ? ORIENT_LANDSCAPE_LEFT : ORIENT_PORTRAIT);
                    boolean mReal = (flags & CFG_FLAG_MIC_REAL) != 0;
                    boolean mGame = (flags & CFG_FLAG_MIC_GAME) != 0;
                    if (appContext != null) {
                        appContext.getSharedPreferences("panel", Context.MODE_PRIVATE).edit()
                                .putBoolean(PREF_MIC_REAL, mReal)
                                .putBoolean(PREF_MIC_GAME, mGame)
                                .apply();
                    }
                    applyStreamState(rw, rh, fps,
                            (flags & CFG_FLAG_AUDIO) != 0,
                            orient,
                            (flags & CFG_FLAG_MC_CAMERA) != 0,
                            mReal, mGame);
                } else if (pktMagic == MAGIC_TOUCH) {
                    in.readFully(body16);
                    panelRelay.sendTimedPacket(MAGIC_TOUCH, body16);
                } else if (pktMagic == MAGIC_KEY) {
                    in.readFully(body16);
                    panelRelay.sendRawPacket(MAGIC_KEY, body16);
                } else if (pktMagic == MAGIC_GAMEPAD_DEV) {
                    byte[] body184 = new byte[184];
                    in.readFully(body184);
                    panelRelay.sendVarPacket(MAGIC_GAMEPAD_DEV, body184);
                } else if (pktMagic == MAGIC_GAMEPAD) {
                    byte[] body28 = new byte[28];
                    in.readFully(body28);
                    panelRelay.sendTimedVarPacket(MAGIC_GAMEPAD, body28);
                } else if (pktMagic == MAGIC_PING) {
                    byte[] seqBytes = new byte[4];
                    in.readFully(seqBytes);
                    ByteBuffer pong = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(MAGIC_PONG).put(seqBytes);
                    synchronized (writeLock) {
                        out.write(pong.array());
                        out.flush();
                    }
                } else if (pktMagic == MAGIC_CAM_FRAME) {
                    in.readFully(body12);
                    ByteBuffer cb = ByteBuffer.wrap(body12).order(ByteOrder.LITTLE_ENDIAN);
                    int cw = cb.getShort() & 0xFFFF;
                    int ch = cb.getShort() & 0xFFFF;
                    cb.getInt(); // camFlags
                    int clen = cb.getInt();
                    if (clen <= 0 || clen > 1920 * 1080 * 2) {
                        Log.w(TAG, "invalid cam frame len=" + clen);
                        break;
                    }
                    byte[] nv12 = new byte[clen];
                    in.readFully(nv12);
                    CameraLink.pushVirtualFrame(cw, ch, nv12);
                } else if (pktMagic == MAGIC_MIC_PCM) {
                    byte[] lenBytes = new byte[4];
                    in.readFully(lenBytes);
                    int mlen = ByteBuffer.wrap(lenBytes).order(ByteOrder.LITTLE_ENDIAN).getInt();
                    if (mlen <= 0 || mlen > 16384 || (mlen & 1) != 0) {
                        Log.w(TAG, "invalid mic pcm len=" + mlen);
                        break;
                    }
                    byte[] pcm = new byte[mlen];
                    in.readFully(pcm);
                    MicLink.pushGameAudio(pcm, mlen);
                } else {
                    Log.w(TAG, "unknown bridge packet: 0x" + Integer.toHexString(pktMagic));
                    break;
                }
            }
        } catch (IOException e) {
            Log.i(TAG, "Minecraft client disconnected: " + e.getMessage());
        } finally {
            clientConnected = false;
            synchronized (LOCK) {
                activeOut = null;
                activeWriteLock = null;
            }
            MicLink.clearGameAudio();
            boolean savedReal = appContext == null || isMicRealEnabled(appContext);
            applyStreamState(0, 0, 0, false, ORIENT_PORTRAIT, true, savedReal, false);
            panelRelay.close();
            closeQuiet(s);
            if (frameSender != null) {
                frameSender.interrupt();
                try { frameSender.join(500); } catch (InterruptedException ignored) {}
            }
            synchronized (LOCK) {
                if (activeClient == s) activeClient = null;
            }
        }
    }

    private static void sendFramesLoop(Socket s, OutputStream out, Object writeLock) {
        int cap = 640 * 1384 * 4;
        ByteBuffer direct = ByteBuffer.allocateDirect(cap);
        byte[] copyBuf = new byte[cap];
        int[] meta = new int[4]; // [0]=lastSeq(in/out), [1]=w, [2]=h, [3]=flags
        byte[] hdr = new byte[20];
        ByteBuffer hdrBuf = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);

        while (running && !s.isClosed() && clientConnected) {
            if (activeW <= 0 || activeH <= 0 || activeFps <= 0) {
                synchronized (STREAM_LOCK) {
                    while (running && !s.isClosed() && clientConnected
                            && (activeW <= 0 || activeH <= 0 || activeFps <= 0)) {
                        try {
                            STREAM_LOCK.wait(250);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }
                continue;
            }
            int n = DisplayLink.waitBridgeFrame(direct, meta, 250);
            if (n == -1) {
                int need = meta[1] * meta[2] * 4;
                if (need > 0 && need <= 1280 * 2560 * 4) {
                    direct = ByteBuffer.allocateDirect(need);
                    copyBuf = new byte[need];
                }
                continue;
            }
            if (n <= 0) continue;
            direct.position(0);
            direct.get(copyBuf, 0, n);
            hdrBuf.clear();
            hdrBuf.putInt(MAGIC_FRAME)
                    .putShort((short) meta[1])
                    .putShort((short) meta[2])
                    .putInt(meta[0])
                    .putInt(meta[3])
                    .putInt(n);
            try {
                synchronized (writeLock) {
                    out.write(hdr, 0, 20);
                    out.write(copyBuf, 0, n);
                    out.flush();
                }
            } catch (IOException e) {
                closeQuiet(s);
                break;
            }
        }
    }

    /** Relays touch/HID packets into ikernel's private Unix panel.sock (same UID). */
    private static final class PanelRelay {
        private final Context ctx;
        private HostSocket sock;
        private OutputStream out;

        PanelRelay(Context ctx) {
            this.ctx = ctx;
        }

        private synchronized boolean ensureConnected() {
            if (sock != null && out != null) return true;
            try {
                File path = PanelLink.socketPath(ctx);
                if (!path.exists()) return false;
                HostSocket hs = HostSocket.connect(path);
                OutputStream os = hs.getOutputStream();
                // Tell hostlink not to scan GPU-presented frames on this input-only socket.
                ByteBuffer nopic = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(MAGIC_NOPIC).putInt(1).putInt(0).putInt(0).putInt(0);
                os.write(nopic.array());
                os.flush();
                sock = hs;
                out = os;
                final java.io.InputStream is = hs.getInputStream();
                Thread drain = new Thread(() -> {
                    byte[] sink = new byte[4096];
                    try {
                        while (is.read(sink) >= 0) {
                            // Discard IDPW/IDSR responses so ikernel's send buffer never blocks.
                        }
                    } catch (IOException ignored) {}
                }, "mc-bridge-panel-drain");
                drain.setDaemon(true);
                drain.start();
                return true;
            } catch (IOException e) {
                close();
                return false;
            }
        }

        synchronized void sendTimedPacket(int magic, byte[] body16) {
            if (!ensureConnected()) return;
            try {
                long nanos = System.nanoTime();
                ByteBuffer pkt = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(MAGIC_TIME).putLong(nanos).putLong(0L)
                        .putInt(magic).put(body16, 0, 16);
                out.write(pkt.array());
                out.flush();
            } catch (IOException e) {
                close();
            }
        }

        synchronized void sendRawPacket(int magic, byte[] body16) {
            if (!ensureConnected()) return;
            try {
                ByteBuffer pkt = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(magic).put(body16, 0, 16);
                out.write(pkt.array());
                out.flush();
            } catch (IOException e) {
                close();
            }
        }

        synchronized void sendVarPacket(int magic, byte[] body) {
            if (!ensureConnected()) return;
            try {
                ByteBuffer pkt = ByteBuffer.allocate(4 + body.length).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(magic).put(body);
                out.write(pkt.array());
                out.flush();
            } catch (IOException e) {
                close();
            }
        }

        synchronized void sendTimedVarPacket(int magic, byte[] body) {
            if (!ensureConnected()) return;
            try {
                long nanos = System.nanoTime();
                ByteBuffer pkt = ByteBuffer.allocate(24 + body.length).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(MAGIC_TIME).putLong(nanos).putLong(0L)
                        .putInt(magic).put(body);
                out.write(pkt.array());
                out.flush();
            } catch (IOException e) {
                close();
            }
        }

        synchronized void close() {
            closeQuiet(sock);
            sock = null;
            out = null;
        }
    }

    /** Reads iOS PCM audio from audio.sock, preserves frame alignment, converts to PCM16, and streams MCAU to OpenAL. */
    private static final class BridgeAudioStream {
        private static final int IDAU = 0x55414449;
        private final Context ctx;
        private final OutputStream out;
        private final Object writeLock;
        private volatile boolean active = true;
        private volatile HostSocket sock;
        private Thread thread;

        BridgeAudioStream(Context ctx, OutputStream out, Object writeLock) {
            this.ctx = ctx;
            this.out = out;
            this.writeLock = writeLock;
        }

        void start() {
            thread = new Thread(this::run, "mc-bridge-audio");
            thread.setDaemon(true);
            thread.start();
        }

        void stop() {
            active = false;
            closeQuiet(sock);
            if (thread != null) thread.interrupt();
        }

        private void run() {
            byte[] hdr = new byte[16];
            byte[] pktHdr = new byte[12];
            ByteBuffer pktHdrBuf = ByteBuffer.wrap(pktHdr).order(ByteOrder.LITTLE_ENDIAN);
            while (active && running && clientConnected) {
                try (HostSocket hs = HostSocket.connect(AudioLink.socketPath(ctx))) {
                    sock = hs;
                    DataInputStream in = new DataInputStream(hs.getInputStream());
                    in.readFully(hdr);
                    ByteBuffer h = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
                    int magic = h.getInt(), rate = h.getInt(), ch = h.getInt(), bits = h.getInt();
                    if (magic != IDAU || (bits != 16 && bits != 32) || ch < 1 || ch > 2 || rate < 8000) {
                        throw new IOException("bad audio header: magic=0x" + Integer.toHexString(magic)
                                + " rate=" + rate + " ch=" + ch + " bits=" + bits);
                    }
                    Log.i(TAG, "BridgeAudioStream connected: " + rate + " Hz, " + ch + " ch, " + bits + "-bit");
                    int inFrame = ch * (bits / 8);
                    int chunkFrames = Math.max(128, rate / 50); // ~20 ms
                    byte[] raw = new byte[chunkFrames * inFrame];
                    byte[] pcm16 = new byte[chunkFrames * ch * 2];
                    int carry = 0;
                    boolean loggedFirst = false;
                    while (active && running && clientConnected) {
                        int n = in.read(raw, carry, raw.length - carry);
                        if (n <= 0) break;
                        int total = carry + n;
                        int usable = total - (total % inFrame);
                        int rem = total - usable;
                        if (usable <= 0) {
                            carry = rem;
                            continue;
                        }
                        int outLen;
                        if (bits == 16) {
                            System.arraycopy(raw, 0, pcm16, 0, usable);
                            outLen = usable;
                        } else {
                            int samples = usable / 4;
                            ByteBuffer fb = ByteBuffer.wrap(raw, 0, usable).order(ByteOrder.LITTLE_ENDIAN);
                            for (int i = 0; i < samples; i++) {
                                float f = fb.getFloat();
                                if (Float.isNaN(f)) f = 0f;
                                int s = Math.round(Math.max(-1f, Math.min(1f, f)) * 32767f);
                                pcm16[i * 2] = (byte) (s & 0xFF);
                                pcm16[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
                            }
                            outLen = samples * 2;
                        }
                        if (rem > 0) System.arraycopy(raw, usable, raw, 0, rem);
                        carry = rem;

                        if (!loggedFirst) {
                            loggedFirst = true;
                            Log.i(TAG, "BridgeAudioStream streaming first MCAU packet (" + outLen + " bytes)");
                        }
                        pktHdrBuf.clear();
                        pktHdrBuf.putInt(MAGIC_AUDIO).putShort((short) rate).putShort((short) ch).putInt(outLen);
                        synchronized (writeLock) {
                            out.write(pktHdr, 0, 12);
                            out.write(pcm16, 0, outLen);
                            out.flush();
                        }
                    }
                } catch (IOException e) {
                    if (!active) break;
                    Log.d(TAG, "BridgeAudioStream reconnect: " + e.getMessage());
                    try { Thread.sleep(400); } catch (InterruptedException ie) { break; }
                } finally {
                    sock = null;
                }
            }
        }
    }
    private static void closeQuiet(java.io.Closeable c) {
        if (c == null) return;
        try { c.close(); } catch (IOException ignored) {}
    }

    private static final String ICONS_CACHE_REL =
            "root/private/var/containers/Shared/SystemGroup/"
            + "systemgroup.com.apple.lsd.iconscache/Library/Caches/com.apple.IconsCache";

    static File iconsCacheRoot(Context c) {
        return new File(Kernel.home(c), ICONS_CACHE_REL);
    }

    private static final class CacheStats {
        int dirs;
        int files;
        long bytes;
        final StringBuilder listing = new StringBuilder();
    }

    private static CacheStats scanIconsCache(File base) {
        CacheStats st = new CacheStats();
        if (!base.exists() || !base.isDirectory()) {
            st.listing.append("Path not created yet:\n").append(base.getAbsolutePath());
            return st;
        }
        File[] children = base.listFiles();
        if (children == null || children.length == 0) {
            st.listing.append("com.apple.IconsCache is empty.");
            return st;
        }
        java.util.Arrays.sort(children, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        int shown = 0;
        for (File child : children) {
            if (child.isDirectory()) {
                st.dirs++;
                File[] sub = child.listFiles();
                int subCount = 0;
                long subBytes = 0;
                if (sub != null) {
                    java.util.Arrays.sort(sub, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                    for (File f : sub) {
                        if (f.isFile()) {
                            subCount++;
                            subBytes += f.length();
                        } else if (f.isDirectory()) {
                            subCount += countFilesRecursive(f);
                            subBytes += sumBytesRecursive(f);
                        }
                    }
                }
                st.files += subCount;
                st.bytes += subBytes;
                st.listing.append("[DIR] ").append(child.getName())
                        .append(" (").append(subCount).append(" files, ")
                        .append(formatBytes(subBytes)).append(")\n");
                if (sub != null) {
                    for (File f : sub) {
                        if (shown >= 60) {
                            st.listing.append("  ... (more files hidden)\n");
                            break;
                        }
                        st.listing.append("  • ").append(f.getName());
                        if (f.isFile()) {
                            st.listing.append(" (").append(formatBytes(f.length())).append(")");
                        }
                        st.listing.append("\n");
                        shown++;
                    }
                }
            } else {
                st.files++;
                st.bytes += child.length();
                if (shown < 60) {
                    st.listing.append("• ").append(child.getName())
                            .append(" (").append(formatBytes(child.length())).append(")\n");
                    shown++;
                }
            }
        }
        return st;
    }

    private static int countFilesRecursive(File dir) {
        File[] list = dir.listFiles();
        if (list == null) return 0;
        int n = 0;
        for (File f : list) n += f.isDirectory() ? countFilesRecursive(f) : 1;
        return n;
    }

    private static long sumBytesRecursive(File dir) {
        File[] list = dir.listFiles();
        if (list == null) return 0;
        long total = 0;
        for (File f : list) total += f.isDirectory() ? sumBytesRecursive(f) : f.length();
        return total;
    }

    /** Deletes all cached files inside com.apple.IconsCache and its UUID subfolders while preserving folder structure. */
    private static int[] wipeIconsCacheFiles(File base) {
        int deleted = 0;
        int failed = 0;
        if (!base.exists() || !base.isDirectory()) return new int[]{0, 0};
        File[] children = base.listFiles();
        if (children == null) return new int[]{0, 0};
        for (File child : children) {
            if (child.isDirectory()) {
                int[] sub = wipeDirContents(child, false);
                deleted += sub[0];
                failed += sub[1];
            } else {
                if (child.delete()) deleted++;
                else failed++;
            }
        }
        return new int[]{deleted, failed};
    }

    private static int[] wipeDirContents(File dir, boolean deleteSelf) {
        int deleted = 0;
        int failed = 0;
        File[] list = dir.listFiles();
        if (list != null) {
            for (File f : list) {
                if (f.isDirectory()) {
                    int[] sub = wipeDirContents(f, true);
                    deleted += sub[0];
                    failed += sub[1];
                } else {
                    if (f.delete()) deleted++;
                    else failed++;
                }
            }
        }
        if (deleteSelf) {
            if (!dir.delete()) failed++;
        }
        return new int[]{deleted, failed};
    }

    private static String formatBytes(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.1f KB", b / 1024.0);
        return String.format(Locale.US, "%.2f MB", b / (1024.0 * 1024.0));
    }

    private static String iconsCacheSummary(Context c) {
        CacheStats st = scanIconsCache(iconsCacheRoot(c));
        if (st.dirs == 0 && st.files == 0) return "Empty (no cached icon files)";
        return String.format(Locale.US, "%d folder(s) · %d file(s) · %s — tap to browse or wipe",
                st.dirs, st.files, formatBytes(st.bytes));
    }

    static void addIconsCacheRow(android.app.Activity activity, android.widget.LinearLayout parent) {
        float d = activity.getResources().getDisplayMetrics().density;
        int padH = Math.round(16 * d);
        int padV = Math.round(14 * d);

        android.widget.LinearLayout row = new android.widget.LinearLayout(activity);
        row.setOrientation(android.widget.LinearLayout.VERTICAL);
        row.setPadding(padH, padV, padH, padV);
        row.setClickable(true);
        row.setFocusable(true);
        android.util.TypedValue bg = new android.util.TypedValue();
        if (activity.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, bg, true)) {
            row.setBackgroundResource(bg.resourceId);
        }

        android.widget.TextView title = new android.widget.TextView(activity);
        title.setText("iOS IconsCache Browser & Wipe");
        title.setTextSize(15f);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFFFFFFFF);

        android.widget.TextView subtitle = new android.widget.TextView(activity);
        subtitle.setText(iconsCacheSummary(activity));
        subtitle.setTextSize(12.5f);
        subtitle.setTextColor(0xFFB0B8C4);
        subtitle.setPadding(0, Math.round(3 * d), 0, 0);

        row.addView(title);
        row.addView(subtitle);
        row.setOnClickListener(v -> showIconsCacheDialog(activity, subtitle));
        parent.addView(row);
    }

    private static void showIconsCacheDialog(android.app.Activity activity, android.widget.TextView subtitle) {
        File root = iconsCacheRoot(activity);
        CacheStats st = scanIconsCache(root);
        float d = activity.getResources().getDisplayMetrics().density;

        android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
        android.widget.TextView body = new android.widget.TextView(activity);
        body.setPadding(Math.round(20 * d), Math.round(12 * d), Math.round(20 * d), Math.round(8 * d));
        body.setTextSize(12f);
        body.setTypeface(android.graphics.Typeface.MONOSPACE);
        body.setTextIsSelectable(true);
        body.setText("Location:\n" + root.getAbsolutePath() + "\n\n"
                + "Total: " + st.dirs + " folder(s), " + st.files + " file(s), " + formatBytes(st.bytes) + "\n\n"
                + st.listing.toString());
        scroll.addView(body);

        new android.app.AlertDialog.Builder(activity)
                .setTitle("com.apple.IconsCache")
                .setView(scroll)
                .setPositiveButton("Wipe All Cache", (dlg, which) -> {
                    int[] res = wipeIconsCacheFiles(root);
                    subtitle.setText(iconsCacheSummary(activity));
                    android.widget.Toast.makeText(activity,
                            "Cleared " + res[0] + " icon cache file(s)"
                                    + (res[1] > 0 ? " (" + res[1] + " failed)" : ""),
                            android.widget.Toast.LENGTH_LONG).show();
                })
                .setNeutralButton("Wipe & Restart iOS", (dlg, which) -> {
                    int[] res = wipeIconsCacheFiles(root);
                    subtitle.setText(iconsCacheSummary(activity));
                    android.widget.Toast.makeText(activity,
                            "Cleared " + res[0] + " file(s) — restarting iOS...",
                            android.widget.Toast.LENGTH_SHORT).show();
                    Context app = activity.getApplicationContext();
                    new Thread(() -> {
                        Kernel.restart(app);
                        activity.runOnUiThread(() -> activity.startActivity(
                                new android.content.Intent(app, MainActivity.class)
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)));
                    }, "mc-iconscache-restart").start();
                })
                .setNegativeButton("Close", null)
                .show();
    }
}
