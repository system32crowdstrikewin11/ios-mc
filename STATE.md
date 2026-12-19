# STATE.md — ios-mc
Active Phase: Phase 1 — End-to-End Prototype (HARD STOP: do NOT start Phase 2 in this chat)
Next: Build the minimal verified end-to-end bridge: (1) Fabric 1.21.1 client mod with a handheld 3D iPhone item, fullscreen overlay, dynamic texture, and loopback frame/input client; (2) minimal companion iDroid bridge patchset (DisplayOut frame tap at 320x692@30 handheld / 640x1384@60 fullscreen, hidden-throttle bypass while MC is connected, token-authenticated localhost TCP bridge to panel.sock).
Stop When: Live `metal2vulkan` iOS frames appear on both the handheld 3D iPhone model and fullscreen view inside Minecraft 1.21.1 Fabric on MojoLauncher (unrooted POCO X6 Pro) with working tap/swipe/Home input, all Phase 1 tests pass, `STATE.md` is updated, committed/pushed to `dev`, and packed.

## Setup, Targets & Pins
- **Repo:** `~/ios-mc` (working `dev`, release `main`) = `https://github.com/system32crowdstrikewin11/ios-mc.git`
- **Pack output:** `/sdcard/Download/pack-ios-mc.txt` (generated via `./pack.sh`)
- **Dev machine:** POCO X6 Pro (`2311DRK48I`, Dimensity 8300-Ultra `MT6897`, Mali-G615 MC6 `r44p1`, Android 16 SDK 36, Linux `6.1.193`), unrooted `u0_a306`, Termux-only.
- **Project target:** Public (unrooted Android devices running MojoLauncher; verified first on POCO X6 Pro / Mali-G615 MC6).
- **Upstream / Reference Pins:**
  - `tiann/iDroid` @ `bda2553d28caea4b03ce23fc6e2204ecc66cf91b` (local gitignored clone `~/ios-mc/iDroid`, GPL-3.0-or-later; custom brand/name/icon required per `TRADEMARKS.md`).
  - Minecraft `1.21.1` + Fabric Loader `0.20.1` + Yarn `1.21.1+build.3` + Fabric API `0.116.19+1.21.1` (verified 2026-12-18).

## Locked Architecture & Invariants (Phase 0 Go — 2026-12-18)
1. **Two-Part Unrooted Public Architecture:**
   - **Companion iOS Runtime APK** (custom-branded patchset over `tiann/iDroid` @ `bda2553`, built via GitHub Actions): runs `ikernel` + `gpu-host` (`metal2vulkan`) + `BackgroundService` unrooted; adds opt-in **Minecraft Bridge Mode** exposing a per-session token-authenticated loopback bridge (`127.0.0.1`) that bypasses `kHiddenPresentWaitMs` (500 ms / 2 FPS, `gpu/host/gpu-host.cpp:3650-3654,3925`) while Minecraft is connected, streams GPU-rendered frames directly from `DisplayOut` (`gpu/host/display_out.hpp`) + PCM audio (`audio.sock`), and relays inputs to `panel.sock` (`kernel/hostlink.h`).
   - **Minecraft 1.21.1 Fabric Client Mod** (built in Termux JDK 21 + Gradle 9.9.1 or CI, targets MojoLauncher GL4ES/LTW/Zink): renders live iOS texture onto a 3D handheld iPhone item in Steve's hand and a toggleable fullscreen screen, navigable via direct touch/mouse and pure Minecraft controls (WASD/look cursor, Attack/Jump tap+drag, Sneak/Use Home/Back, Hotbar/Scroll swipe, quick buttons).
2. **Low-Res Scaling Invariant:** Native iOS display fixed at `640x1384@2` (`320 pt` @ `2x`, `--phone-display 640x1384@2` with MobileGestalt cache refresh; `PhoneDisplay.java:12,38-44,99-104`, `kernel/identity.cpp:76-85`, `#1763`/`#1388`). Bridge streams downscaled `320x692` @ 30 FPS in handheld mode and `640x1384` @ up to 60 FPS in fullscreen.
3. **GPU & Co-Residency Invariants:** `metal2vulkan` hardware rendering required (no silent CPU fallback). Evaluate bundled PanVK (`libvulkan_panfrost.so`, `mali-panvk` r11) vs 60 Hz stock Mali `r44p1` in Phase 1/2 to mitigate `#1601` (MT6897 120 Hz `ERROR_DEVICE_LOST`) and `#472` (missing `dualSrcBlend`). Default co-residency budget: `--refresh 60`, `--surface-ram 512`, MC heap ~2 GB (12 GB RAM recommended; 8 GB min w/ memory expansion).
4. **Hard Constraints:** Strictly unrooted, zero telemetry, local loopback only, vendor upstream patches cleanly under `patches/`.

## File Map (compact)
- `AGENTS.md`: Workflow rules, hard gates, and project constraints.
- `STATE.md`: Single active project memory and phase tracker.
- `pack.sh` / `run.sh`: Context packer and fail-safe command runner.
- `.gitignore`: Excludes `iDroid/`, `.cache/`, `out/`, packs, secrets, and large binaries.
- `companion/`: Rebranded `iOS-MC Companion` bridge (`upstream.env`, EGL/GLES `AHardwareBuffer` frame tap `jni/bridge_tap.{h,c}`, `java/McBridgeServer.java`, original `BootAnimation.java` + launcher icons).
- `scripts/build-companion.sh`: Patches pinned `iDroid @ bda2553`, verifies zero trademark/package leaks, builds `iosmc-companion.apk`.
- `mc-mod/`: Fabric 1.21.1 mod (`BridgeProtocol`, `IosPhoneItem`, `IosPhoneItemRenderer` 3D handheld model, `IosFullscreenScreen`, `BridgeClient`, `IosScreenTexture`, JUnit tests).
- `.github/workflows/phase1-build.yml`: CI builds both `iosmc-companion.apk` and `iosmc-fabric-1.21.1-*.jar`.

## Decision Log & Dead Ends (do not retry failed paths)
| Decision | Why (with evidence) | Dead Ends Ruled Out |
| --- | --- | --- |
| Two-part Companion APK + Fabric 1.21.1 Mod | Android blocks exec from MC mod `.jar`/data; stock `dev.idroid.panel` caps backgrounded GPU to 2 FPS (`gpu-host.cpp:3925`) & blocks cross-app `panel.sock` (`SO_PEERCRED`, `hostlink.cpp:63-66`, `--panel-port 0`, `Kernel.java:142-145`) | Single-JAR embedded `ikernel`; unmodified stock `dev.idroid.panel` |
| Native `640x1384@2` (`320pt@2x`) + adaptive bridge downscale | `kernel/identity.cpp:76-85` & `PhoneDisplay.java:12` require `points>=320`, `scale in {2,3}` (MobileGestalt cache bug `#1763` fixed at 2x) | `@1x` scale or `<320pt` native iOS modes |
| Minecraft `1.21.1` Fabric target | Owner confirmed (`1.21.1` + Fabric for modding ecosystem & performance); verified Fabric Loader `0.20.1` / API `0.116.19+1.21.1` | Forge/NeoForge; non-1.21.1 first targets |
| GitHub Actions for Companion APK; Termux/CI for Fabric mod | Termux lacks `go` & `android-37` SDK (`build-apk.sh:10-13`), has JDK 21.0.13 + Gradle 9.9.1 + `gh` authed | Full `iDroid` APK build locally in Termux |

## Verified Facts (checked on source/device — do not re-research)
- **Device & Sandbox (`p0probe`):** POCO X6 Pro (`MT6897`, Linux `6.1.193`, Android 16, `u0_a306`) passed all `iDroid/spikes/p0probe.c` checks (LSE, RCpc, PAC disable, `8..64 GiB` + `0x180000000` VA, `memfd`/futex, PC-filtered `seccomp`). `/dev/mali0` is `0666`, `O_RDWR` OK unrooted.
- **GPU Live Probes (`libgpuhost.so` from installed `dev.idroid.panel` `0.10-180-g3f05391`):** Both system Mali-G615 `r44p1` (Vulkan `1.3.247`, `dualSrcBlend=0`, `logicOp=0`, `shaderInt64=1`) and bundled PanVK (`libvulkan_panfrost.so` via `--driver`) passed full normal floor (`wire 3`, `region 1024 MiB`, `surfaces: in place, cached`).
- **Installed Apps:** `git.artdeell.mjlaunch` (`justicia-20261212-[0a8e704]`, targetSdk 36), `git.artdeell.mjlaunch.debug`, `dev.idroid.panel` (`0.10-180-g3f05391`, targetSdk 37).
- **Storage & Temps Baseline:** 37 GB free on `/storage/emulated` (second ~28 GB iOS root requires freeing ~15 GB or replacing stock `dev.idroid.panel`); idle CPU thermals ~55–60 C, battery `bms` 41.6 C.
- **Tooling:** JDK 21.0.13, Gradle 9.9.1, clang/clang++, cmake, ninja, rustc/cargo, `gh` authed (`repo`, `workflow`), Android SDK build-tools `36.0.0`.

## Milestones & Open Items
- [x] Phase 0: Deep Research Gate & Go/No-Go Verdict (Conditional Go confirmed 2026-12-18)
- [ ] Phase 1: End-to-End Prototype (Fabric 1.21.1 mod + Companion bridge patchset)
- [ ] Phase 2: Core Features, Controls, Audio & 10–15 min Sustained Thermal/PanVK Benchmark
- [ ] Phase 3: Verification, Audit & Repo Polish (`dev` -> `main`)
- **Open items / Untested:** Live PanVK vs 60 Hz stock Mali stability/dualSrcBlend test under full iOS + MC co-residency; companion APK GitHub Actions workflow setup; sustained 10–15 min thermal & RAM profiling.

## Log
- 2026-12-18: Repo bootstrapped (`main` + `dev`).
- 2026-12-18: Phase 0 complete (Conditional Go confirmed by owner). Locked 2-part Companion APK + Minecraft 1.21.1 Fabric architecture, `640x1384@2` native / `320x692@30` handheld bridge, and Mali/PanVK strategy.
- 2026-12-19: Phase 1 implementation written (`companion/` EGL frame tap + `McBridgeServer` + rebranding, `mc-mod/` Fabric 1.21.1 handheld 3D iPhone + fullscreen UI, CI workflow); pushing to `dev` for CI build.
- 2026-12-19: Phase 1 COMPLETE on POCO X6 Pro — Companion APK (`f8bdb24`) + Fabric 1.21.1 mod verified with live `metal2vulkan` frames in handheld 3D iPhone & fullscreen; 1.21.1 menu blur fixed in `6dfc5ef` (CI run `50451654356`).
- 2026-12-19: Phase 2 handoff specs — iPhone 14 hardware visuals & UX: anti-aliased rounded screen & chassis corners, authentic iPhone 14 Purple back (diagonal dual cameras, flash, mic, flat rails, side buttons + `/iosmc color` presets), front iPhone 14 notch, and lifted first-person hand pose so the bottom iOS dock isn't clipped.
