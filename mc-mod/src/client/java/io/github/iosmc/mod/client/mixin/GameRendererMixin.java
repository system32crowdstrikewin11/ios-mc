// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client.mixin;

import io.github.iosmc.mod.client.McVirtualCamera;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.Perspective;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.RenderTickCounter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    @Inject(method = "renderWorld", at = @At("HEAD"))
    private void iosmc$renderOffscreenSelfie(RenderTickCounter tickCounter, CallbackInfo ci) {
        if (!McVirtualCamera.shouldRunSelfiePass()) return;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) return;

        Perspective saved = client.options.getPerspective();
        McVirtualCamera.setSelfiePass(true);
        try {
            client.options.setPerspective(Perspective.THIRD_PERSON_FRONT);
            ((GameRenderer) (Object) this).renderWorld(tickCounter);
        } finally {
            client.options.setPerspective(saved);
            McVirtualCamera.setSelfiePass(false);
        }
    }
}
