// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client;

import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC10;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;

/**
 * Streams 16-bit PCM audio packets received over the loopback bridge directly into Minecraft's
 * foreground OpenAL context, bypassing Android's background AudioFlinger muting.
 */
public final class IosAudioPlayer {
    private static final Logger LOG = LoggerFactory.getLogger("iOS-MC");
    private static final int NUM_BUFFERS = 16;
    private static final long RETRY_COOLDOWN_NS = 2_000_000_000L;

    private int source = 0;
    private final int[] freeBuffers = new int[NUM_BUFFERS];
    private int freeCount = 0;
    private boolean initialized = false;
    private boolean loggedFirstChunk = false;
    private long nextRetryNs = 0L;

    public void tick(BridgeClient bridge, boolean enabled) {
        if (!enabled || !bridge.isConnected()) {
            bridge.clearAudioQueue();
            if (initialized && source != 0 && ALC10.alcGetCurrentContext() != 0L && AL10.alIsSource(source)) {
                if (AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE) == AL10.AL_PLAYING) {
                    AL10.alSourceStop(source);
                }
                reclaimProcessed();
            }
            return;
        }

        // Wait until Minecraft has initialized OpenAL (Oboe Default) on the Render thread
        if (ALC10.alcGetCurrentContext() == 0L) {
            bridge.clearAudioQueue();
            return;
        }

        // Recover automatically if Minecraft reloaded its sound engine / OpenAL context
        if (initialized && (source == 0 || !AL10.alIsSource(source))) {
            initialized = false;
            source = 0;
            freeCount = 0;
            loggedFirstChunk = false;
        }

        if (!initialized) {
            long now = System.nanoTime();
            if (now < nextRetryNs) {
                bridge.clearAudioQueue();
                return;
            }
            if (!init()) {
                nextRetryNs = now + RETRY_COOLDOWN_NS;
                bridge.clearAudioQueue();
                return;
            }
        }

        reclaimProcessed();

        BridgeClient.AudioChunk chunk;
        while (freeCount > 0 && (chunk = bridge.pollAudioChunk()) != null) {
            if (!loggedFirstChunk) {
                loggedFirstChunk = true;
                LOG.info("IosAudioPlayer playing first iOS audio chunk ({} Hz, {} ch, {} bytes)",
                        chunk.sampleRate, chunk.channels, chunk.pcm16.length);
            }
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
            AL10.alGetError(); // clear stale error
            int src = AL10.alGenSources();
            int err = AL10.alGetError();
            if (src == 0 || err != AL10.AL_NO_ERROR) {
                LOG.warn("IosAudioPlayer alGenSources failed (src={}, err=0x{})", src, Integer.toHexString(err));
                return false;
            }
            AL10.alSourcei(src, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
            AL10.alSource3f(src, AL10.AL_POSITION, 0f, 0f, 0f);
            AL10.alSourcef(src, AL10.AL_GAIN, 1.0f);
            for (int i = 0; i < NUM_BUFFERS; i++) {
                freeBuffers[i] = AL10.alGenBuffers();
            }
            source = src;
            freeCount = NUM_BUFFERS;
            initialized = true;
            LOG.info("IosAudioPlayer initialized on OpenAL source={} ({} buffers)", source, NUM_BUFFERS);
            return true;
        } catch (Throwable t) {
            LOG.warn("IosAudioPlayer init deferred: {}", t.toString());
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
