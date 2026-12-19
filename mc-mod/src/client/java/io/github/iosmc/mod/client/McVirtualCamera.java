// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client;

import io.github.iosmc.mod.BridgeProtocol;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.gl.SimpleFramebuffer;
import net.minecraft.client.option.Perspective;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Captures the unobstructed 3D Minecraft world at WorldRenderEvents.END (prior to first-person
 * hand, HUD, and fullscreen iPhone overlay rendering) whenever iOS opens its Camera app, converts
 * the cropped frame to 640x480 NV12 on a background thread, and streams it to Companion's
 * CameraLink over the loopback bridge. Automatically toggles THIRD_PERSON_FRONT for selfie mode.
 */
public final class McVirtualCamera {
    private static final int SENSOR_W = BridgeProtocol.VCAM_WIDTH;   // 640
    private static final int SENSOR_H = BridgeProtocol.VCAM_HEIGHT;  // 480
    private static final long FRAME_INTERVAL_NS = 80_000_000L;       // ~12.5 fps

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
    private boolean selfieActive;
    private Perspective savedPerspective;

    public McVirtualCamera(BridgeClient bridge, IosMcConfig config) {
        this.bridge = bridge;
        this.config = config;
    }

    public void register() {
        WorldRenderEvents.END.register(context -> onWorldRenderEnd());
    }

    public void tickPerspective(MinecraftClient client) {
        if (client.player == null || client.options == null) return;
        int mode = config.mcCamera ? bridge.activeCameraMode() : BridgeProtocol.CAM_MODE_OFF;
        boolean wantSelfie = (mode == BridgeProtocol.CAM_MODE_FRONT);
        if (wantSelfie && !selfieActive) {
            savedPerspective = client.options.getPerspective();
            client.options.setPerspective(Perspective.THIRD_PERSON_FRONT);
            selfieActive = true;
        } else if (!wantSelfie && selfieActive) {
            selfieActive = false;
            if (savedPerspective != null) {
                client.options.setPerspective(savedPerspective);
                savedPerspective = null;
            }
        }
    }

    private void onWorldRenderEnd() {
        if (!config.mcCamera) return;
        int mode = bridge.activeCameraMode();
        if (mode == BridgeProtocol.CAM_MODE_OFF) return;

        long now = System.nanoTime();
        if (now - lastCaptureNs < FRAME_INTERVAL_NS) return;
        if (!encoding.compareAndSet(false, true)) return;

        MinecraftClient client = MinecraftClient.getInstance();
        Framebuffer mainFbo = client.getFramebuffer();
        if (mainFbo == null || mainFbo.textureWidth <= 0 || mainFbo.textureHeight <= 0) {
            encoding.set(false);
            return;
        }

        final boolean land = config.landscape;
        final int dstW = land ? SENSOR_W : SENSOR_H; // 640 (land) or 480 (port)
        final int dstH = land ? SENSOR_H : SENSOR_W; // 480 (land) or 640 (port)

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

        lastCaptureNs = now;
        final int camFlags = (mode == BridgeProtocol.CAM_MODE_FRONT ? 1 : 0) | (land ? 2 : 0);
        encoder.execute(() -> {
            try {
                if (land) {
                    rgbaLandscapeToNv12(rgbaCopy, nv12Out);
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

    /**
     * Converts a 480x640 bottom-up OpenGL RGBA portrait crop into a 640x480 Landscape-Left
     * sensor NV12 buffer (rotated 90 deg CCW so iOS's 90 deg CW portrait sensor rotation
     * displays Minecraft right-side-up).
     */
    private static void rgbaPortraitToSensorNv12(byte[] rgba, byte[] nv12) {
        final int w = SENSOR_W;   // 640 (portrait height)
        final int h = SENSOR_H;   // 480 (portrait width)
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

    /**
     * Converts a 640x480 bottom-up OpenGL RGBA landscape crop directly into an unrotated
     * 640x480 Landscape-Left sensor NV12 buffer.
     */
    private static void rgbaLandscapeToNv12(byte[] rgba, byte[] nv12) {
        final int w = SENSOR_W;
        final int h = SENSOR_H;
        final int uvBase = w * h;
        for (int ry = 0; ry < h; ry++) {
            final int glY = (h - 1) - ry;
            final int srcRow = glY * w * 4;
            final int yRow = ry * w;
            final boolean doUvRow = (ry & 1) == 0;
            final int uvRow = uvBase + (ry >> 1) * w;
            for (int rx = 0; rx < w; rx++) {
                final int idx = srcRow + (rx << 2);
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
