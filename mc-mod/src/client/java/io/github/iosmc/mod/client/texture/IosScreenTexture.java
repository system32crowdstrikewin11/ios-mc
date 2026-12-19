// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client.texture;

import io.github.iosmc.mod.IosMcMod;
import io.github.iosmc.mod.client.BridgeClient;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;

/**
 * Manages the live dynamic GL texture backing both the 3D handheld iPhone 14 screen and fullscreen
 * view, applying a precomputed anti-aliased rounded-corner alpha mask and front iPhone 14 notch.
 * Must only be called on the Minecraft render thread.
 */
public final class IosScreenTexture {
    public static final Identifier TEXTURE_ID = Identifier.of(IosMcMod.MOD_ID, "dynamic/ios_screen");

    private NativeImageBackedTexture texture;
    private int width;
    private int height;
    private boolean hasLiveFrame;

    // Precomputed per-resolution masks (0..255) for zero-trig per-frame updates
    private byte[] cornerAlpha = new byte[0];
    private byte[] notchBlend = new byte[0];
    private int[] notchAbgr = new int[0];

    public Identifier id() {
        ensurePlaceholder();
        return TEXTURE_ID;
    }

    public boolean hasLiveFrame() {
        return hasLiveFrame;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public void updateFrom(BridgeClient.FrameSnapshot snap, boolean flipY) {
        if (snap == null) {
            ensurePlaceholder();
            return;
        }
        ensureSize(snap.width, snap.height);
        NativeImage img = texture.getImage();
        if (img == null) return;

        final int w = snap.width;
        final int h = snap.height;
        final byte[] src = snap.rgba;
        final byte[] cAlpha = this.cornerAlpha;
        final byte[] nBlend = this.notchBlend;
        final int[] nColor = this.notchAbgr;

        for (int y = 0; y < h; y++) {
            final int dstY = flipY ? (h - 1 - y) : y;
            final int srcRow = y * w * 4;
            final int maskRow = dstY * w;
            for (int x = 0; x < w; x++) {
                final int mIdx = maskRow + x;
                final int alpha = cAlpha[mIdx] & 0xFF;
                if (alpha == 0) {
                    img.setColor(x, dstY, 0x00000000);
                    continue;
                }
                final int nb = nBlend[mIdx] & 0xFF;
                if (nb == 255) {
                    img.setColor(x, dstY, (alpha << 24) | (nColor[mIdx] & 0x00FFFFFF));
                    continue;
                }
                final int i = srcRow + (x << 2);
                int r = src[i] & 0xFF;
                int g = src[i + 1] & 0xFF;
                int b = src[i + 2] & 0xFF;
                if (nb > 0) {
                    final int nc = nColor[mIdx];
                    final int nr = nc & 0xFF;
                    final int ng = (nc >> 8) & 0xFF;
                    final int nbCol = (nc >> 16) & 0xFF;
                    final int inv = 255 - nb;
                    r = (r * inv + nr * nb) / 255;
                    g = (g * inv + ng * nb) / 255;
                    b = (b * inv + nbCol * nb) / 255;
                }
                final int abgr = (alpha << 24) | (b << 16) | (g << 8) | r;
                img.setColor(x, dstY, abgr);
            }
        }
        texture.upload();
        hasLiveFrame = true;
    }

    public void ensurePlaceholder() {
        if (texture != null) return;
        ensureSize(160, 346);
        NativeImage img = texture.getImage();
        if (img == null) return;
        for (int y = 0; y < height; y++) {
            float fy = y / (float) height;
            for (int x = 0; x < width; x++) {
                int mIdx = y * width + x;
                int alpha = cornerAlpha[mIdx] & 0xFF;
                if (alpha == 0) {
                    img.setColor(x, y, 0x00000000);
                    continue;
                }
                int nb = notchBlend[mIdx] & 0xFF;
                if (nb == 255) {
                    img.setColor(x, y, (alpha << 24) | (notchAbgr[mIdx] & 0x00FFFFFF));
                    continue;
                }
                // Subtle iPhone 14-inspired twilight gradient wallpaper placeholder
                float fx = x / (float) width;
                int r = clampByte(Math.round(36 + 74 * (1f - fy) * fx + 40 * fy * (1f - fx)));
                int g = clampByte(Math.round(44 + 72 * (1f - fy) + 18 * fx));
                int b = clampByte(Math.round(92 + 115 * (1f - fy * 0.65f)));
                // Subtle iOS bottom home indicator bar
                if (y >= height - 10 && y <= height - 7 && x >= width / 2 - 28 && x <= width / 2 + 28) {
                    r = 232;
                    g = 235;
                    b = 242;
                }
                if (nb > 0) {
                    int nc = notchAbgr[mIdx];
                    int inv = 255 - nb;
                    r = (r * inv + (nc & 0xFF) * nb) / 255;
                    g = (g * inv + ((nc >> 8) & 0xFF) * nb) / 255;
                    b = (b * inv + ((nc >> 16) & 0xFF) * nb) / 255;
                }
                img.setColor(x, y, (alpha << 24) | (b << 16) | (g << 8) | r);
            }
        }
        texture.upload();
    }

    private void ensureSize(int w, int h) {
        if (texture != null && width == w && height == h) return;
        if (texture != null) {
            texture.close();
        }
        NativeImage img = new NativeImage(NativeImage.Format.RGBA, w, h, false);
        texture = new NativeImageBackedTexture(img);
        width = w;
        height = h;
        buildMasks(w, h);
        MinecraftClient.getInstance().getTextureManager().registerTexture(TEXTURE_ID, texture);
    }

    /**
     * Precomputes anti-aliased rounded screen corners (iPhone 14 radius ~12.2% of width)
     * and the front iPhone 14 top notch (with subtle speaker slit and front camera ring).
     */
    private void buildMasks(int w, int h) {
        int total = w * h;
        cornerAlpha = new byte[total];
        notchBlend = new byte[total];
        notchAbgr = new int[total];

        final float cx = w * 0.5f;
        final float cy = h * 0.5f;
        // iPhone 14 screen corner radius (~47.3pt / 390pt = 0.1213)
        final float cornerR = Math.max(8f, w * 0.122f);
        final float boxHx = cx - cornerR;
        final float boxHy = cy - cornerR;

        // iPhone 14 notch geometry (narrower 20% notch: ~43% width, ~4.4% height)
        final float notchHalfW = w * 0.215f;
        final float notchH = h * 0.044f;
        final float notchR = Math.min(notchH * 0.48f, w * 0.045f);
        final float earR = Math.max(2f, w * 0.018f);

        // Speaker slot & front camera coordinates inside the notch
        final float spkHalfW = w * 0.068f;
        final float spkY = notchH * 0.20f;
        final float spkHalfH = Math.max(1.0f, notchH * 0.085f);
        final float camX = cx + notchHalfW * 0.56f;
        final float camY = notchH * 0.54f;
        final float camOuterR = Math.max(2.0f, notchH * 0.23f);
        final float camInnerR = camOuterR * 0.50f;

        final int baseNotch = 0xFF0A0908; // ABGR near-black OLED bezel

        for (int y = 0; y < h; y++) {
            float py = y + 0.5f;
            float dyBox = Math.abs(py - cy) - boxHy;
            int row = y * w;
            for (int x = 0; x < w; x++) {
                float px = x + 0.5f;
                float dxBox = Math.abs(px - cx) - boxHx;

                // 1. Anti-aliased outer rounded rectangle SDF (1.25px feather for smooth edges)
                float qx = Math.max(dxBox, 0f);
                float qy = Math.max(dyBox, 0f);
                float sdf = (float) Math.hypot(qx, qy) + Math.min(Math.max(dxBox, dyBox), 0f) - cornerR;
                float alphaF = clamp01(0.5f - sdf * 0.85f);
                int idx = row + x;
                cornerAlpha[idx] = (byte) Math.round(alphaF * 255f);

                // 2. Front iPhone 14 top notch SDF (only evaluated in top band)
                if (py <= notchH + earR + 2f) {
                    float ax = Math.abs(px - cx);
                    float nSdf;
                    // Main rounded pill dropping from top edge y = 0 to y = notchH
                    float nx = ax - (notchHalfW - notchR);
                    float ny = py - (notchH - notchR);
                    if (py < notchH - notchR && ax > notchHalfW) {
                        // Top concave shoulder flare where notch meets top bezel
                        if (py < earR && ax < notchHalfW + earR) {
                            float fx = (notchHalfW + earR) - ax;
                            float fy = earR - py;
                            nSdf = earR - (float) Math.hypot(fx, fy);
                        } else {
                            nSdf = ax - notchHalfW;
                        }
                    } else {
                        float mx = Math.max(nx, 0f);
                        float my = Math.max(ny, 0f);
                        nSdf = (float) Math.hypot(mx, my) + Math.min(Math.max(nx, ny), 0f) - notchR;
                    }

                    float nbF = clamp01(0.5f - nSdf * 0.9f);
                    int nb = Math.round(nbF * 255f);
                    notchBlend[idx] = (byte) nb;
                    if (nb > 0) {
                        int col = baseNotch;
                        // Subtle recessed top earpiece speaker slit
                        if (ax <= spkHalfW && Math.abs(py - spkY) <= spkHalfH) {
                            col = 0xFF282524;
                        } else {
                            // Subtle TrueDepth front camera ring + optical lens reflection
                            float cd = (float) Math.hypot(px - camX, py - camY);
                            if (cd <= camInnerR) {
                                float gd = (float) Math.hypot(px - (camX - camInnerR * 0.35f), py - (camY - camInnerR * 0.35f));
                                col = gd < camInnerR * 0.45f ? 0xFF6A4A2E : 0xFF2B1B14; // ABGR subtle deep blue tint
                            } else if (cd <= camOuterR) {
                                col = 0xFF1D1B1A;
                            }
                        }
                        notchAbgr[idx] = col;
                    }
                }
            }
        }
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static int clampByte(int v) {
        return Math.max(0, Math.min(255, v));
    }

    public void close() {
        if (texture != null) {
            texture.close();
            texture = null;
        }
        hasLiveFrame = false;
    }
}
