# STATE.md — ios-mc
Active Phase: Phase 2 — Core Features, iPhone 14 Hardware Visuals, Controls, Audio & Performance (HARD STOP: do NOT start Phase 3 in this chat)
Next: Build & verify Phase 2 upgrades on POCO X6 Pro: (1) Fabric 1.21.1 mod — rounded 3D iPhone 14 Purple chassis (diagonal dual cameras, flash, mic, flat rails, side buttons, 6 `/iosmc color` presets), anti-aliased rounded screen + iPhone 14 notch, lifted first-person hand pose, rounded fullscreen frame, Volume/Control Center/Notifications, smooth WASD cursor, and keepalive auto-recovery; (2) Companion APK — keep iOS `AudioLink` alive in background while Minecraft is connected (fixing `MainActivity.onStop` silence) + GPU/thermal tuning; (3) 10-15 min sustained thermal/FPS/RAM benchmark (60 Hz Mali vs PanVK).
Stop When: Phase 2 Fabric mod + Companion APK are verified on unrooted POCO X6 Pro (iPhone 14 visuals, lifted dock-visible pose, controls, background audio, recovery, and 10-15 min sustained thermal/PanVK benchmark logged), all tests pass, `STATE.md` is updated, committed/pushed to `dev`, and packed.

## Setup, Targets & Pins
- **Repo:** `~/ios-mc` (working `dev`, release `main`) = `https://github.com/system32crowdstrikewin11/ios-mc.git`
- **Pack output:** `/sdcard/Download/pack-ios-mc.txt` (generated via `./pack.sh`)
- **Dev machine:** POCO X6 Pro (`2311DRK48I`, Dimensity 8300-Ultra `MT6897`, Mali-G615 MC6 `r44p1`, Android 16 SDK 36, Linux `6.1.193`), unrooted `u0_a306`, Termux-only.
- **Project target:** Public (unrooted Android devices running MojoLauncher; verified first on POCO X6 Pro / Mali-G615 MC6).
- **Upstream / Reference Pins:**
  - `tiann/iDroid` @ `1f530508f9319c1b3fc4b79989d5eb96613895c3` (local gitignored clone `~/ios-mc/iDroid`, GPL-3.0-or-later; custom brand/name/icon required per `TRADEMARKS.md`).
  - Minecraft `1.21.1` + Fabric Loader `0.20.1` + Yarn `1.21.1+build.3` + Fabric API `0.116.19+1.21.1` (verified 2026-12-18).

## Locked Architecture & Invariants (Phase 0 Go — 2026-12-18)
1. **Two-Part Unrooted Public Architecture:**
   - **Companion iOS Runtime APK** (custom-branded patchset over `tiann/iDroid` @ `1f53050`, built via GitHub Actions): runs `ikernel` + `gpu-host` (`metal2vulkan`) + `BackgroundService` unrooted; adds opt-in **Minecraft Bridge Mode** exposing a per-session token-authenticated loopback bridge (`127.0.0.1`) that bypasses `kHiddenPresentWaitMs` (500 ms / 2 FPS, `gpu/host/gpu-host.cpp:3650-3654,3925`) while Minecraft is connected, streams GPU-rendered frames directly from `DisplayOut` (`gpu/host/display_out.hpp`) + background `AudioLink` (`audio.sock`), and relays inputs to `panel.sock` (`kernel/hostlink.h`).
   - **Minecraft 1.21.1 Fabric Client Mod** (targets MojoLauncher GL4ES/LTW/Zink): renders live iOS texture onto a 3D handheld iPhone 14 item in Steve's hand and a toggleable fullscreen screen, navigable via direct touch/mouse and pure Minecraft controls.
2. **Low-Res Scaling Invariant:** Native iOS display fixed at `640x1384@2` (`320 pt` @ `2x`, `--phone-display 640x1384@2` with MobileGestalt cache refresh; `PhoneDisplay.java:12,38-44,99-104`, `kernel/identity.cpp:76-85`, `#1763`/`#1388`). Bridge streams downscaled `320x692` @ 30 FPS in handheld mode and `640x1384` @ up to 60 FPS in fullscreen.
3. **GPU & Co-Residency Invariants:** `metal2vulkan` hardware rendering required (no silent CPU fallback). Evaluate bundled PanVK (`libvulkan_panfrost.so`, `mali-panvk` r11) vs 60 Hz stock Mali `r44p1` in Phase 2 to mitigate `#1601` (MT6897 120 Hz `ERROR_DEVICE_LOST`) and `#472` (missing `dualSrcBlend`). Default co-residency budget: `--refresh 60`, `--surface-ram 512`, MC heap ~2 GB (12 GB RAM recommended; 8 GB min w/ memory expansion).
4. **Hard Constraints:** Strictly unrooted, zero telemetry, local loopback only, vendor upstream patches cleanly under `patches/`.

## File Map (compact)
- `AGENTS.md`: Workflow rules, hard gates, and project constraints.
- `STATE.md`: Single active project memory and phase tracker.
- `pack.sh` / `run.sh`: Context packer and fail-safe command runner.
- `.gitignore`: Excludes `iDroid/`, `.cache/`, `out/`, packs, secrets, and large binaries.
- `companion/`: Rebranded `iOS-MC Companion` bridge (`upstream.env`, EGL/GLES `AHardwareBuffer` frame tap `jni/bridge_tap.{h,c}`, `java/McBridgeServer.java`, original `BootAnimation.java` + launcher icons).
- `scripts/build-companion.sh`: Patches pinned `iDroid @ 1f53050`, verifies zero trademark/package leaks, builds `iosmc-companion.apk`.
- `mc-mod/`: Fabric 1.21.1 mod (`BridgeProtocol`, `IosPhoneColor`, `IosPhoneItem`, `IosPhoneItemRenderer` 3D iPhone 14 model, `IosFullscreenScreen`, `BridgeClient`, `IosScreenTexture`, JUnit tests).
- `.github/workflows/phase1-build.yml`: CI builds both `iosmc-companion.apk` and `iosmc-fabric-1.21.1-*.jar`.

## Decision Log & Dead Ends (do not retry failed paths)
| Decision | Why (with evidence) | Dead Ends Ruled Out |
| --- | --- | --- |
| Two-part Companion APK + Fabric 1.21.1 Mod | Android blocks exec from MC mod `.jar`/data; stock `dev.idroid.panel` caps backgrounded GPU to 2 FPS (`gpu-host.cpp:3925`) & blocks cross-app `panel.sock` (`SO_PEERCRED`, `hostlink.cpp:63-66`, `--panel-port 0`, `Kernel.java:142-145`) | Single-JAR embedded `ikernel`; unmodified stock `dev.idroid.panel` |
| Native `640x1384@2` (`320pt@2x`) + adaptive bridge downscale | `kernel/identity.cpp:76-85` & `PhoneDisplay.java:12` require `points>=320`, `scale in {2,3}` (MobileGestalt cache bug `#1763` fixed at 2x) | `@1x` scale or `<320pt` native iOS modes |
| Minecraft `1.21.1` Fabric target | Owner confirmed (`1.21.1` + Fabric for modding ecosystem & performance); verified Fabric Loader `0.20.1` / API `0.116.19+1.21.1` | Forge/NeoForge; non-1.21.1 first targets |
| Companion-side background `AudioLink` for MC audio | `MainActivity.onStop:1377` stops `AudioLink` when backgrounded; running `AudioLink` in `McBridgeServer` while MC is connected plays low-latency PCM natively via Android `AudioTrack` with zero TCP overhead | Streaming raw PCM over TCP into MC OpenAL |

## Verified Facts (checked on source/device — do not re-research)
- **Device & Sandbox (`p0probe`):** POCO X6 Pro (`MT6897`, Linux `6.1.193`, Android 16, `u0_a306`) passed all `iDroid/spikes/p0probe.c` checks. `/dev/mali0` is `0666`, `O_RDWR` OK unrooted.
- **GPU Live Probes (`libgpuhost.so`):** Both system Mali-G615 `r44p1` (Vulkan `1.3.247`, `dualSrcBlend=0`, `logicOp=0`, `shaderInt64=1`) and bundled PanVK (`libvulkan_panfrost.so`) passed full normal floor.
- **Installed Apps:** `git.artdeell.mjlaunch`, `git.artdeell.mjlaunch.debug`, `dev.idroid.panel`, `io.github.iosmc.companion`.
- **Thermals Baseline (idle):** `bms` 31.0-41.6 C, `soc-top` ~50-51 C, `cpu-big` ~63-64 C.
- **Tooling:** JDK 21.0.13, Gradle 9.9.1, clang/clang++, cmake, ninja, rustc/cargo, `gh` authed (`repo`, `workflow`), Android SDK build-tools `36.0.0`.

## Milestones & Open Items
- [x] Phase 0: Deep Research Gate & Go/No-Go Verdict (Conditional Go confirmed 2026-12-18)
- [x] Phase 1: End-to-End Prototype (verified live `metal2vulkan` frames + input on POCO X6 Pro 2026-12-19)
- [ ] Phase 2: Core Features, iPhone 14 Visuals, Controls, Background Audio & 10-15 min Sustained Thermal/PanVK Benchmark
- [ ] Phase 3: Verification, Audit & Repo Polish (`dev` -> `main`)
- **Open items / Untested:** Phase 2 iPhone 14 mod visuals & controls on-device verification; Companion background `AudioLink` patch; sustained 10-15 min thermal/RAM/PanVK vs Mali profiling.

## Log
- 2026-12-18: Repo bootstrapped (`main` + `dev`); Phase 0 Conditional Go locked.
- 2026-12-19: Phase 1 COMPLETE on POCO X6 Pro — Companion APK (`f8bdb24`) + Fabric 1.21.1 mod (`6dfc5ef`, CI run `50451654356`) verified with live `metal2vulkan` frames in handheld 3D iPhone & fullscreen.
- 2026-12-19: Phase 2 started — implementing iPhone 14 hardware visuals, rounded screen + notch, lifted hand pose, color presets, expanded controls, and keepalive recovery.
- 2026-12-19: Rebased Companion onto iDroid 1f53050 (Float32 audio, GPU/PanVK fixes), added --surface-ram 512 co-residency cap, foreground tap pause, 1-tap Low-Res preset restart, and 1st/3rd-person iPhone pose polish.
- 2026-12-19: Fixed @2 Low-Res preset persistence (.commit() + Settings UI refresh), enabled CameraLink low-memory still path during Bridge Mode to curb lmkd LOW_MEMORY kills, and raised 1st-person iPhone dock clearance.
- 2026-12-19: Replaced rear circle emblem with anti-aliased bitten Apple logo texture and added mod-side Landscape Left rotation (3D handheld + fullscreen + touch remapping + R keybind).
- 2026-12-19: Upgraded upstream base to stable iDroid v0.11.0 (4dd8a9ad), added Virtual Minecraft Back/Front Camera (WorldRenderEvents.END -> FBO -> 640x480 NV12 -> CameraLink), MotionLink synthetic orientation for true iOS landscape auto-rotate, and Google Maven Central mirror + writable Gradle CI cache.
- 2026-12-19: Completed Phase 2 feature set: foreground OpenAL audio bridge (audio.sock -> PCM16 -> Minecraft OpenAL), offscreen close-up selfie Mixin (1.55-block arm's-length framing, zero F5 flip), non-clipping first-person player hand, and Virtual Gamepad Play Mode (IDGD/IDGP).
- 2026-12-20: Moved client mixins to src/client/resources/iosmc.client.mixins.json with CI bytecode remap check, switched Companion preset to 390pt @ 2x to fix Discord/Minecraft letterboxing, added rootless com.apple.IconsCache browser & wiper in Companion Settings, and upgraded CI actions to Node 24 majors.
- 2026-12-20: Fixed OpenAL early-init lockout + BridgeAudioStream frame carry alignment, matched fullscreen/handheld stream aspect dynamically to native iOS resolution (780x1732), hid handheld phone during selfie pass, and added BipedEntityModelMixin outstretched selfie arm pose.
- 2026-12-20: Locked bridged iOS display in Device.java to exact stock iPhone 14 390x844pt (780x1688@2) to eliminate 20:9 app black bars, and pulled selfie camera to 0.92f with 1:1 pitch tracking so the arm stays anchored at all angles.
