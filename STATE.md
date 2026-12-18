# STATE.md — ios-mc
Active Phase: Phase 0 — Deep Research Gate (HARD STOP: do NOT start Phase 1 in this chat)
Next: Inspect `~/ios-mc/iDroid` architecture, privilege paths, display/panel links, low-res scaling limits, and Mali-G615 GPU/PanVK setup to verify unrooted `metal2vulkan` viability for handheld 3D iPhone + fullscreen Minecraft rendering before choosing any transport or mod stack.
Stop When: All Phase 0 research & on-device checks are complete, a plain-English Go/No-Go recommendation is confirmed by the owner, `Locked Architecture & Invariants` is filled (if Go), and `STATE.md` is committed, pushed, and packed.

## Setup, Targets & Pins
- **Repo:** `~/ios-mc` (branch `dev`, default `main`) = `https://github.com/system32crowdstrikewin11/ios-mc.git`
- **Pack output:** `/sdcard/Download/pack-ios-mc.txt` (generated via `./pack.sh`)
- **Dev machine:** POCO X6 Pro (Dimensity 8300-Ultra / Mali-G615 MC6), Termux-only, no PC.
- **Project target:** Public (unrooted Android devices running MojoLauncher; verified first on POCO X6 Pro / Mali-G615 MC6).
- **Upstream / Reference Pins:** `tiann/iDroid` @ `ab9709aa20dbaf95ee869b212f636d0078855cc0` (local gitignored clone at `~/ios-mc/iDroid`).

## Locked Architecture & Invariants
- (Undecided — filled only after Phase 0 Go verdict; cite exact source/report for every locked choice.)

## File Map (compact)
- `AGENTS.md`: Workflow rules, hard gates, and project constraints.
- `STATE.md`: Single active project memory and phase tracker.
- `pack.sh`: Generates `/sdcard/Download/pack-ios-mc.txt` with integrity sha256.
- `run.sh`: Wraps long commands with heartbeat logging and `/sdcard/Download/out-ios-mc.txt`.
- `.gitignore`: Excludes `iDroid/`, caches, packs, secrets, and large binaries.

## Decision Log & Dead Ends (do not retry failed paths)
| Decision | Why (with evidence) | Dead Ends Ruled Out |
| --- | --- | --- |
| Scope locked (Public, unrooted, `metal2vulkan`, MojoLauncher, handheld 3D iPhone + fullscreen, low-res clean scaling, MC-button nav) | Confirmed by owner at bootstrap | Rooted runtime paths |

## Verified Facts (checked on source/device — do not re-research)
- (Populated in Phase 0 from primary sources and on-device checks.)

## Milestones & Open Items
- [ ] Phase 0: Deep Research Gate & Go/No-Go Verdict
- [ ] Phase 1: End-to-End Prototype
- [ ] Phase 2: Core Features & Performance
- [ ] Phase 3: Verification, Audit & Repo Polish
- **Open items / Untested:** All Phase 0 hardware, `iDroid`, and MojoLauncher checks remain untested.

## Log
- 2026-12-18: Repo bootstrapped (`main` + `dev`); ready for Phase 0 handoff.
