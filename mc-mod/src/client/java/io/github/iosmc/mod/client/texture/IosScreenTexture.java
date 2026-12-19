// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client.texture;

import io.github.iosmc.mod.IosMcMod;
import io.github.iosmc.mod.client.BridgeClient;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;

/**
 * Manages the live dynamic GL texture backing both the 3D handheld iPhone screen and fullscreen view.
 * Must only be called on the Minecraft render thread.
 */
public final class IosScreenTexture {
    public static final Identifier TEXTURE_ID = Identifier.of(IosMcMod.MOD_ID, "dynamic/ios_screen");

    private NativeImageBackedTexture texture;
    private int width;
    private int height;
    private boolean hasLiveFrame;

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
        for (int y = 0; y < h; y++) {
            final int dstY = flipY ? (h - 1 - y) : y;
            final int rowOff = y * w * 4;
            for (int x = 0; x < w; x++) {
                final int i = rowOff + (x << 2);
                final int r = src[i] & 0xFF;
                final int g = src[i + 1] & 0xFF;
                final int b = src[i + 2] & 0xFF;
                final int abgr = 0xFF000000 | (b << 16) | (g << 8) | r;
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
            int grad = 18 + (y * 28 / height);
            int abgr = 0xFF000000 | ((grad + 20) << 16) | ((grad + 6) << 8) | grad;
            for (int x = 0; x < width; x++) {
                boolean border = x < 3 || x >= width - 3 || y < 3 || y >= height - 3;
                boolean island = y >= 10 && y <= 18 && x >= width / 2 - 22 && x <= width / 2 + 22;
                boolean bar = y >= height - 10 && y <= height - 7 && x >= width / 2 - 28 && x <= width / 2 + 28;
                int c = island ? 0xFF08080A : (bar ? 0xFFE5E7EB : (border ? 0xFF38BDF8 : abgr));
                img.setColor(x, y, c);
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
        MinecraftClient.getInstance().getTextureManager().registerTexture(TEXTURE_ID, texture);
    }

    public void close() {
        if (texture != null) {
            texture.close();
            texture = null;
        }
        hasLiveFrame = false;
    }
}
