// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client.mixin;

import io.github.iosmc.mod.IosPhoneItem;
import io.github.iosmc.mod.client.McVirtualCamera;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.model.ModelPart;
import net.minecraft.client.render.entity.model.BipedEntityModel;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.Arm;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Raises the local player's phone-holding arm straight toward the offscreen front selfie camera
 * during the throttled selfie pass, while the phone model itself is hidden so the viewfinder looks
 * like the character is holding the camera out in a selfie pose.
 */
@Mixin(BipedEntityModel.class)
public abstract class BipedEntityModelMixin<T extends LivingEntity> {
    @Shadow @Final public ModelPart rightArm;
    @Shadow @Final public ModelPart leftArm;

    @Inject(method = "setAngles(Lnet/minecraft/entity/LivingEntity;FFFFF)V", at = @At("TAIL"))
    private void iosmc$poseSelfieArm(T entity, float limbAngle, float limbDistance,
                                     float animationProgress, float headYaw, float headPitch,
                                     CallbackInfo ci) {
        if (!McVirtualCamera.isSelfiePass()) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || entity != mc.player) return;

        boolean mainIsPhone = mc.player.getMainHandStack().getItem() instanceof IosPhoneItem;
        boolean offIsPhone = mc.player.getOffHandStack().getItem() instanceof IosPhoneItem;
        boolean mainRight = mc.player.getMainArm() == Arm.RIGHT;
        boolean useRightArm = mainIsPhone ? mainRight : (offIsPhone ? !mainRight : mainRight);

        float headPitchRad = headPitch * ((float) Math.PI / 180f);
        float headYawRad = headYaw * ((float) Math.PI / 180f);

        ModelPart arm = useRightArm ? this.rightArm : this.leftArm;
        arm.pitch = -((float) Math.PI / 2f) + headPitchRad;
        arm.yaw = headYawRad + (useRightArm ? -0.34f : 0.34f);
        arm.roll = useRightArm ? 0.10f : -0.10f;
    }
}
