// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.sound.SoundCategory;
import net.minecraft.util.math.Vec3d;

import javax.sound.sampled.AudioFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Software-mixes Minecraft's active SoundSystem sources (SFX + streamed music/discs) at 48 kHz mono
 * PCM16 and streams 20 ms chunks to iOS-MC Companion over the localhost bridge.
 * IosAudioPlayer plays iOS/Discord audio on its own raw OpenAL source outside SoundSystem, so
 * this capture contains pure Minecraft game audio with zero voice-chat echo.
 */
public final class McGameAudioCapturer {
    private static final int SAMPLE_RATE = 48_000;
    private static final int CHUNK_SAMPLES = 960; // 20 ms @ 48 kHz
    private static final int MAX_CACHED_SAMPLES = 16 * 1024 * 1024; // ~32 MiB hard cap

    private static final ConcurrentHashMap<Object, short[]> STATIC_PCM = new ConcurrentHashMap<>();
    private static final AtomicInteger CACHED_SAMPLE_COUNT = new AtomicInteger(0);
    private static final ConcurrentHashMap<Object, Voice> VOICES = new ConcurrentHashMap<>();
    private static final ThreadLocal<Object> ACTIVE_STREAM_SOURCE = new ThreadLocal<>();

    private static volatile McGameAudioCapturer instance;

    private final BridgeClient bridge;
    private final IosMcConfig config;
    private volatile boolean running;
    private Thread mixerThread;

    private static final class Voice {
        volatile short[] staticSamples;
        final ConcurrentLinkedQueue<short[]> streamChunks = new ConcurrentLinkedQueue<>();
        short[] currentChunk;
        volatile boolean streaming;
        volatile boolean playing;
        volatile boolean paused;
        volatile boolean looping;
        volatile float volume = 1.0f;
        volatile float pitch = 1.0f;
        volatile boolean relative;
        volatile float attenuation = 16.0f;
        volatile double x, y, z;
        double readPos;
    }

    public McGameAudioCapturer(BridgeClient bridge, IosMcConfig config) {
        this.bridge = bridge;
        this.config = config;
        instance = this;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        mixerThread = new Thread(this::mixLoop, "iosmc-game-audio-mix");
        mixerThread.setDaemon(true);
        mixerThread.start();
    }

    public synchronized void stop() {
        running = false;
        if (mixerThread != null) mixerThread.interrupt();
    }

    public static void pushStreamSource(Object source) {
        ACTIVE_STREAM_SOURCE.set(source);
    }

    public static void popStreamSource() {
        ACTIVE_STREAM_SOURCE.remove();
    }

    public static void onStaticSoundCreated(Object staticSound, ByteBuffer sample, AudioFormat format) {
        if (staticSound == null || sample == null || format == null) return;
        short[] mono48k = decodeToMono48k(sample, format);
        if (mono48k == null || mono48k.length == 0) return;

        Object streamSrc = ACTIVE_STREAM_SOURCE.get();
        if (streamSrc != null) {
            Voice v = voiceFor(streamSrc);
            v.streaming = true;
            if (v.streamChunks.size() < 8) {
                v.streamChunks.offer(mono48k);
            }
            return;
        }

        if (CACHED_SAMPLE_COUNT.get() + mono48k.length <= MAX_CACHED_SAMPLES) {
            short[] prev = STATIC_PCM.put(staticSound, mono48k);
            int delta = mono48k.length - (prev != null ? prev.length : 0);
            CACHED_SAMPLE_COUNT.addAndGet(delta);
        }
    }

    public static void onStaticSoundClosed(Object staticSound) {
        if (staticSound == null) return;
        short[] prev = STATIC_PCM.remove(staticSound);
        if (prev != null) {
            CACHED_SAMPLE_COUNT.addAndGet(-prev.length);
        }
    }

    public static void onSourceSetBuffer(Object source, Object staticSound) {
        if (source == null) return;
        Voice v = voiceFor(source);
        v.streaming = false;
        v.streamChunks.clear();
        v.currentChunk = null;
        v.staticSamples = staticSound == null ? null : STATIC_PCM.get(staticSound);
        v.readPos = 0.0;
    }

    public static void onSourcePlay(Object source) {
        if (source == null) return;
        Voice v = voiceFor(source);
        v.readPos = 0.0;
        v.paused = false;
        v.playing = true;
    }

    public static void onSourcePause(Object source) {
        Voice v = VOICES.get(source);
        if (v != null) v.paused = true;
    }

    public static void onSourceResume(Object source) {
        Voice v = VOICES.get(source);
        if (v != null) v.paused = false;
    }

    public static void onSourceStop(Object source) {
        Voice v = VOICES.get(source);
        if (v != null) {
            v.playing = false;
            v.paused = false;
            v.readPos = 0.0;
            v.currentChunk = null;
            v.streamChunks.clear();
        }
    }

    public static void onSourceClose(Object source) {
        if (source != null) VOICES.remove(source);
    }

    public static void onSourceVolume(Object source, float volume) {
        if (source == null) return;
        voiceFor(source).volume = Math.max(0f, volume);
    }

    public static void onSourcePitch(Object source, float pitch) {
        if (source == null) return;
        voiceFor(source).pitch = Math.max(0.25f, Math.min(4.0f, pitch));
    }

    public static void onSourceLooping(Object source, boolean looping) {
        if (source == null) return;
        voiceFor(source).looping = looping;
    }

    public static void onSourcePosition(Object source, Vec3d pos) {
        if (source == null || pos == null) return;
        Voice v = voiceFor(source);
        v.x = pos.x;
        v.y = pos.y;
        v.z = pos.z;
    }

    public static void onSourceRelative(Object source, boolean relative) {
        if (source == null) return;
        voiceFor(source).relative = relative;
    }

    public static void onSourceAttenuation(Object source, float attenuation) {
        if (source == null) return;
        voiceFor(source).attenuation = Math.max(0f, attenuation);
    }

    public static void onSourceDisableAttenuation(Object source) {
        if (source == null) return;
        voiceFor(source).attenuation = 0f;
    }

    private static Voice voiceFor(Object source) {
        return VOICES.computeIfAbsent(source, k -> new Voice());
    }

    private void mixLoop() {
        int[] mix = new int[CHUNK_SAMPLES];
        byte[] pcmOut = new byte[CHUNK_SAMPLES * 2];
        int trailingSilent = 0;
        long nextTickNs = System.nanoTime();

        while (running) {
            if (!config.micGameAudio || !bridge.isConnected()) {
                trailingSilent = 0;
                sleepQuiet(40);
                nextTickNs = System.nanoTime();
                continue;
            }

            nextTickNs += 20_000_000L;
            long waitNs = nextTickNs - System.nanoTime();
            if (waitNs > 1_000_000L) {
                sleepQuiet((int) Math.min(25L, waitNs / 1_000_000L));
            } else if (waitNs < -100_000_000L) {
                nextTickNs = System.nanoTime();
            }

            float masterVol = 1.0f;
            Vec3d camPos = null;
            try {
                MinecraftClient mc = MinecraftClient.getInstance();
                if (mc != null) {
                    if (mc.options != null) {
                        masterVol = mc.options.getSoundVolume(SoundCategory.MASTER);
                    }
                    if (mc.gameRenderer != null && mc.gameRenderer.getCamera() != null) {
                        camPos = mc.gameRenderer.getCamera().getPos();
                    }
                }
            } catch (Throwable ignored) {
            }

            java.util.Arrays.fill(mix, 0);
            boolean activeAudio = false;
            int mixedVoices = 0;

            Iterator> it = VOICES.entrySet().iterator();
            while (it.hasNext()) {
                Voice v = it.next().getValue();
                if (!v.playing || v.paused) continue;

                float gain = v.volume * masterVol;
                if (!v.relative && v.attenuation > 0f && camPos != null) {
                    double dx = v.x - camPos.x;
                    double dy = v.y - camPos.y;
                    double dz = v.z - camPos.z;
                    double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    float att = (float) Math.max(0.0, 1.0 - dist / v.attenuation);
                    gain *= att;
                }
                double step = v.pitch;

                if (v.streaming) {
                    boolean write = (gain > 0.002f && mixedVoices < 24);
                    if (write) mixedVoices++;
                    for (int i = 0; i < CHUNK_SAMPLES; i++) {
                        while (v.currentChunk == null || v.readPos >= v.currentChunk.length) {
                            if (v.currentChunk != null) v.readPos -= v.currentChunk.length;
                            v.currentChunk = v.streamChunks.poll();
                            if (v.currentChunk == null) {
                                v.readPos = 0.0;
                                break;
                            }
                        }
                        if (v.currentChunk == null) break;
                        int idx = (int) v.readPos;
                        if (write && idx >= 0 && idx < v.currentChunk.length) {
                            mix[i] += Math.round(v.currentChunk[idx] * gain);
                            activeAudio = true;
                        }
                        v.readPos += step;
                    }
                } else {
                    short[] buf = v.staticSamples;
                    if (buf == null || buf.length == 0) {
                        v.playing = false;
                        continue;
                    }
                    boolean write = (gain > 0.002f && mixedVoices < 24);
                    if (write) mixedVoices++;
                    int len = buf.length;
                    for (int i = 0; i < CHUNK_SAMPLES; i++) {
                        int idx = (int) v.readPos;
                        if (idx >= len) {
                            if (v.looping) {
                                v.readPos %= len;
                                idx = (int) v.readPos;
                            } else {
                                v.playing = false;
                                break;
                            }
                        }
                        if (write) {
                            mix[i] += Math.round(buf[idx] * gain);
                            activeAudio = true;
                        }
                        v.readPos += step;
                    }
                }
            }

            if (!activeAudio) {
                if (trailingSilent >= 2) continue;
                trailingSilent++;
            } else {
                trailingSilent = 0;
            }

            for (int i = 0; i < CHUNK_SAMPLES; i++) {
                int s = mix[i];
                if (s > 32767) s = 32767;
                else if (s < -32768) s = -32768;
                pcmOut[i * 2] = (byte) (s & 0xFF);
                pcmOut[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
            }
            bridge.sendMicPcm(pcmOut, pcmOut.length);
        }
    }

    private static short[] decodeToMono48k(ByteBuffer sample, AudioFormat fmt) {
        int bits = fmt.getSampleSizeInBits();
        int ch = Math.max(1, fmt.getChannels());
        if (bits != 8 && bits != 16) return null;
        int bytesPerFrame = ch * (bits / 8);
        int avail = sample.remaining();
        int frames = avail / bytesPerFrame;
        if (frames <= 0) return null;

        ByteBuffer dup = sample.duplicate().order(fmt.isBigEndian() ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);
        boolean signed = fmt.getEncoding() != AudioFormat.Encoding.PCM_UNSIGNED;
        short[] mono = new short[frames];
        for (int i = 0; i < frames; i++) {
            int sum = 0;
            for (int c = 0; c < ch; c++) {
                if (bits == 16) {
                    int s = dup.getShort();
                    if (!signed) s = (s & 0xFFFF) - 32768;
                    sum += s;
                } else {
                    int b = dup.get();
                    int s = signed ? (b << 8) : (((b & 0xFF) - 128) << 8);
                    sum += s;
                }
            }
            mono[i] = (short) (sum / ch);
        }

        float srcRate = fmt.getSampleRate();
        if (srcRate <= 0f || Math.abs(srcRate - SAMPLE_RATE) < 10f) {
            return mono;
        }
        int outFrames = Math.max(1, (int) Math.round(frames * ((double) SAMPLE_RATE / srcRate)));
        short[] out = new short[outFrames];
        double ratio = (double) (frames - 1) / Math.max(1, outFrames - 1);
        for (int i = 0; i < outFrames; i++) {
            double pos = i * ratio;
            int idx = (int) pos;
            int next = Math.min(frames - 1, idx + 1);
            double frac = pos - idx;
            out[i] = (short) Math.round(mono[idx] + (mono[next] - mono[idx]) * frac);
        }
        return out;
    }

    private static void sleepQuiet(int ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }
}
