// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client;

import io.github.iosmc.mod.BridgeProtocol;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.gl.SimpleFramebuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Captures the unobstructed 3D Minecraft world at WorldRenderEvents.END whenever iOS opens Camera.
 * - Back camera (mode 5/6): blits the normal first-person world right before hand/HUD/GUI render.
 * - Front selfie camera (mode 7): driven by GameRendererMixin + CameraMixin as a throttled ~10 fps
 *   offscreen THIRD_PERSON_FRONT pass pulled in to arm's length (1.55 blocks), so the player's own
 *   perspective never flips to 3rd-person.
 */
public final class McVirtualCamera {
    private static final int SENSOR_W = BridgeProtocol.VCAM_WIDTH;   // 640
    private static final int SENSOR_H = BridgeProtocol.VCAM_HEIGHT;  // 480
    private static final long BACK_INTERVAL_NS = 80_000_000L;        // ~12.5 fps
    private static final long SELFIE_INTERVAL_NS = 100_000_000L;     // ~10 fps

    private static volatile McVirtualCamera instance;
    private static volatile boolean selfiePassActive;

    private final BridgeClient bridge;
    private final IosMcConfig config;
    private final ExecutorService encoder = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "iosmc-vcam-yuv");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean encoding = new AtomicBoolean(false);

    private SimpleFramebuffer portraitFbo;   // 480x640
    private SimpleFramebuffer landscapeFbo;  // 640x480
    private final ByteBuffer readBuf = ByteBuffer.allocateDirect(SENSOR_W * SENSOR_H * 4);
    private final byte[] rgbaCopy = new byte[SENSOR_W * SENSOR_H * 4];
    private final byte[] nv12Out = new byte[BridgeProtocol.VCAM_NV12_LEN];

    private long lastCaptureNs;

    public McVirtualCamera(BridgeClient bridge, IosMcConfig config) {
        this.bridge = bridge;
        this.config = config;
        instance = this;
    }

    public void register() {
        WorldRenderEvents.END.register(context -> onWorldRenderEnd());
    }

    public static boolean isSelfiePass() {
        return selfiePassActive;
    }

    public static void setSelfiePass(boolean active) {
        selfiePassActive = active;
    }

    public static boolean shouldRunSelfiePass() {
        McVirtualCamera inst = instance;
        if (inst == null || selfiePassActive || !inst.config.mcCamera) return false;
        if (inst.bridge.activeCameraMode() != BridgeProtocol.CAM_MODE_FRONT) return false;
        if (inst.encoding.get()) return false;
        return (System.nanoTime() - inst.lastCaptureNs) >= SELFIE_INTERVAL_NS;
    }

    private void onWorldRenderEnd() {
        if (!config.mcCamera) return;
        int mode = bridge.activeCameraMode();
        if (mode == BridgeProtocol.CAM_MODE_OFF) return;

        // During front-camera mode, only capture inside the offscreen selfie pass (never the player's normal pass).
        if (mode == BridgeProtocol.CAM_MODE_FRONT) {
            if (!selfiePassActive) return;
        } else {
            if (selfiePassActive) return;
            if ((System.nanoTime() - lastCaptureNs) < BACK_INTERVAL_NS) return;
        }

        if (!encoding.compareAndSet(false, true)) return;

        MinecraftClient client = MinecraftClient.getInstance();
        Framebuffer mainFbo = client.getFramebuffer();
        if (mainFbo == null || mainFbo.textureWidth <= 0 || mainFbo.textureHeight <= 0) {
            encoding.set(false);
            return;
        }

        final int orient = config.orientation;
        final boolean land = orient != BridgeProtocol.ORIENT_PORTRAIT;
        final boolean landRight = orient == BridgeProtocol.ORIENT_LANDSCAPE_RIGHT;
        final int dstW = land ? SENSOR_W : SENSOR_H;
        final int dstH = land ? SENSOR_H : SENSOR_W;

        int srcW = mainFbo.textureWidth;
        int srcH = mainFbo.textureHeight;
        int cropW, cropH;
        if ((long) srcW * dstH > (long) srcH * dstW) {
            cropH = srcH;
            cropW = Math.max(1, (srcH * dstW) / dstH);
        } else {
            cropW = srcW;
            cropH = Math.max(1, (srcW * dstH) / dstW);
        }
        int sx0 = (srcW - cropW) / 2;
        int sy0 = (srcH - cropH) / 2;

        int prevRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int prevDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        try {
            SimpleFramebuffer target = ensureFbo(land, dstW, dstH);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, mainFbo.fbo);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, target.fbo);
            GL30.glBlitFramebuffer(
                    sx0, sy0, sx0 + cropW, sy0 + cropH,
                    0, 0, dstW, dstH,
                    GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);

            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, target.fbo);
            readBuf.clear();
            GL11.glReadPixels(0, 0, dstW, dstH, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, readBuf);
            readBuf.position(0);
            readBuf.get(rgbaCopy, 0, dstW * dstH * 4);
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevRead);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDraw);
        }

        lastCaptureNs = System.nanoTime();
        final boolean isFront = (mode == BridgeProtocol.CAM_MODE_FRONT);
        final int camFlags = (isFront ? 1 : 0) | (land ? 2 : 0) | (landRight ? 4 : 0);
        encoder.execute(() -> {
            try {
                if (land) {
                    rgbaLandscapeToNv12(rgbaCopy, nv12Out, landRight ^ isFront);
                } else {
                    rgbaPortraitToSensorNv12(rgbaCopy, nv12Out);
                }
                bridge.sendCameraFrame(SENSOR_W, SENSOR_H, camFlags, nv12Out);
            } finally {
                encoding.set(false);
            }
        });
    }

    private SimpleFramebuffer ensureFbo(boolean land, int w, int h) {
        if (land) {
            if (landscapeFbo == null) {
                landscapeFbo = new SimpleFramebuffer(w, h, false, MinecraftClient.IS_SYSTEM_MAC);
            }
            return landscapeFbo;
        }
        if (portraitFbo == null) {
            portraitFbo = new SimpleFramebuffer(w, h, false, MinecraftClient.IS_SYSTEM_MAC);
        }
        return portraitFbo;
    }

    private static void rgbaPortraitToSensorNv12(byte[] rgba, byte[] nv12) {
        final int w = SENSOR_W;
        final int h = SENSOR_H;
        final int uvBase = w * h;
        for (int ry = 0; ry < h; ry++) {
            final int glX = (h - 1) - ry;
            final int yRow = ry * w;
            final boolean doUvRow = (ry & 1) == 0;
            final int uvRow = uvBase + (ry >> 1) * w;
            for (int rx = 0; rx < w; rx++) {
                final int glY = (w - 1) - rx;
                final int idx = (glY * h + glX) << 2;
                final int r = rgba[idx] & 0xFF;
                final int g = rgba[idx + 1] & 0xFF;
                final int b = rgba[idx + 2] & 0xFF;

                int y = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                nv12[yRow + rx] = (byte) (y < 0 ? 0 : (y > 255 ? 255 : y));

                if (doUvRow && (rx & 1) == 0) {
                    int u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                    int v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                    nv12[uvRow + rx] = (byte) (u < 0 ? 0 : (u > 255 ? 255 : u));
                    nv12[uvRow + rx + 1] = (byte) (v < 0 ? 0 : (v > 255 ? 255 : v));
                }
            }
        }
    }

    private static void rgbaLandscapeToNv12(byte[] rgba, byte[] nv12, boolean rotate180) {
        final int w = SENSOR_W;
        final int h = SENSOR_H;
        final int uvBase = w * h;
        for (int ry = 0; ry < h; ry++) {
            final int glY = rotate180 ? ry : ((h - 1) - ry);
            final int srcRow = glY * w * 4;
            final int yRow = ry * w;
            final boolean doUvRow = (ry & 1) == 0;
            final int uvRow = uvBase + (ry >> 1) * w;
            for (int rx = 0; rx < w; rx++) {
                final int srcX = rotate180 ? ((w - 1) - rx) : rx;
                final int idx = srcRow + (srcX << 2);
                final int r = rgba[idx] & 0xFF;
                final int g = rgba[idx + 1] & 0xFF;
                final int b = rgba[idx + 2] & 0xFF;

                int y = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                nv12[yRow + rx] = (byte) (y < 0 ? 0 : (y > 255 ? 255 : y));

                if (doUvRow && (rx & 1) == 0) {
                    int u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                    int v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                    nv12[uvRow + rx] = (byte) (u < 0 ? 0 : (u > 255 ? 255 : u));
                    nv12[uvRow + rx + 1] = (byte) (v < 0 ? 0 : (v > 255 ? 255 : v));
                }
            }
        }
    }
}
