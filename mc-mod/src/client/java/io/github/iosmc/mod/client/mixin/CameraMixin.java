// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client.mixin;

import io.github.iosmc.mod.client.McVirtualCamera;
import net.minecraft.client.render.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(Camera.class)
public abstract class CameraMixin {
    @ModifyArg(
            method = "update",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/Camera;clipToSpace(F)F"),
            index = 0,
            require = 0
    )
    private float iosmc$armLengthSelfieDistance(float desiredDistance) {
        return McVirtualCamera.isSelfiePass() ? 1.55f : desiredDistance;
    }
}
