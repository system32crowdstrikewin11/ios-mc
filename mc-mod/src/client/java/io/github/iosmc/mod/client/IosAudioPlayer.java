// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client;

import org.lwjgl.openal.AL10;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/**
 * Streams 16-bit PCM audio packets received over the loopback bridge directly into Minecraft's
 * foreground OpenAL context, bypassing Android's background AudioFlinger muting.
 */
public final class IosAudioPlayer {
    private static final int NUM_BUFFERS = 8;

    private int source = 0;
    private int[] freeBuffers = new int[NUM_BUFFERS];
    private int freeCount = 0;
    private boolean initialized = false;
    private boolean failed = false;

    public void tick(BridgeClient bridge, boolean enabled) {
        if (failed) return;
        if (!enabled || !bridge.isConnected()) {
            bridge.clearAudioQueue();
            if (initialized && source != 0) {
                if (AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE) == AL10.AL_PLAYING) {
                    AL10.alSourceStop(source);
                }
                reclaimProcessed();
            }
            return;
        }
        if (!initialized && !init()) return;

        reclaimProcessed();

        BridgeClient.AudioChunk chunk;
        while (freeCount > 0 && (chunk = bridge.pollAudioChunk()) != null) {
            int bufId = freeBuffers[--freeCount];
            int format = (chunk.channels == 1) ? AL10.AL_FORMAT_MONO16 : AL10.AL_FORMAT_STEREO16;
            ByteBuffer nativeBuf = MemoryUtil.memAlloc(chunk.pcm16.length);
            try {
                nativeBuf.put(chunk.pcm16).flip();
                AL10.alBufferData(bufId, format, nativeBuf, chunk.sampleRate);
            } finally {
                MemoryUtil.memFree(nativeBuf);
            }
            AL10.alSourceQueueBuffers(source, bufId);
        }

        int queued = AL10.alGetSourcei(source, AL10.AL_BUFFERS_QUEUED);
        int state = AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE);
        if (queued > 0 && state != AL10.AL_PLAYING) {
            AL10.alSourcePlay(source);
        }
    }

    private boolean init() {
        try {
            source = AL10.alGenSources();
            if (source == 0) return false;
            AL10.alSourcei(source, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
            AL10.alSource3f(source, AL10.AL_POSITION, 0f, 0f, 0f);
            AL10.alSourcef(source, AL10.AL_GAIN, 1.0f);
            for (int i = 0; i < NUM_BUFFERS; i++) {
                freeBuffers[i] = AL10.alGenBuffers();
            }
            freeCount = NUM_BUFFERS;
            initialized = true;
            return true;
        } catch (Throwable t) {
            failed = true;
            return false;
        }
    }

    private void reclaimProcessed() {
        int processed = AL10.alGetSourcei(source, AL10.AL_BUFFERS_PROCESSED);
        while (processed > 0) {
            int bufId = AL10.alSourceUnqueueBuffers(source);
            if (bufId != 0 && freeCount < freeBuffers.length) {
                freeBuffers[freeCount++] = bufId;
            }
            processed--;
        }
    }
}
