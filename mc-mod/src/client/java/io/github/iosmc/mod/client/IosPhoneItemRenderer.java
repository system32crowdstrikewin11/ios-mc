// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client;

import io.github.iosmc.mod.IosMcMod;
import io.github.iosmc.mod.client.texture.IosScreenTexture;
import net.fabricmc.fabric.api.client.rendering.v1.BuiltinItemRendererRegistry;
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
 * Renders a proportioned 3D iPhone model in Steve's hand (and GUI/third-person/ground)
 * with the live metal2vulkan iOS screen texture on the front glass.
 */
public final class IosPhoneItemRenderer implements BuiltinItemRendererRegistry.DynamicItemRenderer {
    private static final Identifier CHASSIS_TEX = Identifier.of(IosMcMod.MOD_ID, "textures/item/iphone_chassis.png");

    // Outer chassis dimensions in item space (centered at 0.5, 0.5, 0.5), matching 640:1384 aspect
    private static final float BODY_W = 0.42f;
    private static final float BODY_H = 0.88f;
    private static final float BODY_D = 0.055f;

    // Screen inset on front face (exact 640 / 1384 = 0.4624 aspect)
    private static final float SCR_H = 0.82f;
    private static final float SCR_W = SCR_H * (640f / 1384f);

    private final IosScreenTexture screenTexture;

    public IosPhoneItemRenderer(IosScreenTexture screenTexture) {
        this.screenTexture = screenTexture;
    }

    @Override
    public void render(ItemStack stack, ModelTransformationMode mode, MatrixStack matrices,
                       VertexConsumerProvider vertexConsumers, int light, int overlay) {
        matrices.push();
        matrices.translate(0.5f, 0.5f, 0.5f);

        if (mode == ModelTransformationMode.FIRST_PERSON_RIGHT_HAND) {
            matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(-14f));
            matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(-8f));
        } else if (mode == ModelTransformationMode.FIRST_PERSON_LEFT_HAND) {
            matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(14f));
            matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(-8f));
        }

        final float hx = BODY_W * 0.5f;
        final float hy = BODY_H * 0.5f;
        final float hz = BODY_D * 0.5f;

        // 1. Render 3D metallic body + rear camera island
        VertexConsumer body = vertexConsumers.getBuffer(RenderLayer.getEntitySolid(CHASSIS_TEX));
        MatrixStack.Entry entry = matrices.peek();

        // Front bezel (near-black glass)
        quad(body, entry, -hx, -hy, hz, hx, -hy, hz, hx, hy, hz, -hx, hy, hz,
                0, 0, 1, 20, 22, 28, light, overlay);
        // Back glass (space-titanium charcoal)
        quad(body, entry, hx, -hy, -hz, -hx, -hy, -hz, -hx, hy, -hz, hx, hy, -hz,
                0, 0, -1, 46, 50, 58, light, overlay);
        // Metallic titanium side rails
        quad(body, entry, -hx, -hy, -hz, -hx, -hy, hz, -hx, hy, hz, -hx, hy, -hz,
                -1, 0, 0, 96, 102, 114, light, overlay);
        quad(body, entry, hx, -hy, hz, hx, -hy, -hz, hx, hy, -hz, hx, hy, hz,
                1, 0, 0, 96, 102, 114, light, overlay);
        quad(body, entry, -hx, hy, hz, hx, hy, hz, hx, hy, -hz, -hx, hy, -hz,
                0, 1, 0, 108, 114, 126, light, overlay);
        quad(body, entry, -hx, -hy, -hz, hx, -hy, -hz, hx, -hy, hz, -hx, -hy, hz,
                0, -1, 0, 74, 80, 90, light, overlay);

        // Rear camera plateau (top-left on back)
        float cx0 = 0.02f, cx1 = hx - 0.03f, cy0 = hy - 0.22f, cy1 = hy - 0.03f, cz = -hz - 0.016f;
        quad(body, entry, cx1, cy0, cz, cx0, cy0, cz, cx0, cy1, cz, cx1, cy1, cz,
                0, 0, -1, 30, 34, 42, light, overlay);

        // 2. Render live emissive iOS screen on front glass (fullbright so readable in dark scenes)
        final float sx = SCR_W * 0.5f;
        final float sy = SCR_H * 0.5f;
        final float sz = hz + 0.0025f;
        VertexConsumer scr = vertexConsumers.getBuffer(RenderLayer.getEntityCutoutNoCull(screenTexture.id()));
        int fullBright = LightmapTextureManager.MAX_LIGHT_COORDINATE;
        scr.vertex(entry, -sx, -sy, sz).color(255, 255, 255, 255).texture(0f, 1f)
                .overlay(overlay).light(fullBright).normal(entry, 0f, 0f, 1f);
        scr.vertex(entry, sx, -sy, sz).color(255, 255, 255, 255).texture(1f, 1f)
                .overlay(overlay).light(fullBright).normal(entry, 0f, 0f, 1f);
        scr.vertex(entry, sx, sy, sz).color(255, 255, 255, 255).texture(1f, 0f)
                .overlay(overlay).light(fullBright).normal(entry, 0f, 0f, 1f);
        scr.vertex(entry, -sx, sy, sz).color(255, 255, 255, 255).texture(0f, 0f)
                .overlay(overlay).light(fullBright).normal(entry, 0f, 0f, 1f);

        matrices.pop();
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
