#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Builds the rebranded iOS-MC Companion APK from pinned tiann/iDroid @ 7d733b6
# by patching app/jni/display.c + Java/res/manifest and reusing SHA256-verified
# upstream native binaries & iOS assets from iDroid-beta.apk.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/companion/upstream.env"

MODE="full"
SRC_IDROID="${IDROID_SRC:-$ROOT/iDroid}"
WORK="${COMPANION_WORK:-$ROOT/.cache/companion-work}"
OUT_DIR="${COMPANION_OUT:-$ROOT/out}"

while [ $# -gt 0 ]; do
  case "$1" in
    --prepare-only) MODE="prepare" ;;
    --src) SRC_IDROID="$2"; shift ;;
    --work) WORK="$2"; shift ;;
    --out) OUT_DIR="$2"; shift ;;
    *) echo "Unknown arg: $1" >&2; exit 2 ;;
  esac
  shift
done

[ -d "$SRC_IDROID/app/src/dev/idroid/panel" ] || { echo "Missing iDroid source at $SRC_IDROID" >&2; exit 1; }
GOT_COMMIT="$(git -C "$SRC_IDROID" rev-parse HEAD)"
if [ "$GOT_COMMIT" != "$UPSTREAM_COMMIT" ]; then
  echo "ERROR: expected iDroid @ $UPSTREAM_COMMIT, got $GOT_COMMIT" >&2
  exit 1
fi

rm -rf "$WORK"
mkdir -p "$WORK"
cp -a "$SRC_IDROID/CMakeLists.txt" "$SRC_IDROID/app" "$SRC_IDROID/kernel" "$SRC_IDROID/tools" "$SRC_IDROID/LICENSE" "$WORK/"

# Apply deterministic rebranding & bridge patches with strict anchor verification
python3 - "$WORK" "$ROOT/companion" "$APP_PACKAGE" "$APP_PACKAGE_PATH" "$APP_JNI_PREFIX" "$APP_NAME" "$DISPLAY_SOCKET_NAME" <<'PYEOF'
import os, re, shutil, sys
from pathlib import Path

work = Path(sys.argv[1])
comp = Path(sys.argv[2])
pkg = sys.argv[3]
pkg_path = sys.argv[4]
jni_prefix = sys.argv[5]
app_name = sys.argv[6]
sock_name = sys.argv[7]

def replace_exact(path: Path, old: str, new: str, label: str):
    txt = path.read_text(encoding="utf-8")
    if old not in txt:
        raise SystemExit(f"PATCH ANCHOR NOT FOUND ({label}) in {path}")
    if txt.count(old) != 1:
        raise SystemExit(f"PATCH ANCHOR NOT UNIQUE ({label}) in {path}: count={txt.count(old)}")
    path.write_text(txt.replace(old, new, 1), encoding="utf-8")

# 1. Isolate abstract display socket name so we never collide with stock dev.idroid.panel
replace_exact(
    work / "kernel/display_link.h",
    '#define IDROID_DISPLAY_LINK_NAME "idroid-display"',
    f'#define IDROID_DISPLAY_LINK_NAME "{sock_name}"',
    "display_link.h socket name",
)

# 1b. Raise kMaxQlimit above kDefaultQlimit so FigRemoteQueue (AVCaptureVideoDataOutput)
# can bump MACH_PORT_LIMITS_INFO via MIG 3218 without KERN_INVALID_VALUE (err=-16662, iDroid #2658).
replace_exact(
    work / "kernel/ipc.cpp",
    "constexpr uint32_t kDefaultQlimit = 1024;\nconstexpr uint32_t kMaxQlimit = 1024;",
    "constexpr uint32_t kDefaultQlimit = 1024;\nconstexpr uint32_t kMaxQlimit = 65536;",
    "ipc.cpp kMaxQlimit for FigRemoteQueue",
)

# 2. Copy native bridge_tap.{h,c} and patch app/jni/display.c
shutil.copy2(comp / "jni/bridge_tap.h", work / "app/jni/bridge_tap.h")
shutil.copy2(comp / "jni/bridge_tap.c", work / "app/jni/bridge_tap.c")

display_c = work / "app/jni/display.c"
replace_exact(
    display_c,
    '#include "../../kernel/display_link.h"',
    '#include "../../kernel/display_link.h"\n#include "bridge_tap.h"',
    "display.c include bridge_tap.h",
)

replace_exact(
    display_c,
    """static void send_showing(void) {  // g_lock held
  if (g_client < 0) return;
  const uint32_t flags = ((!g_layer && !g_has_surface) ? kDisplayShowingHidden : 0u) | kDisplayTellsGlassTimes |
                         kDisplayPacesFrames;
  struct DisplayPacket p = {kDisplayShowing, g_layer != NULL, buffer_release_api() != NULL, kDisplayVersion, flags};""",
    """static void send_showing(void) {  // g_lock held
  if (g_client < 0) return;
  const int bridge = bridge_tap_is_active();
  const int showing = (g_layer != NULL) || bridge;
  const uint32_t flags = (g_layer != NULL)
      ? (kDisplayTellsGlassTimes | kDisplayPacesFrames)
      : (bridge ? 0u : (((!g_has_surface) ? kDisplayShowingHidden : 0u) | kDisplayTellsGlassTimes | kDisplayPacesFrames));
  struct DisplayPacket p = {kDisplayShowing, showing, buffer_release_api() != NULL, kDisplayVersion, flags};""",
    "display.c send_showing bridge visibility",
)

replace_exact(
    display_c,
    """      const int had_frame = b && g_layer;
      if (had_frame) ++g_frames;
      if (had_frame && !skip) {
        apply(b->buffer, b->width, b->height, fence, p.c, p.d, not_before_ns);
        resized = g_size_changed;
        g_size_changed = 0;
        pthread_mutex_unlock(&g_lock);
      } else {
        uint32_t generation = g_generation;
        pthread_mutex_unlock(&g_lock);
        release_frame(generation, p.c, fence, (p.d & kDisplayReleaseFences) != 0);
      }""",
    """      const int bridge_on = bridge_tap_is_active();
      const int had_frame = b && (g_layer != NULL || bridge_on);
      if (had_frame) ++g_frames;
      if (b && g_layer && !skip) {
        int tap_fence = (bridge_on && fence >= 0) ? fcntl(fence, F_DUPFD_CLOEXEC, 0) : -1;
        AHardwareBuffer* tap_buf = bridge_on ? b->buffer : NULL;
        uint32_t tap_w = b->width, tap_h = b->height;
        uint32_t generation = g_generation;
        apply(b->buffer, b->width, b->height, fence, p.c, p.d, not_before_ns);
        resized = g_size_changed;
        g_size_changed = 0;
        if (tap_buf) AHardwareBuffer_acquire(tap_buf);
        pthread_mutex_unlock(&g_lock);
        if (tap_buf) {
          bridge_tap_submit(tap_buf, tap_w, tap_h, tap_fence, generation, p.c, 0, 0);
          AHardwareBuffer_release(tap_buf);
        }
      } else if (b && bridge_on) {
        uint32_t generation = g_generation;
        AHardwareBuffer* tap_buf = b->buffer;
        uint32_t tap_w = b->width, tap_h = b->height;
        if (tap_w != g_frame_width || tap_h != g_frame_height) {
          g_frame_width = tap_w;
          g_frame_height = tap_h;
        }
        AHardwareBuffer_acquire(tap_buf);
        pthread_mutex_unlock(&g_lock);
        bridge_tap_submit(tap_buf, tap_w, tap_h, fence, generation, p.c, (p.d & kDisplayReleaseFences) != 0, 1);
        AHardwareBuffer_release(tap_buf);
      } else {
        uint32_t generation = g_generation;
        pthread_mutex_unlock(&g_lock);
        release_frame(generation, p.c, fence, (p.d & kDisplayReleaseFences) != 0);
      }""",
    "display.c serve bridge frame tap",
)

# Append bridge JNI functions to display.c
with display_c.open("a", encoding="utf-8") as f:
    f.write("""
static void ensure_listener_started_locked(void) {
  if (!g_started) {
    g_on_commit = dlsym(RTLD_DEFAULT, "ASurfaceTransaction_setOnCommit");
    g_started = 1;
    pthread_t t;
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED);
    pthread_create(&t, &attr, listen_main, NULL);
    pthread_attr_destroy(&attr);
  }
}

JNIEXPORT void JNICALL Java_dev_idroid_panel_DisplayLink_setBridgeConfigNative(
    JNIEnv* env, jclass cls, jboolean active, jint req_w, jint req_h, jint max_fps) {
  (void)env;
  (void)cls;
  bridge_tap_init(release_frame);
  bridge_tap_set_config(active ? 1 : 0, req_w, req_h, max_fps);
  pthread_mutex_lock(&g_lock);
  if (active) ensure_listener_started_locked();
  send_showing();
  pthread_mutex_unlock(&g_lock);
}

JNIEXPORT jint JNICALL Java_dev_idroid_panel_DisplayLink_waitBridgeFrameNative(
    JNIEnv* env, jclass cls, jobject direct_buf, jintArray meta_arr, jint timeout_ms) {
  (void)cls;
  if (!direct_buf || !meta_arr) return 0;
  uint8_t* dst = (uint8_t*)(*env)->GetDirectBufferAddress(env, direct_buf);
  jlong cap = (*env)->GetDirectBufferCapacity(env, direct_buf);
  if (!dst || cap <= 0 || cap > INT32_MAX) return 0;
  if ((*env)->GetArrayLength(env, meta_arr) < 4) return 0;
  jint meta[4] = {0, 0, 0, 0};
  (*env)->GetIntArrayRegion(env, meta_arr, 0, 4, meta);
  uint32_t last_seq = (uint32_t)meta[0];
  int out_w = 0, out_h = 0, out_flags = 0;
  int n = bridge_tap_wait_frame(dst, (int)cap, &last_seq, &out_w, &out_h, &out_flags, timeout_ms);
  meta[0] = (jint)last_seq;
  meta[1] = (jint)out_w;
  meta[2] = (jint)out_h;
  meta[3] = (jint)out_flags;
  (*env)->SetIntArrayRegion(env, meta_arr, 0, 4, meta);
  return (jint)n;
}
""")

# 3. Patch DisplayLink.java with bridge native declarations
display_link_java = work / "app/src/dev/idroid/panel/DisplayLink.java"
replace_exact(
    display_link_java,
    "    private static native void setDisplayRefreshRate(int displayId, float modeHz, float liveHz, boolean capped);",
    """    private static native void setDisplayRefreshRate(int displayId, float modeHz, float liveHz, boolean capped);

    static void setBridgeConfig(boolean active, int reqW, int reqH, int maxFps) {
        if (LOADED) setBridgeConfigNative(active, reqW, reqH, maxFps);
    }

    static int waitBridgeFrame(java.nio.ByteBuffer directBuf, int[] meta, int timeoutMs) {
        return LOADED ? waitBridgeFrameNative(directBuf, meta, timeoutMs) : 0;
    }

    private static native void setBridgeConfigNative(boolean active, int reqW, int reqH, int maxFps);

    private static native int waitBridgeFrameNative(java.nio.ByteBuffer directBuf, int[] meta, int timeoutMs);""",
    "DisplayLink.java bridge natives",
)

# 4. Patch BackgroundService.java to keep McBridgeServer & MicLink alive in background (with microphone FGS type on API 34+)
bg_java = work / "app/src/dev/idroid/panel/BackgroundService.java"
replace_exact(
    bg_java,
    "        startForeground(NOTIFICATION, n);\n        // Not restarted by the system: a new process has no system running until a boot.",
    """        if (android.os.Build.VERSION.SDK_INT >= 34) {
            int fgsType = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
            if (MicLink.enabled(this)) {
                fgsType |= android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            }
            try {
                startForeground(NOTIFICATION, n, fgsType);
            } catch (SecurityException e) {
                Log.w("iDroid", "microphone FGS denied, falling back to specialUse", e);
                startForeground(NOTIFICATION, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            }
        } else {
            startForeground(NOTIFICATION, n);
        }
        McBridgeServer.syncWithPreference(this);
        // Not restarted by the system: a new process has no system running until a boot.""",
    "BackgroundService.java start bridge + mic FGS",
)
replace_exact(
    bg_java,
    "    @Override\n    public void onDestroy() {\n        if (running == this) running = null;\n        super.onDestroy();\n    }",
    "    @Override\n    public void onDestroy() {\n        MicLink.setBridgeBackground(this, false);\n        McBridgeServer.stop();\n        if (running == this) running = null;\n        super.onDestroy();\n    }",
    "BackgroundService.java stop bridge + mic",
)

# 4b. Patch MainActivity.java so background bridge AudioLink yields cleanly when Companion is foregrounded
main_java = work / "app/src/dev/idroid/panel/MainActivity.java"
replace_exact(
    main_java,
    "        final AudioLink startSound = new AudioLink();\n        sound = startSound;",
    "        McBridgeServer.setMainForeground(true);\n        final AudioLink startSound = new AudioLink();\n        sound = startSound;",
    "MainActivity.java foreground audio handoff",
)
replace_exact(
    main_java,
    "        if (volume != null) volume.stop();\n        if (sound != null) sound.stop();\n        link.stop();",
    "        if (volume != null) volume.stop();\n        if (sound != null) sound.stop();\n        McBridgeServer.setMainForeground(false);\n        link.stop();",
    "MainActivity.java background audio handoff",
)

# 4c. Patch Device.java for exact stock iPhone 14 390x844pt aspect when bridge is enabled
device_java = work / "app/src/dev/idroid/panel/Device.java"
replace_exact(
    device_java,
    """        return new PhoneDisplay(points, quality, power != null && power.isPowerSaveMode(),
                Math.min(w, h), Math.max(w, h));""",
    """        boolean bridgeStockAspect = McBridgeServer.isEnabled(c);
        return new PhoneDisplay(points, quality, power != null && power.isPowerSaveMode(),
                bridgeStockAspect ? 0 : Math.min(w, h), bridgeStockAspect ? 0 : Math.max(w, h));""",
    "Device.java stock 390x844pt iPhone 14 aspect",
)

# 5. Patch SettingsActivity.java to expose Minecraft Bridge controls & rebrand title
settings_java = work / "app/src/dev/idroid/panel/SettingsActivity.java"
replace_exact(
    settings_java,
    """        if (current == Device.PHONE) {
            android.content.SharedPreferences prefs = getSharedPreferences("panel", MODE_PRIVATE);
            ui.switchRow(g, getString(R.string.stop_on_remove), getString(R.string.stop_on_remove_detail),
                    prefs.getBoolean(BackgroundService.STOP_ON_REMOVE, false),
                    (button, checked) -> prefs.edit().putBoolean(BackgroundService.STOP_ON_REMOVE, checked).apply());
        }""",
    """        if (current == Device.PHONE) {
            android.content.SharedPreferences prefs = getSharedPreferences("panel", MODE_PRIVATE);
            ui.switchRow(g, getString(R.string.stop_on_remove), getString(R.string.stop_on_remove_detail),
                    prefs.getBoolean(BackgroundService.STOP_ON_REMOVE, false),
                    (button, checked) -> prefs.edit().putBoolean(BackgroundService.STOP_ON_REMOVE, checked).apply());
            LinearLayout cacheGroup = group("iOS Cache & Repair");
            McBridgeServer.addIconsCacheRow(this, cacheGroup);
            LinearLayout mcGroup = group("Minecraft Bridge");
            ui.switchRow(mcGroup, "Enable Minecraft Bridge", McBridgeServer.statusSummary(this),
                    McBridgeServer.isEnabled(this),
                    (button, checked) -> {
                        McBridgeServer.setEnabled(this, checked);
                        button.post(this::render);
                    });
            ui.switchRow(mcGroup, "Real Mic in Minecraft",
                    "Keep Android microphone active in background while playing Minecraft",
                    McBridgeServer.isMicRealEnabled(this),
                    (button, checked) -> McBridgeServer.setMicRealEnabled(this, checked));
            ui.switchRow(mcGroup, "Mix Minecraft Game Audio into Mic",
                    "Stream in-game Minecraft SFX & music into iOS microphone input",
                    McBridgeServer.isMicGameEnabled(this),
                    (button, checked) -> McBridgeServer.setMicGameEnabled(this, checked));
            String tok = McBridgeServer.token(this);
            row(mcGroup, "Copy Pairing Token", tok.substring(0, 8) + "…" + tok.substring(24) + " · Tap to copy", v -> {
                McBridgeServer.copyTokenToClipboard(this);
                android.widget.Toast.makeText(this, "Bridge token copied to clipboard", android.widget.Toast.LENGTH_SHORT).show();
            });
            row(mcGroup, "Regenerate Token", "Invalidates previous Minecraft pairing token", v -> {
                McBridgeServer.regenerateToken(this);
                render();
            });
            row(mcGroup, "Apply Low-Res MC Preset (390pt @ 2x, 60 Hz, 512 MiB GPU)",
                    "Prevents jetsam wallpaper/Gallery crashes & halves GPU load with MojoLauncher", v -> {
                McBridgeServer.applyLowResPreset(this);
                render();
                new android.app.AlertDialog.Builder(this)
                        .setTitle("Restart iOS to apply preset?")
                        .setMessage("Saved 390pt @ 2x + 60 Hz + 512 MiB GPU surface RAM. Restart iOS now so it takes effect immediately.")
                        .setPositiveButton("Restart iOS Now", (d, w) -> {
                            final android.content.Context app = getApplicationContext();
                            new Thread(() -> {
                                Kernel.restart(app);
                                runOnUiThread(() -> startActivity(
                                        new android.content.Intent(app, MainActivity.class)
                                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)));
                            }, "mc-preset-restart").start();
                        })
                        .setNegativeButton("Later", null)
                        .show();
            });
        }""",
    "SettingsActivity.java Minecraft Bridge section",
)
replace_exact(
    settings_java,
    '        TextView name = label(head, "iDroid", 24, WHITE);',
    f'        TextView name = label(head, "{app_name}", 24, WHITE);',
    "SettingsActivity.java about heading",
)

# 5b. Patch Gpu.java to cap surface RAM at 512 MiB when Minecraft Bridge is enabled (prevents jetsam OOM with MojoLauncher)
gpu_java = work / "app/src/dev/idroid/panel/Gpu.java"
replace_exact(
    gpu_java,
    '                List<String> cmd = a.command(libs, host, policy.turnip);\n                cmd.addAll(hostFlags(home));',
    '                List<String> cmd = a.command(libs, host, policy.turnip);\n                cmd.addAll(hostFlags(home));\n                if (c.getSharedPreferences("panel", android.content.Context.MODE_PRIVATE).getBoolean("mc_bridge_enabled", false) && !cmd.contains("--surface-ram")) {\n                    Collections.addAll(cmd, "--surface-ram", "512");\n                }',
    "Gpu.java 512 MiB surface-ram co-residency cap",
)

# 5c. Patch CameraLink.java to reuse preview stream for stills when Minecraft Bridge is enabled
# (avoids multi-hundred-MB 12MP YUV DMA-BUF/ISP ring spikes that trigger lmkd LOW_MEMORY kills)
camera_java = work / "app/src/dev/idroid/panel/CameraLink.java"
replace_exact(
    camera_java,
    '        if (constrainedMemory(context)) {\n            Size preview = previewSize(context, sizes);\n            if (preview != null) return preview;',
    '        if (constrainedMemory(context) || context.getSharedPreferences("panel", Context.MODE_PRIVATE).getBoolean("mc_bridge_enabled", false)) {\n            Size preview = previewSize(context, sizes);\n            if (preview != null) return preview;',
    "CameraLink.java co-residency low-memory still path",
)

# 5d. Patch CameraLink.java to accept Virtual Minecraft Camera NV12 frames when Minecraft is connected
replace_exact(
    camera_java,
    '        Size sentPreview, sentStill;\n        Client(LocalSocket socket, boolean front, boolean wide) {',
    '        Size sentPreview, sentStill;\n        volatile boolean virtual;\n        volatile boolean virtualHeaderSent;\n        final java.util.concurrent.atomic.AtomicInteger pendingVirtualShots = new java.util.concurrent.atomic.AtomicInteger();\n        final Object writeLock = new Object();\n        Client(LocalSocket socket, boolean front, boolean wide) {',
    "CameraLink.java Client virtual fields",
)
replace_exact(
    camera_java,
    '    private volatile Client current;\n',
    '    private static volatile CameraLink instance;\n    private final java.util.concurrent.atomic.AtomicBoolean virtualSending = new java.util.concurrent.atomic.AtomicBoolean(false);\n    private volatile Client current;\n',
    "CameraLink.java static instance",
)
replace_exact(
    camera_java,
    '        new Thread(this::serve, "camera-link").start();\n    }',
    '        instance = this;\n        new Thread(this::serve, "camera-link").start();\n    }',
    "CameraLink.java assign instance",
)
replace_exact(
    camera_java,
    '            Client active = client;\n            activity.runOnUiThread(() -> startWhenAllowed(active));',
    '            Client active = client;\n            McBridgeServer.onIosCameraModeChanged(mode);\n            if (McBridgeServer.isVirtualCameraActive()) {\n                active.virtual = true;\n                sendVirtualHeader(active);\n            } else {\n                activity.runOnUiThread(() -> startWhenAllowed(active));\n            }',
    "CameraLink.java handleClient virtual hook",
)
replace_exact(
    camera_java,
    '                if (wasCurrent) Log.i("iDroidCamera", "stream ended" + (paused ? " while away" : ""));',
    '                if (wasCurrent) McBridgeServer.onIosCameraModeChanged(0);\n                if (wasCurrent) Log.i("iDroidCamera", "stream ended" + (paused ? " while away" : ""));',
    "CameraLink.java notify mode 0 on close",
)
replace_exact(
    camera_java,
    '    private void startWhenAllowed(Client client) {\n        if (closed || paused || current != client || requestingPermission) return;',
    '    private void startWhenAllowed(Client client) {\n        if (closed || paused || current != client || requestingPermission || client.virtual) return;',
    "CameraLink.java skip hardware open for virtual client",
)
replace_exact(
    camera_java,
    '    private void captureStill(Client client) {\n        if (current != client || activeClient != client || session == null) return;',
    '    private void captureStill(Client client) {\n        if (current == client && client.virtual) {\n            client.pendingVirtualShots.incrementAndGet();\n            return;\n        }\n        if (current != client || activeClient != client || session == null) return;',
    "CameraLink.java virtual shutter shot",
)
replace_exact(
    camera_java,
    '    void pause() {',
    """    static int activeMode() {
        CameraLink inst = instance;
        if (inst == null || inst.closed) return 0;
        Client c = inst.current;
        if (c == null) return 0;
        return c.front ? 7 : (c.wide ? 6 : 5);
    }

    static void onBridgeVirtualCameraReady() {
        CameraLink inst = instance;
        if (inst == null || inst.closed) return;
        Client c = inst.current;
        if (c == null) return;
        if (!c.virtual && inst.paused && c.sentPreview == null) {
            c.virtual = true;
            inst.sendVirtualHeader(c);
        }
        McBridgeServer.onIosCameraModeChanged(c.front ? 7 : (c.wide ? 6 : 5));
    }

    private void sendVirtualHeader(Client client) {
        sender.post(() -> {
            synchronized (client.writeLock) {
                if (client.virtualHeaderSent || current != client || closed) return;
                try {
                    ByteBuffer dimensions = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
                    dimensions.putInt(640).putInt(480).putInt(640).putInt(480);
                    client.socket.getOutputStream().write(dimensions.array());
                    client.sentPreview = new Size(640, 480);
                    client.sentStill = new Size(640, 480);
                    client.virtualHeaderSent = true;
                    Log.i("iDroidCamera", "Virtual MC camera stream header sent (640x480)");
                } catch (IOException e) {
                    disconnect(client.socket);
                }
            }
        });
    }

    static void pushVirtualFrame(int width, int height, byte[] nv12) {
        CameraLink inst = instance;
        if (inst == null || inst.closed) return;
        Client c = inst.current;
        if (c == null) return;
        if (!c.virtual) {
            if (inst.paused && c.sentPreview == null) {
                c.virtual = true;
                inst.sendVirtualHeader(c);
            } else {
                return;
            }
        }
        if (width != 640 || height != 480 || nv12.length != width * height * 3 / 2) return;
        if (!inst.virtualSending.compareAndSet(false, true)) return;
        inst.sender.post(() -> {
            try {
                synchronized (c.writeLock) {
                    if (inst.current != c || inst.closed) return;
                    if (!c.virtualHeaderSent) {
                        ByteBuffer dimensions = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
                        dimensions.putInt(640).putInt(480).putInt(640).putInt(480);
                        c.socket.getOutputStream().write(dimensions.array());
                        c.sentPreview = new Size(640, 480);
                        c.sentStill = new Size(640, 480);
                        c.virtualHeaderSent = true;
                    }
                    int shots = c.pendingVirtualShots.get();
                    boolean isShot = shots > 0 && c.pendingVirtualShots.compareAndSet(shots, shots - 1);
                    byte[] hdr = new byte[9];
                    hdr[0] = (byte) (isShot ? 1 : 0);
                    ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN).putLong(1, android.os.SystemClock.elapsedRealtimeNanos());
                    OutputStream out = c.socket.getOutputStream();
                    out.write(hdr);
                    out.write(nv12);
                }
            } catch (IOException e) {
                disconnect(c.socket);
            } finally {
                inst.virtualSending.set(false);
            }
        });
    }

    void pause() {""",
    "CameraLink.java virtual frame delivery helpers",
)

# 5e. Patch MotionLink.java to serve synthetic Portrait / Landscape Left MotionSample while Minecraft is connected
motion_java = work / "app/src/dev/idroid/panel/MotionLink.java"
replace_exact(
    motion_java,
    """                synchronized (this) {
                    if (users == 0) continue;
                    byte[] data = sample();
                    if (data != null) client.getOutputStream().write(data);
                }""",
    """                byte[] virtualData = McBridgeServer.virtualMotionSample();
                if (virtualData != null) {
                    client.getOutputStream().write(virtualData);
                    continue;
                }
                synchronized (this) {
                    if (users == 0) continue;
                    byte[] data = sample();
                    if (data != null) client.getOutputStream().write(data);
                }""",
    "MotionLink.java virtual orientation bridge hook",
)

# 6. Disable upstream tiann/iDroid update checks & point repo links to ios-mc (TRADEMARKS.md)
replace_exact(
    work / "app/src/dev/idroid/panel/UpdateSite.java",
    '    static final String REPO = "tiann/iDroid";',
    '    static final String REPO = "system32crowdstrikewin11/ios-mc";',
    "UpdateSite.java REPO",
)
replace_exact(
    work / "app/src/dev/idroid/panel/UpdateCheck.java",
    """    static void onLaunch(Activity a) {
        showOn = new java.lang.ref.WeakReference<>(a);""",
    """    static void onLaunch(Activity a) {
        // Disabled in iOS-MC Companion fork (no background update pings / zero telemetry).
        if (a != null) return;
        showOn = new java.lang.ref.WeakReference<>(a);""",
    "UpdateCheck.java disable auto-check",
)

# 7. Replace BootAnimation, MicLink & launcher icons with iOS-MC implementations
shutil.copy2(comp / "java/BootAnimation.java", work / "app/src/dev/idroid/panel/BootAnimation.java")
shutil.copy2(comp / "java/McBridgeServer.java", work / "app/src/dev/idroid/panel/McBridgeServer.java")
shutil.copy2(comp / "java/MicLink.java", work / "app/src/dev/idroid/panel/MicLink.java")
shutil.copy2(comp / "res/drawable/ic_launcher_foreground.xml", work / "app/res/drawable/ic_launcher_foreground.xml")
shutil.copy2(comp / "res/drawable/ic_launcher_monochrome.xml", work / "app/res/drawable/ic_launcher_monochrome.xml")

# 8. Move Java source tree from dev/idroid/panel -> io/github/iosmc/companion and rewrite package/JNI/manifest/strings
old_src = work / "app/src/dev/idroid/panel"
new_src = work / "app/src" / pkg_path
new_src.parent.mkdir(parents=True, exist_ok=True)
shutil.move(str(old_src), str(new_src))
shutil.rmtree(work / "app/src/dev")

for jf in sorted(new_src.glob("*.java")):
    txt = jf.read_text(encoding="utf-8")
    txt = txt.replace("dev.idroid.panel", pkg)
    jf.write_text(txt, encoding="utf-8")

for cf in [work / "app/jni/display.c", work / "app/jni/video.c"]:
    txt = cf.read_text(encoding="utf-8")
    txt = txt.replace("Java_dev_idroid_panel_", jni_prefix)
    cf.write_text(txt, encoding="utf-8")

manifest = work / "app/AndroidManifest.xml"
replace_exact(
    manifest,
    '    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />',
    '    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />\n    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" />',
    "AndroidManifest FOREGROUND_SERVICE_MICROPHONE",
)
replace_exact(
    manifest,
    '        <service\n            android:name=".BackgroundService"\n            android:exported="false"\n            android:foregroundServiceType="specialUse">',
    '        <service\n            android:name=".BackgroundService"\n            android:exported="false"\n            android:foregroundServiceType="specialUse|microphone">',
    "AndroidManifest BackgroundService microphone FGS type",
)
mtxt = manifest.read_text(encoding="utf-8")
mtxt = mtxt.replace("dev.idroid.panel", pkg)
mtxt = mtxt.replace('android:label="iDroid"', f'android:label="{app_name}"')
manifest.write_text(mtxt, encoding="utf-8")

shortcuts = work / "app/res/xml/shortcuts.xml"
stxt = shortcuts.read_text(encoding="utf-8").replace("dev.idroid.panel", pkg)
shortcuts.write_text(stxt, encoding="utf-8")

# Rebrand user-visible app name in strings.xml files while keeping attribution accurate
for sxml in sorted((work / "app/res").glob("values*/strings.xml")):
    txt = sxml.read_text(encoding="utf-8")
    txt = re.sub(r'\biDroid\b', app_name, txt)
    sxml.write_text(txt, encoding="utf-8")

# Audit: zero leftover dev.idroid.panel in Java/JNI/XML
leaks = []
for p in list(new_src.glob("*.java")) + [work / "app/jni/display.c", work / "app/jni/video.c", manifest, shortcuts]:
    t = p.read_text(encoding="utf-8")
    if "dev.idroid.panel" in t or "Java_dev_idroid_panel_" in t:
        leaks.append(str(p))
if leaks:
    raise SystemExit(f"TRADEMARK PACKAGE LEAK IN: {leaks}")
print("PREPARE_OK: all anchors patched and zero dev.idroid.panel leaks")
PYEOF

if [ "$MODE" = "prepare" ]; then
  echo "Prepared companion workspace at $WORK"
  ls -la "$WORK/app/jni"
  exit 0
fi

# Full APK build mode (GitHub Actions ubuntu-24.04 with Android SDK 37 + NDK 29)
SDK="${ANDROID_HOME:?ANDROID_HOME must be set}"
BT="$SDK/build-tools/$(ls "$SDK/build-tools" | sort -V | tail -1)"
JAR="$SDK/platforms/android-37.0/android.jar"
[ -f "$JAR" ] || JAR="$SDK/platforms/android-37/android.jar"
[ -f "$JAR" ] || { echo "Install Android SDK Platform 37" >&2; exit 1; }
NDK="${ANDROID_NDK:-$SDK/ndk/29.0.14206865}"
CC="$NDK/toolchains/llvm/prebuilt/$(ls "$NDK/toolchains/llvm/prebuilt" | head -1)/bin/aarch64-linux-android29-clang"

CACHE_APK="$ROOT/.cache/upstream-idroid-beta.apk"
mkdir -p "$(dirname "$CACHE_APK")" "$OUT_DIR"
if [ ! -f "$CACHE_APK" ] || [ "$(sha256sum "$CACHE_APK" | awk '{print $1}')" != "$UPSTREAM_APK_SHA256" ]; then
  curl -fsSL -o "$CACHE_APK" "$UPSTREAM_APK_URL"
fi
GOT_SHA="$(sha256sum "$CACHE_APK" | awk '{print $1}')"
if [ "$GOT_SHA" != "$UPSTREAM_APK_SHA256" ]; then
  echo "Upstream APK SHA256 mismatch: expected $UPSTREAM_APK_SHA256 got $GOT_SHA" >&2
  exit 1
fi
echo "Verified upstream APK SHA256: $GOT_SHA"

O="$WORK/build/apk"
UP="$WORK/build/upstream"
rm -rf "$O" "$UP"
mkdir -p "$O/classes" "$O/hidden-classes" "$O/dex" "$O/gen" "$O/lib/arm64-v8a" "$UP"

# Extract verified upstream native binaries & guest assets
unzip -qo "$CACHE_APK" "lib/arm64-v8a/*" "assets/*" -d "$UP"

VERSION_NAME="0.2.0-p2-$(git -C "$ROOT" rev-parse --short HEAD 2>/dev/null || echo dev)"
VERSION_CODE="$(git -C "$ROOT" rev-list --count HEAD 2>/dev/null || echo 1)"

"$BT/aapt2" compile --dir "$WORK/app/res" -o "$O/res.zip"
"$BT/aapt2" link --debug-mode -o "$O/base.apk" -I "$JAR" --manifest "$WORK/app/AndroidManifest.xml" \
  --java "$O/gen" --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" "$O/res.zip"

if [ -d "$WORK/app/hidden-api" ]; then
  javac --release 8 -Xlint:-options -cp "$JAR" -d "$O/hidden-classes" $(find "$WORK/app/hidden-api" -name '*.java')
fi
RUNTIME_JARS="$(ls "$WORK"/app/libs/runtime/*.jar 2>/dev/null || true)"
JAVAC_CP="$JAR:$O/hidden-classes"
for rj in $RUNTIME_JARS; do JAVAC_CP="$JAVAC_CP:$rj"; done
javac --release 8 -Xlint:-options -cp "$JAVAC_CP" -d "$O/classes" $(find "$WORK/app/src" "$O/gen" -name '*.java')

find "$O/classes" -name '*.class' > "$O/dex-args.txt"
for rj in $RUNTIME_JARS; do printf '%s\n' "$rj" >> "$O/dex-args.txt"; done
"$BT/d8" --lib "$JAR" --min-api 26 --output "$O/dex" "@$O/dex-args.txt"
(cd "$O/dex" && zip -q -j ../base.apk classes.dex)

# Copy unmodified upstream native libraries & assets, then overwrite libikernel.so, libidroidpanel.so, and libidroidrelay.so with our patched builds
cp "$UP"/lib/arm64-v8a/*.so "$O/lib/arm64-v8a/"
CMAKE_GEN=()
command -v ninja >/dev/null && CMAKE_GEN=(-G Ninja)
cmake -S "$WORK" -B "$WORK/build/ikernel" "${CMAKE_GEN[@]}" -DCMAKE_BUILD_TYPE=RelWithDebInfo \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-33
cmake --build "$WORK/build/ikernel" -j"$(nproc 2>/dev/null || echo 4)"
STRIP="$NDK/toolchains/llvm/prebuilt/$(ls "$NDK/toolchains/llvm/prebuilt" | head -1)/bin/llvm-strip"
cp "$WORK/build/ikernel/ikernel" "$O/lib/arm64-v8a/libikernel.so"
"$STRIP" --strip-debug "$O/lib/arm64-v8a/libikernel.so"
echo "Built patched libikernel.so: $(sha256sum "$O/lib/arm64-v8a/libikernel.so" | awk '{print $1}')"
"$CC" -O2 -Wall -Wextra -Werror -Wno-unused-parameter -shared -fPIC \
  -o "$O/lib/arm64-v8a/libidroidpanel.so" \
  "$WORK/app/jni/display.c" "$WORK/app/jni/bridge_tap.c" "$WORK/app/jni/video.c" \
  -lEGL -lGLESv3 -landroid -lnativewindow -llog -ldl
"$CC" -O2 -Wall -Wextra -Werror -fPIE -pie \
  -o "$O/lib/arm64-v8a/libidroidrelay.so" \
  "$WORK/tools/display-relay.c"

cp -a "$UP/assets" "$O/assets"
cp "$WORK/LICENSE" "$O/assets/LICENSE"

(cd "$O" && zip -q -r base.apk lib/arm64-v8a assets)

"$BT/zipalign" -f 4 "$O/base.apk" "$O/aligned.apk"
KS="$WORK/build/companion-debug.keystore"
if [ -n "${ANDROID_KEYSTORE_B64:-}" ]; then
  echo "$ANDROID_KEYSTORE_B64" | base64 --decode > "$KS"
else
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias debug \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=iOS-MC Companion Debug" >/dev/null 2>&1
fi
OUT_APK="$OUT_DIR/iosmc-companion.apk"
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android --out "$OUT_APK" "$O/aligned.apk"
(cd "$OUT_DIR" && sha256sum iosmc-companion.apk | tee iosmc-companion.apk.sha256)
ls -lh "$OUT_APK"
