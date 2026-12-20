// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client;

import io.github.iosmc.mod.IosMcMod;
import io.github.iosmc.mod.IosPhoneColor;
import io.github.iosmc.mod.client.texture.IosScreenTexture;
import net.fabricmc.fabric.api.client.rendering.v1.BuiltinItemRendererRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.util.SkinTextures;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.RotationAxis;

/**
 * Renders an authentic 3D iPhone 14 model in Steve's hand (and GUI/third-person/ground):
 * rounded chassis & flat aluminum rails, tactile side buttons, diagonal dual rear cameras with
 * metallic rings/lenses/True Tone flash/rear mic, selectable finish presets (default Purple),
 * and fullbright anti-aliased rounded live metal2vulkan iOS display with front notch.
 */
public final class IosPhoneItemRenderer implements BuiltinItemRendererRegistry.DynamicItemRenderer {
    private static final Identifier CHASSIS_TEX = Identifier.of(IosMcMod.MOD_ID, "textures/item/iphone_chassis.png");
    private static final Identifier APPLE_LOGO_TEX = Identifier.of(IosMcMod.MOD_ID, "textures/item/apple_logo.png");

    // Outer iPhone 14 chassis dimensions in item space (centered at 0.5, 0.5, 0.5)
    private static final float BODY_W = 0.430f;
    private static final float BODY_H = 0.892f;
    private static final float BODY_D = 0.054f;
    private static final float BODY_R = 0.068f;

    // Front glass inset slightly inside the colored aluminum outer rim
    private static final float GLASS_INSET = 0.008f;

    // Live screen inset on front face (exact 640 / 1384 = 0.4624 aspect, concentric with BODY_R)
    private static final float SCR_H = 0.836f;
    private static final float SCR_W = SCR_H * (390f / 844f);

    // Precomputed CCW rounded-rectangle loops (even vertex counts for exact quad triangulation)
    private static final float[][] OUTER_LOOP = buildRoundedRect(BODY_W * 0.5f, BODY_H * 0.5f, BODY_R, 6);
    private static final float[][] FRONT_GLASS_LOOP = buildRoundedRect(
            BODY_W * 0.5f - GLASS_INSET, BODY_H * 0.5f - GLASS_INSET, BODY_R - GLASS_INSET * 0.85f, 6);
    private static final float[][] BACK_GLASS_LOOP = buildRoundedRect(
            BODY_W * 0.5f - 0.005f, BODY_H * 0.5f - 0.005f, BODY_R - 0.004f, 6);
    private static final float[][] ISLAND_LOOP = buildRoundedRect(0.098f, 0.098f, 0.038f, 4);

    private static final float[][] CIRCLE_16 = buildCircle(16);
    private static final float[][] CIRCLE_12 = buildCircle(12);

    private final IosScreenTexture screenTexture;
    private final IosMcConfig config;

    public IosPhoneItemRenderer(IosScreenTexture screenTexture, IosMcConfig config) {
        this.screenTexture = screenTexture;
        this.config = config;
    }

    @Override
    public void render(ItemStack stack, ModelTransformationMode mode, MatrixStack matrices,
                       VertexConsumerProvider vertexConsumers, int light, int overlay) {
        if (McVirtualCamera.isSelfiePass()) {
            return;
        }
        matrices.push();
        matrices.translate(0.5f, 0.5f, 0.5f);

        if (mode == ModelTransformationMode.FIRST_PERSON_RIGHT_HAND) {
            if (config.isLandscape()) {
                matrices.translate(-0.14f, -0.06f, 0.0f);
            }
            matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(-12f));
            matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(-5f));
        } else if (mode == ModelTransformationMode.FIRST_PERSON_LEFT_HAND) {
            if (config.isLandscape()) {
                matrices.translate(0.14f, -0.06f, 0.0f);
            }
            matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(12f));
            matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(-5f));
        }
        if (config.isLandscape()) {
            // +90 deg CCW = Landscape Left (notch left), -90 deg CW = Landscape Right (notch right)
            matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(config.isLandscapeRight() ? -90f : 90f));
        }

        final IosPhoneColor color = config.resolvedColor();
        final float hx = BODY_W * 0.5f;
        final float hy = BODY_H * 0.5f;
        final float hz = BODY_D * 0.5f;

        VertexConsumer body = vertexConsumers.getBuffer(RenderLayer.getEntitySolid(CHASSIS_TEX));
        MatrixStack.Entry e = matrices.peek();

        // 1. Anodized flat aluminum chassis perimeter & front/back metallic rim
        drawExtrudedWall(body, e, OUTER_LOOP, 0f, 0f, -hz, hz,
                color.railR(), color.railG(), color.railB(), light, overlay);
        drawLoopFront(body, e, OUTER_LOOP, 0f, 0f, hz,
                color.railR(), color.railG(), color.railB(), light, overlay);
        drawLoopBack(body, e, OUTER_LOOP, 0f, 0f, -hz,
                color.railR(), color.railG(), color.railB(), light, overlay);

        // 2. Front black OLED glass bezel (slightly proud of rim) & rear glossy colored glass
        drawLoopFront(body, e, FRONT_GLASS_LOOP, 0f, 0f, hz + 0.0012f,
                12, 13, 16, light, overlay);
        drawLoopBack(body, e, BACK_GLASS_LOOP, 0f, 0f, -hz - 0.0010f,
                color.backR(), color.backG(), color.backB(), light, overlay);


        // 4. Tactile flat side buttons + antenna accent bands (iPhone 14 layout)
        int br = color.buttonR(), bg = color.buttonG(), bb = color.buttonB();
        // Left rail (-X in front view): Mute switch + Volume Up + Volume Down
        drawBox(body, e, -hx - 0.0055f, -hx + 0.001f, 0.228f, 0.264f, -0.009f, 0.009f, br, bg, bb, light, overlay);
        drawBox(body, e, -hx - 0.0065f, -hx + 0.001f, 0.118f, 0.190f, -0.010f, 0.010f, br, bg, bb, light, overlay);
        drawBox(body, e, -hx - 0.0065f, -hx + 0.001f, 0.022f, 0.094f, -0.010f, 0.010f, br, bg, bb, light, overlay);
        // Right rail (+X in front view): Side / Power button
        drawBox(body, e, hx - 0.001f, hx + 0.0065f, 0.062f, 0.172f, -0.010f, 0.010f, br, bg, bb, light, overlay);
        // Bottom rail (-Y): Lightning port recess
        drawBox(body, e, -0.044f, 0.044f, -hy - 0.0012f, -hy + 0.001f, -0.008f, 0.008f, 36, 38, 44, light, overlay);

        // 5. Rear iPhone 14 frosted camera plateau (top-left on back -> +X, +Y in front coordinates)
        final float camCx = hx - 0.026f - 0.098f;
        final float camCy = hy - 0.026f - 0.098f;
        final float islandZ = -hz - 0.012f;
        drawExtrudedWall(body, e, ISLAND_LOOP, camCx, camCy, islandZ, -hz,
                color.buttonR(), color.buttonG(), color.buttonB(), light, overlay);
        drawLoopBack(body, e, ISLAND_LOOP, camCx, camCy, islandZ,
                color.islandR(), color.islandG(), color.islandB(), light, overlay);

        // Diagonal dual cameras (looking at back: top-left = +X,+Y; bottom-right = -X,-Y)
        final float lensOff = 0.045f;
        drawCameraLens(body, e, camCx + lensOff, camCy + lensOff, islandZ, color, light, overlay);
        drawCameraLens(body, e, camCx - lensOff, camCy - lensOff, islandZ, color, light, overlay);

        // True Tone LED flash (back top-right = -X,+Y)
        final float flashX = camCx - lensOff;
        final float flashY = camCy + lensOff;
        drawDiscBack(body, e, CIRCLE_12, flashX, flashY, islandZ - 0.0016f, 0.021f,
                color.ringR(), color.ringG(), color.ringB(), light, overlay);
        drawDiscBack(body, e, CIRCLE_12, flashX, flashY, islandZ - 0.0024f, 0.0165f,
                244, 240, 224, light, overlay);

        // Rear microphone port (back bottom-left = +X,-Y)
        drawDiscBack(body, e, CIRCLE_12, camCx + lensOff, camCy - lensOff, islandZ - 0.0018f, 0.009f,
                34, 34, 40, light, overlay);

        // 6a. Bitten Apple logo silhouette on rear glass (looking at back: +X is left, -X is right)
        final float logoHalf = 0.062f;
        final float logoCy = 0.015f;
        final float logoZ = -hz - 0.0020f;
        VertexConsumer logo = vertexConsumers.getBuffer(RenderLayer.getEntityTranslucent(APPLE_LOGO_TEX));
        int er = color.emblemR(), eg = color.emblemG(), eb = color.emblemB();
        logo.vertex(e, logoHalf, logoCy - logoHalf, logoZ).color(er, eg, eb, 235).texture(0f, 1f)
                .overlay(overlay).light(light).normal(e, 0f, 0f, -1f);
        logo.vertex(e, -logoHalf, logoCy - logoHalf, logoZ).color(er, eg, eb, 235).texture(1f, 1f)
                .overlay(overlay).light(light).normal(e, 0f, 0f, -1f);
        logo.vertex(e, -logoHalf, logoCy + logoHalf, logoZ).color(er, eg, eb, 235).texture(1f, 0f)
                .overlay(overlay).light(light).normal(e, 0f, 0f, -1f);
        logo.vertex(e, logoHalf, logoCy + logoHalf, logoZ).color(er, eg, eb, 235).texture(0f, 0f)
                .overlay(overlay).light(light).normal(e, 0f, 0f, -1f);

        // 6b. Live fullbright anti-aliased rounded iOS display + front iPhone 14 notch
        final float sx = SCR_W * 0.5f;
        final float sy = SCR_H * 0.5f;
        final float sz = hz + 0.0030f;
        VertexConsumer scr = vertexConsumers.getBuffer(RenderLayer.getEntityTranslucent(screenTexture.id()));
        int fullBright = LightmapTextureManager.MAX_LIGHT_COORDINATE;
        scr.vertex(e, -sx, -sy, sz).color(255, 255, 255, 255).texture(0f, 1f)
                .overlay(overlay).light(fullBright).normal(e, 0f, 0f, 1f);
        scr.vertex(e, sx, -sy, sz).color(255, 255, 255, 255).texture(1f, 1f)
                .overlay(overlay).light(fullBright).normal(e, 0f, 0f, 1f);
        scr.vertex(e, sx, sy, sz).color(255, 255, 255, 255).texture(1f, 0f)
                .overlay(overlay).light(fullBright).normal(e, 0f, 0f, 1f);
        scr.vertex(e, -sx, sy, sz).color(255, 255, 255, 255).texture(0f, 0f)
                .overlay(overlay).light(fullBright).normal(e, 0f, 0f, 1f);

        // 7. Visible non-clipping first-person player arm gripping the phone from behind/below
        if (mode == ModelTransformationMode.FIRST_PERSON_RIGHT_HAND
                || mode == ModelTransformationMode.FIRST_PERSON_LEFT_HAND) {
            renderFirstPersonHand(mode == ModelTransformationMode.FIRST_PERSON_RIGHT_HAND,
                    matrices, vertexConsumers, light, overlay);
        }

        matrices.pop();
    }

    private void renderFirstPersonHand(boolean rightHand, MatrixStack matrices,
                                       VertexConsumerProvider vertexConsumers, int light, int overlay) {
        MinecraftClient mc = MinecraftClient.getInstance();
        AbstractClientPlayerEntity player = mc.player;
        if (player == null) return;
        SkinTextures skin = player.getSkinTextures();
        boolean slim = skin.model() == SkinTextures.Model.SLIM;
        VertexConsumer armBuf = vertexConsumers.getBuffer(RenderLayer.getEntityTranslucent(skin.texture()));

        matrices.push();
        float side = rightHand ? 1f : -1f;
        if (!config.isLandscape()) {
            // Portrait: hand grips lower-outer back corner strictly behind -hz (-0.027)
            matrices.translate(side * 0.21f, -0.42f, -0.095f);
            matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(side * -22f));
            matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(-32f));
        } else if (!config.isLandscapeRight()) {
            // Landscape Left (rotated +90 deg CCW): grip bottom-right outer edge behind rear glass
            matrices.translate(-0.26f, side * -0.44f, -0.095f);
            matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(-78f));
            matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(-28f));
        } else {
            // Landscape Right (rotated -90 deg CW): mirror grip so arm still enters from bottom-outer edge
            matrices.translate(0.26f, side * 0.44f, -0.095f);
            matrices.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(78f));
            matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(-28f));
        }

        float armW = slim ? 0.105f : 0.135f;
        float armD = 0.135f;
        float armLen = 0.44f;
        // Standard 64x64 player skin right-arm UV region (u=40..56, v=16..32)
        drawTexturedBox(armBuf, matrices.peek(),
                -armW * 0.5f, armW * 0.5f,
                -armLen * 0.65f, armLen * 0.35f,
                -armD * 0.5f, armD * 0.5f,
                44f / 64f, 20f / 64f, (slim ? 47f : 48f) / 64f, 32f / 64f,
                light, overlay);
        matrices.pop();
    }

    private static void drawTexturedBox(VertexConsumer vc, MatrixStack.Entry e,
                                        float x0, float x1, float y0, float y1, float z0, float z1,
                                        float u0, float v0, float u1, float v1, int light, int overlay) {
        // Front (+Z)
        vc.vertex(e, x0, y0, z1).color(255, 255, 255, 255).texture(u0, v1).overlay(overlay).light(light).normal(e, 0, 0, 1);
        vc.vertex(e, x1, y0, z1).color(255, 255, 255, 255).texture(u1, v1).overlay(overlay).light(light).normal(e, 0, 0, 1);
        vc.vertex(e, x1, y1, z1).color(255, 255, 255, 255).texture(u1, v0).overlay(overlay).light(light).normal(e, 0, 0, 1);
        vc.vertex(e, x0, y1, z1).color(255, 255, 255, 255).texture(u0, v0).overlay(overlay).light(light).normal(e, 0, 0, 1);
        // Back (-Z)
        vc.vertex(e, x1, y0, z0).color(255, 255, 255, 255).texture(u0, v1).overlay(overlay).light(light).normal(e, 0, 0, -1);
        vc.vertex(e, x0, y0, z0).color(255, 255, 255, 255).texture(u1, v1).overlay(overlay).light(light).normal(e, 0, 0, -1);
        vc.vertex(e, x0, y1, z0).color(255, 255, 255, 255).texture(u1, v0).overlay(overlay).light(light).normal(e, 0, 0, -1);
        vc.vertex(e, x1, y1, z0).color(255, 255, 255, 255).texture(u0, v0).overlay(overlay).light(light).normal(e, 0, 0, -1);
        // Left (-X)
        vc.vertex(e, x0, y0, z0).color(255, 255, 255, 255).texture(u0, v1).overlay(overlay).light(light).normal(e, -1, 0, 0);
        vc.vertex(e, x0, y0, z1).color(255, 255, 255, 255).texture(u1, v1).overlay(overlay).light(light).normal(e, -1, 0, 0);
        vc.vertex(e, x0, y1, z1).color(255, 255, 255, 255).texture(u1, v0).overlay(overlay).light(light).normal(e, -1, 0, 0);
        vc.vertex(e, x0, y1, z0).color(255, 255, 255, 255).texture(u0, v0).overlay(overlay).light(light).normal(e, -1, 0, 0);
        // Right (+X)
        vc.vertex(e, x1, y0, z1).color(255, 255, 255, 255).texture(u0, v1).overlay(overlay).light(light).normal(e, 1, 0, 0);
        vc.vertex(e, x1, y0, z0).color(255, 255, 255, 255).texture(u1, v1).overlay(overlay).light(light).normal(e, 1, 0, 0);
        vc.vertex(e, x1, y1, z0).color(255, 255, 255, 255).texture(u1, v0).overlay(overlay).light(light).normal(e, 1, 0, 0);
        vc.vertex(e, x1, y1, z1).color(255, 255, 255, 255).texture(u0, v0).overlay(overlay).light(light).normal(e, 1, 0, 0);
        // Top (+Y)
        vc.vertex(e, x0, y1, z1).color(255, 255, 255, 255).texture(u0, v0).overlay(overlay).light(light).normal(e, 0, 1, 0);
        vc.vertex(e, x1, y1, z1).color(255, 255, 255, 255).texture(u1, v0).overlay(overlay).light(light).normal(e, 0, 1, 0);
        vc.vertex(e, x1, y1, z0).color(255, 255, 255, 255).texture(u1, v1).overlay(overlay).light(light).normal(e, 0, 1, 0);
        vc.vertex(e, x0, y1, z0).color(255, 255, 255, 255).texture(u0, v1).overlay(overlay).light(light).normal(e, 0, 1, 0);
        // Bottom (-Y)
        vc.vertex(e, x0, y0, z0).color(255, 255, 255, 255).texture(u0, v0).overlay(overlay).light(light).normal(e, 0, -1, 0);
        vc.vertex(e, x1, y0, z0).color(255, 255, 255, 255).texture(u1, v0).overlay(overlay).light(light).normal(e, 0, -1, 0);
        vc.vertex(e, x1, y0, z1).color(255, 255, 255, 255).texture(u1, v1).overlay(overlay).light(light).normal(e, 0, -1, 0);
        vc.vertex(e, x0, y0, z1).color(255, 255, 255, 255).texture(u0, v1).overlay(overlay).light(light).normal(e, 0, -1, 0);
    }

    private static void drawCameraLens(VertexConsumer vc, MatrixStack.Entry e,
                                       float cx, float cy, float islandZ, IosPhoneColor color,
                                       int light, int overlay) {
        final float outerR = 0.041f;
        final float innerRingR = 0.034f;
        final float barrelZ = islandZ - 0.0095f;

        // Raised anodized outer lens housing wall
        drawCylinderWall(vc, e, CIRCLE_16, cx, cy, outerR, barrelZ, islandZ,
                color.ringR(), color.ringG(), color.ringB(), light, overlay);
        // Metallic anodized bevel ring face
        drawRingBack(vc, e, CIRCLE_16, cx, cy, barrelZ, innerRingR, outerR,
                color.railR(), color.railG(), color.railB(), light, overlay);
        // Dark sapphire camera surround
        drawDiscBack(vc, e, CIRCLE_16, cx, cy, barrelZ - 0.0005f, innerRingR,
                18, 20, 24, light, overlay);
        // Inner dark lens barrel ring
        drawDiscBack(vc, e, CIRCLE_16, cx, cy, barrelZ - 0.0012f, 0.021f,
                10, 12, 16, light, overlay);
        // Deep optical aperture glass + subtle blue-teal optical glint
        drawDiscBack(vc, e, CIRCLE_12, cx, cy, barrelZ - 0.0018f, 0.012f,
                18, 30, 48, light, overlay);
        drawDiscBack(vc, e, CIRCLE_12, cx + 0.0045f, cy + 0.0045f, barrelZ - 0.0023f, 0.0042f,
                76, 118, 152, light, overlay);
    }

    private static float[][] buildRoundedRect(float hx, float hy, float r, int segsPerCorner) {
        int ptsPerCorner = segsPerCorner + 1;
        float[][] out = new float[ptsPerCorner * 4][2];
        float[] cxs = {hx - r, -hx + r, -hx + r, hx - r};
        float[] cys = {hy - r, hy - r, -hy + r, -hy + r};
        int idx = 0;
        for (int c = 0; c < 4; c++) {
            double startAng = c * (Math.PI * 0.5);
            for (int s = 0; s <= segsPerCorner; s++) {
                double a = startAng + (Math.PI * 0.5) * s / segsPerCorner;
                out[idx][0] = cxs[c] + (float) Math.cos(a) * r;
                out[idx][1] = cys[c] + (float) Math.sin(a) * r;
                idx++;
            }
        }
        return out;
    }

    private static float[][] buildCircle(int segments) {
        float[][] out = new float[segments][2];
        for (int i = 0; i < segments; i++) {
            double a = (Math.PI * 2.0) * i / segments;
            out[i][0] = (float) Math.cos(a);
            out[i][1] = (float) Math.sin(a);
        }
        return out;
    }

    private static void drawLoopFront(VertexConsumer vc, MatrixStack.Entry e, float[][] loop,
                                      float ox, float oy, float z, int r, int g, int b, int light, int overlay) {
        int n = loop.length;
        for (int i = 0; i < n; i += 2) {
            float[] p0 = loop[i];
            float[] p1 = loop[(i + 1) % n];
            float[] p2 = loop[(i + 2) % n];
            quad(vc, e,
                    ox, oy, z,
                    ox + p0[0], oy + p0[1], z,
                    ox + p1[0], oy + p1[1], z,
                    ox + p2[0], oy + p2[1], z,
                    0f, 0f, 1f, r, g, b, light, overlay);
        }
    }

    private static void drawLoopBack(VertexConsumer vc, MatrixStack.Entry e, float[][] loop,
                                     float ox, float oy, float z, int r, int g, int b, int light, int overlay) {
        int n = loop.length;
        for (int i = 0; i < n; i += 2) {
            float[] p0 = loop[i];
            float[] p1 = loop[(i + 1) % n];
            float[] p2 = loop[(i + 2) % n];
            quad(vc, e,
                    ox, oy, z,
                    ox + p2[0], oy + p2[1], z,
                    ox + p1[0], oy + p1[1], z,
                    ox + p0[0], oy + p0[1], z,
                    0f, 0f, -1f, r, g, b, light, overlay);
        }
    }

    private static void drawExtrudedWall(VertexConsumer vc, MatrixStack.Entry e, float[][] loop,
                                         float ox, float oy, float zBack, float zFront,
                                         int r, int g, int b, int light, int overlay) {
        int n = loop.length;
        for (int i = 0; i < n; i++) {
            float[] a = loop[i];
            float[] p = loop[(i + 1) % n];
            float dx = p[0] - a[0];
            float dy = p[1] - a[1];
            float len = (float) Math.hypot(dx, dy);
            if (len < 1e-6f) continue;
            float nx = dy / len;
            float ny = -dx / len;
            quad(vc, e,
                    ox + a[0], oy + a[1], zBack,
                    ox + p[0], oy + p[1], zBack,
                    ox + p[0], oy + p[1], zFront,
                    ox + a[0], oy + a[1], zFront,
                    nx, ny, 0f, r, g, b, light, overlay);
        }
    }

    private static void drawDiscBack(VertexConsumer vc, MatrixStack.Entry e, float[][] unitCircle,
                                     float cx, float cy, float z, float radius,
                                     int r, int g, int b, int light, int overlay) {
        int n = unitCircle.length;
        for (int i = 0; i < n; i += 2) {
            float[] p0 = unitCircle[i];
            float[] p1 = unitCircle[(i + 1) % n];
            float[] p2 = unitCircle[(i + 2) % n];
            quad(vc, e,
                    cx, cy, z,
                    cx + p2[0] * radius, cy + p2[1] * radius, z,
                    cx + p1[0] * radius, cy + p1[1] * radius, z,
                    cx + p0[0] * radius, cy + p0[1] * radius, z,
                    0f, 0f, -1f, r, g, b, light, overlay);
        }
    }

    private static void drawRingBack(VertexConsumer vc, MatrixStack.Entry e, float[][] unitCircle,
                                     float cx, float cy, float z, float rInner, float rOuter,
                                     int r, int g, int b, int light, int overlay) {
        int n = unitCircle.length;
        for (int i = 0; i < n; i++) {
            float[] a = unitCircle[i];
            float[] p = unitCircle[(i + 1) % n];
            quad(vc, e,
                    cx + p[0] * rOuter, cy + p[1] * rOuter, z,
                    cx + a[0] * rOuter, cy + a[1] * rOuter, z,
                    cx + a[0] * rInner, cy + a[1] * rInner, z,
                    cx + p[0] * rInner, cy + p[1] * rInner, z,
                    0f, 0f, -1f, r, g, b, light, overlay);
        }
    }

    private static void drawCylinderWall(VertexConsumer vc, MatrixStack.Entry e, float[][] unitCircle,
                                         float cx, float cy, float radius, float zBack, float zFront,
                                         int r, int g, int b, int light, int overlay) {
        int n = unitCircle.length;
        for (int i = 0; i < n; i++) {
            float[] a = unitCircle[i];
            float[] p = unitCircle[(i + 1) % n];
            float nx = (a[0] + p[0]) * 0.5f;
            float ny = (a[1] + p[1]) * 0.5f;
            float nl = (float) Math.hypot(nx, ny);
            if (nl > 1e-6f) {
                nx /= nl;
                ny /= nl;
            }
            quad(vc, e,
                    cx + a[0] * radius, cy + a[1] * radius, zBack,
                    cx + p[0] * radius, cy + p[1] * radius, zBack,
                    cx + p[0] * radius, cy + p[1] * radius, zFront,
                    cx + a[0] * radius, cy + a[1] * radius, zFront,
                    nx, ny, 0f, r, g, b, light, overlay);
        }
    }

    private static void drawBox(VertexConsumer vc, MatrixStack.Entry e,
                                float x0, float x1, float y0, float y1, float z0, float z1,
                                int r, int g, int b, int light, int overlay) {
        quad(vc, e, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, 0, 0, 1, r, g, b, light, overlay);
        quad(vc, e, x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, 0, 0, -1, r, g, b, light, overlay);
        quad(vc, e, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, -1, 0, 0, r, g, b, light, overlay);
        quad(vc, e, x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, 1, 0, 0, r, g, b, light, overlay);
        quad(vc, e, x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, 0, 1, 0, r, g, b, light, overlay);
        quad(vc, e, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, 0, -1, 0, r, g, b, light, overlay);
    }

    private static void quad(VertexConsumer vc, MatrixStack.Entry e,
                             float x0, float y0, float z0,
                             float x1, float y1, float z1,
                             float x2, float y2, float z2,
                             float x3, float y3, float z3,
                             float nx, float ny, float nz,
                             int r, int g, int b, int light, int overlay) {
        vc.vertex(e, x0, y0, z0).color(r, g, b, 255).texture(0f, 1f).overlay(overlay).light(light).normal(e, nx, ny, nz);
        vc.vertex(e, x1, y1, z1).color(r, g, b, 255).texture(1f, 1f).overlay(overlay).light(light).normal(e, nx, ny, nz);
        vc.vertex(e, x2, y2, z2).color(r, g, b, 255).texture(1f, 0f).overlay(overlay).light(light).normal(e, nx, ny, nz);
        vc.vertex(e, x3, y3, z3).color(r, g, b, 255).texture(0f, 0f).overlay(overlay).light(light).normal(e, nx, ny, nz);
    }
}
