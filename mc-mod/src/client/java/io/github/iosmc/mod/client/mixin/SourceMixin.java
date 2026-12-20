// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client.mixin;

import io.github.iosmc.mod.client.McGameAudioCapturer;
import net.minecraft.client.sound.AudioStream;
import net.minecraft.client.sound.Source;
import net.minecraft.client.sound.StaticSound;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Source.class)
public abstract class SourceMixin {
    @Inject(method = "setBuffer", at = @At("HEAD"))
    private void iosmc$onSetBuffer(StaticSound sound, CallbackInfo ci) {
        McGameAudioCapturer.onSourceSetBuffer(this, sound);
    }

    @Inject(method = "setStream", at = @At("HEAD"))
    private void iosmc$onSetStreamHead(AudioStream stream, CallbackInfo ci) {
        McGameAudioCapturer.pushStreamSource(this);
    }

    @Inject(method = "setStream", at = @At("RETURN"))
    private void iosmc$onSetStreamReturn(AudioStream stream, CallbackInfo ci) {
        McGameAudioCapturer.popStreamSource();
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void iosmc$onTickHead(CallbackInfo ci) {
        McGameAudioCapturer.pushStreamSource(this);
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void iosmc$onTickReturn(CallbackInfo ci) {
        McGameAudioCapturer.popStreamSource();
    }

    @Inject(method = "play", at = @At("HEAD"))
    private void iosmc$onPlay(CallbackInfo ci) {
        McGameAudioCapturer.onSourcePlay(this);
    }

    @Inject(method = "pause", at = @At("HEAD"))
    private void iosmc$onPause(CallbackInfo ci) {
        McGameAudioCapturer.onSourcePause(this);
    }

    @Inject(method = "resume", at = @At("HEAD"))
    private void iosmc$onResume(CallbackInfo ci) {
        McGameAudioCapturer.onSourceResume(this);
    }

    @Inject(method = "stop", at = @At("HEAD"))
    private void iosmc$onStop(CallbackInfo ci) {
        McGameAudioCapturer.onSourceStop(this);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void iosmc$onClose(CallbackInfo ci) {
        McGameAudioCapturer.onSourceClose(this);
    }

    @Inject(method = "setVolume", at = @At("HEAD"))
    private void iosmc$onSetVolume(float volume, CallbackInfo ci) {
        McGameAudioCapturer.onSourceVolume(this, volume);
    }

    @Inject(method = "setPitch", at = @At("HEAD"))
    private void iosmc$onSetPitch(float pitch, CallbackInfo ci) {
        McGameAudioCapturer.onSourcePitch(this, pitch);
    }

    @Inject(method = "setLooping", at = @At("HEAD"))
    private void iosmc$onSetLooping(boolean looping, CallbackInfo ci) {
        McGameAudioCapturer.onSourceLooping(this, looping);
    }

    @Inject(method = "setPosition", at = @At("HEAD"))
    private void iosmc$onSetPosition(Vec3d pos, CallbackInfo ci) {
        McGameAudioCapturer.onSourcePosition(this, pos);
    }

    @Inject(method = "setRelative", at = @At("HEAD"))
    private void iosmc$onSetRelative(boolean relative, CallbackInfo ci) {
        McGameAudioCapturer.onSourceRelative(this, relative);
    }

    @Inject(method = "setAttenuation", at = @At("HEAD"))
    private void iosmc$onSetAttenuation(float attenuation, CallbackInfo ci) {
        McGameAudioCapturer.onSourceAttenuation(this, attenuation);
    }

    @Inject(method = "disableAttenuation", at = @At("HEAD"))
    private void iosmc$onDisableAttenuation(CallbackInfo ci) {
        McGameAudioCapturer.onSourceDisableAttenuation(this);
    }
}
