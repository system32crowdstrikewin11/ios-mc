// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client.mixin;

import io.github.iosmc.mod.client.McGameAudioCapturer;
import net.minecraft.client.sound.StaticSound;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.sound.sampled.AudioFormat;
import java.nio.ByteBuffer;

@Mixin(StaticSound.class)
public abstract class StaticSoundMixin {
    @Inject(method = "<init>", at = @At("TAIL"))
    private void iosmc$onCreate(ByteBuffer sample, AudioFormat format, CallbackInfo ci) {
        McGameAudioCapturer.onStaticSoundCreated(this, sample, format);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void iosmc$onClose(CallbackInfo ci) {
        McGameAudioCapturer.onStaticSoundClosed(this);
    }
}
