// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.iosmc.companion;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AudioEffect;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.system.StructStat;
import android.util.Log;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.Arrays;

/**
 * Feeds 48 kHz stereo-duplicated 16-bit PCM into ikernel's mic-pcm.fifo whenever iOS signals
 * mic-demand.fifo. Coordinates foreground Companion focus with BackgroundService so microphone
 * input stays active when Minecraft is foregrounded, and mixes Real Mic + Minecraft Game Audio
 * according to the user's live routing toggles.
 */
final class MicLink {
    private static final String TAG = "MicLink";
    private static final String KEY = "guestMicrophone";
    static final int REQUEST = 396;
    private static final String PCM = "mic-pcm.fifo";
    private static final String DEMAND = "mic-demand.fifo";

    private static final Object GATE = new Object();
    private static Context sharedApp;
    private static boolean panelFocused;
    private static boolean bridgeBackground;
    private static volatile boolean routeRealMic = true;
    private static volatile boolean routeGameAudio = false;
    private static volatile Thread worker;
    private static FileDescriptor wakeWriter;  // guarded by GATE

    // 400 ms circular ring buffer for incoming 48 kHz mono 16-bit Minecraft game audio
    private static final Object GAME_LOCK = new Object();
    private static final int GAME_RING_CAP = 19200;
    private static final short[] GAME_RING = new short[GAME_RING_CAP];
    private static int gameReadPos;
    private static int gameWritePos;
    private static int gameAvailable;

    private final Context app;

    MicLink(MainActivity panel) {
        this.app = panel.getApplicationContext();
    }

    static boolean optedIn(Context c) {
        return c.getSharedPreferences("panel", 0).getBoolean(KEY, false);
    }

    static boolean enabled(Context c) {
        return optedIn(c)
                && c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    static void toggle(Activity a, boolean on) {
        if (on && a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            a.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST);
            return;
        }
        a.getSharedPreferences("panel", 0).edit().putBoolean(KEY, on).apply();
    }

    static void prepare(Context c, File home) {
        if (!enabled(c)) {
            removePipes(home);
            return;
        }
        for (String name : new String[]{PCM, DEMAND}) {
            try {
                Os.mkfifo(new File(home, name).getPath(), 0600);
            } catch (ErrnoException e) {
                if (e.errno != OsConstants.EEXIST) {
                    Log.w(TAG, "FIFO unavailable", e);
                    removePipes(home);
                    return;
                }
            }
        }
        if (!prepared(home)) removePipes(home);
    }

    private static void removePipes(File home) {
        for (String name : new String[]{PCM, DEMAND}) {
            String path = new File(home, name).getPath();
            try {
                StructStat st = Os.lstat(path);
                if (OsConstants.S_ISFIFO(st.st_mode) && st.st_uid == Os.getuid()) Os.remove(path);
            } catch (ErrnoException e) {
                if (e.errno != OsConstants.ENOENT) Log.w(TAG, "Cannot remove microphone FIFO", e);
            }
        }
    }

    private static boolean privatePipe(StructStat st) {
        return OsConstants.S_ISFIFO(st.st_mode) && st.st_uid == Os.getuid()
                && st.st_nlink == 1 && (st.st_mode & 07777) == 0600;
    }

    private static boolean prepared(File home) {
        try {
            return privatePipe(Os.lstat(new File(home, PCM).getPath()))
                    && privatePipe(Os.lstat(new File(home, DEMAND).getPath()));
        } catch (ErrnoException e) {
            return false;
        }
    }

    static boolean available(Context c) {
        if (Device.current(c) != Device.PHONE) return false;
        if (!enabled(c)) {
            removePipes(c.getFilesDir());
            return false;
        }
        return prepared(c.getFilesDir());
    }

    void focus(boolean focused) {
        synchronized (GATE) {
            sharedApp = app;
            panelFocused = focused;
            reconcileLocked();
        }
    }

    static void setBridgeBackground(Context c, boolean active) {
        synchronized (GATE) {
            if (c != null) sharedApp = c.getApplicationContext();
            bridgeBackground = active;
            reconcileLocked();
        }
    }

    static void setRouting(boolean realMic, boolean gameAudio) {
        routeRealMic = realMic;
        routeGameAudio = gameAudio;
        if (!gameAudio) clearGameAudio();
    }

    static void pushGameAudio(byte[] pcm16le, int len) {
        if (!routeGameAudio || pcm16le == null || len < 2) return;
        int samples = len >> 1;
        synchronized (GAME_LOCK) {
            for (int i = 0; i < samples; i++) {
                int lo = pcm16le[i * 2] & 0xFF;
                int hi = pcm16le[i * 2 + 1];
                GAME_RING[gameWritePos] = (short) ((hi << 8) | lo);
                gameWritePos = (gameWritePos + 1) % GAME_RING_CAP;
                if (gameAvailable == GAME_RING_CAP) {
                    gameReadPos = (gameReadPos + 1) % GAME_RING_CAP;
                } else {
                    gameAvailable++;
                }
            }
        }
    }

    static void clearGameAudio() {
        synchronized (GAME_LOCK) {
            gameReadPos = 0;
            gameWritePos = 0;
            gameAvailable = 0;
        }
    }

    private static int pullGameAudio(short[] dst, int count) {
        synchronized (GAME_LOCK) {
            int n = Math.min(count, gameAvailable);
            for (int i = 0; i < n; i++) {
                dst[i] = GAME_RING[gameReadPos];
                gameReadPos = (gameReadPos + 1) % GAME_RING_CAP;
            }
            gameAvailable -= n;
            for (int i = n; i < count; i++) dst[i] = 0;
            return n;
        }
    }

    private static void reconcileLocked() {
        boolean want = (panelFocused || bridgeBackground)
                && sharedApp != null
                && Device.current(sharedApp) == Device.PHONE
                && available(sharedApp);
        if (!want) {
            Thread old = worker;
            worker = null;
            if (old != null) old.interrupt();
            close(wakeWriter);
            wakeWriter = null;
        } else if (worker == null) {
            final Context ctx = sharedApp;
            worker = new Thread(() -> serve(ctx), "mic-link");
            worker.start();
        }
    }

    private static void close(FileDescriptor fd) {
        if (fd != null) try { Os.close(fd); } catch (ErrnoException ignored) {}
    }

    private static FileDescriptor pipe(Context ctx, String name) throws Exception {
        File file = new File(ctx.getFilesDir(), name);
        FileDescriptor fd = Os.open(file.getPath(), OsConstants.O_RDWR | OsConstants.O_CLOEXEC
                | OsConstants.O_NOFOLLOW | OsConstants.O_NONBLOCK, 0);
        try {
            if (!privatePipe(Os.fstat(fd)))
                throw new IOException("Expected private microphone pipe");
            return fd;
        } catch (Exception e) {
            close(fd);
            throw e;
        }
    }

    private static StructPollfd readable(FileDescriptor fd) {
        StructPollfd p = new StructPollfd();
        p.fd = fd;
        p.events = (short) OsConstants.POLLIN;
        return p;
    }

    private static int read(FileDescriptor fd, byte[] buf) throws Exception {
        try { return Os.read(fd, buf, 0, buf.length); }
        catch (ErrnoException e) {
            if (e.errno != OsConstants.EAGAIN) throw e;
            return 0;
        }
    }

    private static void serve(Context ctx) {
        Thread current = Thread.currentThread();
        try {
            while (worker == current) {
                try {
                    serveDemand(ctx, current);
                    return;
                } catch (InterruptedException e) {
                    break;
                } catch (Exception e) {
                    if (worker != current || !available(ctx)) break;
                    Log.w(TAG, "Input unavailable, waiting for fresh demand: "
                            + e.getClass().getSimpleName() + ": " + e.getMessage());
                }
                try { Thread.sleep(1000); } catch (InterruptedException e) { break; }
            }
        } finally {
            synchronized (GATE) {
                if (worker == current) worker = null;
            }
        }
    }

    private static AcousticEchoCanceler echoCanceller(AudioRecord recorder) {
        if (!AcousticEchoCanceler.isAvailable()) return null;
        AcousticEchoCanceler echo = null;
        try {
            echo = AcousticEchoCanceler.create(recorder.getAudioSessionId());
            if (echo != null && echo.setEnabled(true) == AudioEffect.SUCCESS) return echo;
        } catch (RuntimeException e) {
            Log.w(TAG, "Echo canceller unavailable", e);
        }
        if (echo != null) echo.release();
        return null;
    }

    private static void serveDemand(Context ctx, Thread current) throws Exception {
        FileDescriptor demand = null, pcm = null;
        AudioRecord recorder = null;
        AcousticEchoCanceler echo = null;
        FileDescriptor[] wake;
        synchronized (GATE) {
            if (worker != current) return;
            wake = Os.pipe();
            wakeWriter = wake[1];
        }
        try {
            demand = pipe(ctx, DEMAND);
            StructPollfd[] wait = {readable(demand), readable(wake[0])};
            byte[] requests = new byte[65536];
            read(demand, requests);
            short[] samples = new short[480];
            short[] gameSamples = new short[480];
            int lead = samples.length * 4;
            byte[] data = new byte[lead * 2];
            int fade = 0;
            long last = 0, nextCheck = 0, recorderRetryAt = 0, nextPaceNs = 0;

            while (worker == current) {
                if (last == 0) {
                    Os.poll(wait, -1);
                    if (worker != current || wait[1].revents != 0) return;
                    if ((wait[0].revents & OsConstants.POLLIN) == 0) throw new IOException("Mic poll failed");
                }
                long now = SystemClock.elapsedRealtime();
                if (read(demand, requests) > 0) last = now;
                if (last == 0 || now - last > 200) {
                    last = 0;
                    nextPaceNs = 0;
                    if (echo != null) { echo.release(); echo = null; }
                    if (recorder != null) { recorder.release(); recorder = null; }
                    if (pcm != null) { close(pcm); pcm = null; }
                    clearGameAudio();
                    continue;
                }
                if (pcm == null) {
                    if (!available(ctx)) return;
                    pcm = pipe(ctx, PCM);
                    read(pcm, requests);
                    fade = 0;
                    nextPaceNs = 0;
                    nextCheck = now + 100;
                }
                if (now >= nextCheck) {
                    if (!enabled(ctx)) return;
                    nextCheck = now + 100;
                }

                boolean fg;
                synchronized (GATE) { fg = panelFocused; }
                boolean wantReal = fg || routeRealMic;
                boolean wantGame = !fg && routeGameAudio;

                if (wantReal) {
                    if (recorder == null && now >= recorderRetryAt) {
                        try {
                            int min = AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_MONO,
                                    AudioFormat.ENCODING_PCM_16BIT);
                            AudioRecord rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 48000,
                                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 7680));
                            if (worker != current || !enabled(ctx)) {
                                rec.release();
                                return;
                            }
                            rec.startRecording();
                            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                                rec.release();
                                throw new IOException("AudioRecord did not start");
                            }
                            recorder = rec;
                            echo = echoCanceller(recorder);
                            nextPaceNs = 0;
                        } catch (Exception e) {
                            Log.w(TAG, "AudioRecord start failed (retrying in 1.5s): " + e.getMessage());
                            recorderRetryAt = now + 1500;
                        }
                    }
                } else if (recorder != null) {
                    if (echo != null) { echo.release(); echo = null; }
                    recorder.release();
                    recorder = null;
                    nextPaceNs = 0;
                }

                int n;
                if (wantReal && recorder != null) {
                    n = recorder.read(samples, 0, samples.length, AudioRecord.READ_NON_BLOCKING);
                    if (worker != current) return;
                    if (n < 0) {
                        Log.w(TAG, "AudioRecord read failed (" + n + "), restarting recorder");
                        if (echo != null) { echo.release(); echo = null; }
                        recorder.release();
                        recorder = null;
                        recorderRetryAt = now + 1000;
                        continue;
                    }
                    if (n == 0) {
                        Thread.sleep(5);
                        continue;
                    }
                    if (wantGame) {
                        pullGameAudio(gameSamples, n);
                    }
                    for (int i = 0; i < n; i++) {
                        int mixed = wantGame ? (samples[i] + gameSamples[i]) : samples[i];
                        if (mixed > 32767) mixed = 32767;
                        else if (mixed < -32768) mixed = -32768;
                        int v = mixed / 8;
                        if (fade + i < 48) v = v * (fade + i) / 48;
                        int offset = lead + 4 * i;
                        data[offset] = data[offset + 2] = (byte) v;
                        data[offset + 1] = data[offset + 3] = (byte) (v >> 8);
                    }
                } else {
                    // Real mic muted (or temporarily unavailable): pace 10 ms (480 samples) of game audio or silence
                    if (nextPaceNs == 0L) nextPaceNs = System.nanoTime();
                    nextPaceNs += 10_000_000L;
                    long waitMs = (nextPaceNs - System.nanoTime()) / 1_000_000L;
                    if (waitMs > 0) {
                        Thread.sleep(Math.min(waitMs, 15L));
                    } else if (waitMs < -80L) {
                        nextPaceNs = System.nanoTime();
                    }
                    if (worker != current) return;
                    n = samples.length;
                    if (wantGame) {
                        pullGameAudio(gameSamples, n);
                        for (int i = 0; i < n; i++) {
                            int v = gameSamples[i] / 8;
                            if (fade + i < 48) v = v * (fade + i) / 48;
                            int offset = lead + 4 * i;
                            data[offset] = data[offset + 2] = (byte) v;
                            data[offset + 1] = data[offset + 3] = (byte) (v >> 8);
                        }
                    } else {
                        Arrays.fill(data, lead, lead + n * 4, (byte) 0);
                    }
                }

                synchronized (GATE) {
                    if (worker != current) return;
                    try {
                        int prefix = fade == 0 ? lead : 0;
                        Os.write(pcm, data, lead - prefix, prefix + n * 4);
                        fade = Math.min(48, fade + n);
                    } catch (ErrnoException e) {
                        if (e.errno != OsConstants.EAGAIN) throw e;
                    }
                }
            }
        } finally {
            synchronized (GATE) {
                close(wakeWriter);
                wakeWriter = null;
            }
            close(wake[0]);
            close(pcm);
            close(demand);
            if (echo != null) echo.release();
            if (recorder != null) recorder.release();
        }
    }
}
