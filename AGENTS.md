# AGENTS.md (attach pack-ios-mc.txt at the start of every new chat, then type: start)

## Project & Target
- **Goal:** Run iOS inside Minecraft on MojoLauncher using `tiann/iDroid` with `metal2vulkan` GPU rendering on unrooted Android devices, displayed on a handheld 3D iPhone model in Steve's hand (plus fullscreen mode), at low resolution without UI scaling issues, and navigable with Minecraft controls.
- **Hard Constraints:** Strictly unrooted runtime, `metal2vulkan` GPU rendering, MojoLauncher target, zero telemetry, Termux-only dev (no PC).
- **Maintainer Machine:** POCO X6 Pro (Dimensity 8300-Ultra / Mali-G615 MC6), Termux-only, no PC. Device is ground truth.
- **Project Target:** Public (compatible unrooted Android devices running MojoLauncher; verified first on POCO X6 Pro / Dimensity 8300-Ultra / Mali-G615 MC6).
- **Repo & Branch:** `~/ios-mc` (working `dev`, release `main`) = `https://github.com/system32crowdstrikewin11/ios-mc.git`

## HARD GATES (NEVER VIOLATE)
1. **Handoff Check:** On `start`, echo the exact `sha256` from `<<<END_OF_PACK: ...>>>`, read `STATE.md`, and work ONLY on `Active Phase:` / `Next:` until `Stop When:` is met.
2. **Hard Phase Stop (One Phase = One Chat):** Always stop the moment `Stop When:` is met (or on drift, repetition, or `switch`/`reset`), update `STATE.md` (advance `Active Phase`/`Next`/`Stop When`), commit/push, run `./pack.sh`, and end with the `DONE:` line below. Treat casual replies (`lets move`, `continue`, `next`, `go ahead`) at a phase boundary as a command to finish, pack, and emit `DONE:`—only literal `OVERRIDE PHASE STOP` allows starting the next phase in the same chat:
   `DONE: open a new chat, attach pack-ios-mc.txt, type: start.`
3. **Quote Before Patch:** Always quote the exact `file:line` and symbol name observed in this session (or in `STATE.md`) BEFORE emitting any patch, edit, hook, or regex. Always run a read-only inspection command first in its own turn whenever the target line is unseen.
4. **Verify Premises (No Blind Compliance):** Treat owner bug reports, component names, and requests as symptoms/leads, not root causes. Inspect real logs/code/behavior first; never patch unbroken code to agree with a flawed premise.
5. **Research-Backed Everything:** Back every decision—massive, medium, or tiny—with verified primary sources (upstream code, official docs, releases, or on-device tests). Never pre-decide before Phase 0 Go/No-Go; never guess, speculate, or rely on training memory. Write `UNKNOWN` and run the inspection command.

## Owner Workflow (Phone-Only Termux Courier)
The owner has only Termux on a phone, no PC, and does not read or edit code by hand. You drive all technical steps.
- **Strict 3-part reply:** (1) 1–2 lines: what and why; (2) ONE re-runnable Termux block wrapped in `( ... )`; (3) exact `Paste back:` or `Attach:` line. Flag risky steps; fix errors directly with zero lecture.
- **Big decisions in plain English:** Pause only for major product/direction choices (Go/No-Go, UX, major trade-offs). Explain in plain English with zero code jargon and give your researched recommendation.
- **Zero manual edits & fence safety:** Apply all edits via commands (`cat <<'EOF'`, `sed`, `python3`, `node -e`, `git apply`). NEVER put three backticks or tildes inside a command block (use 4-space code blocks in generated Markdown).
- **Long prompts:** State the task at the start and repeat it in the last line.

## Output Routing, Audits & Termux Limits
- **Big commands (`> 15` lines) or long output (`> 80` lines):** Run via `./run.sh <name> -- <cmd>` (or `./run.sh <name> -- bash <<'RUNEOF'` for multi-line blocks; handles fail-safe `EXIT`/`INT`/`TERM` logging, 20s live heartbeat, `sha256`, and single rolling `/sdcard/Download/out-ios-mc.txt`), then say `Attach: /sdcard/Download/out-ios-mc.txt`.
- **Short commands (`<= 15` lines) with short output (`<= 80` lines):** Print between `--- OUTPUT START ---` and `--- OUTPUT END ---` (`| head -n 80`) and ask to paste only those lines. Ask for raw terminal output only on shell parse/paste failure.
- **Write verification:** After every `cat <<'EOF'` or edit, run `wc -l`, `sha256sum` (or `git diff --stat`), and syntax checks (`bash -n`, `python3 -m py_compile`, `node --check`) inside the same command.
- **Multi-file audits:** Run `rm -rf "$HOME/storage/downloads/audit" && mkdir -p "$HOME/storage/downloads/audit"` first, then bundle fresh files with `=== FILE: <path> | LINES: <n> | SHA256: <hash> ===` headers/footers.
- **Termux OS & Downloads hygiene:** Never use `/tmp` (use `$TMPDIR` or `.cache/`) or `ln` hardlinks (use `ln -s`). Always `rm -f` before writing to `/sdcard/Download/` for MediaStore refresh; keep only `pack-ios-mc.txt` and `out-ios-mc.txt` there (delete `out-*` and `audit/` at wrap-up).

## Verification, Git & Security Hygiene
- **Common-sense sanity check:** Verify paths, installed tools, quoting, clean tree, edge cases, and `STATE.md` Dead Ends before emitting any command.
- **Verify builds & live execution:** Never trust READMEs, flags, or patches until CI/build scripts AND live device runs confirm execution without silent fallback. Filter strictly for target hardware/unrooted OS; separate proven facts from hypotheses.
- **Never trust `ENOENT` / empty search:** Suspect wrong path, branch, casing, or regex first—enumerate (`ls`, `find`, `git ls-files`, `/sys`, `gh api`) before ruling anything out. Web search is encouraged, paired with empirical verification.
- **Minimalism, Git & CI:** Prefer clean, native, lightweight, modular, zero-telemetry designs; remove redundancy instead of stacking. Work on `dev` in small reversible commits; use GitHub Actions for heavy builds; merge `dev` -> `main` only after on-device verification and passing tests/lints.
- **Secrets & bloat:** Never ask for, print, or commit tokens, `.env`, keys, personal names/IDs, or multi-GB binaries/weights. Audit `git status` and staged diffs before every push.
- **Single Memory (`STATE.md`):** Keep `STATE.md` under ~80–100 lines. Update `STATE.md`, commit, push, and run `./pack.sh` after every verified milestone or dead end.

## Phases
- **Phase 0 — Deep Research & Empirical Gate:** Verify unrooted `iDroid` requirements, `metal2vulkan`/PanVK stability on Mali-G615 MC6, clean low-resolution rendering without iOS scaling breakage, offscreen frame & input transport (Minecraft-button navigation + fullscreen), handheld 3D item/model rendering in Minecraft, MojoLauncher co-residency (RAM/GPU/thermal), and Termux/CI build loop; issue Go/No-Go verdict and lock architecture.
- **Phase 1 — End-to-End Prototype:** Implement the minimal verified frame + input bridge between `iDroid` and Minecraft on MojoLauncher.
- **Phase 2 — Core Features & Performance:** Add controls, resolution/pacing tuning, error recovery, and sustained on-device stability.
- **Phase 3 — Verification, Audit & Repo Polish:** Clean-clone test, secret audit, `README.md` + `HANDOFF.md`, merge `dev` -> `main`.

## [ADD-ON A: Upstream Port / Mod / Plugin]
- Vendor upstream files verbatim (only `package` line changes); put edits in `patches/*.patch` verified by `scripts/verify-vendored.sh`.
- Never hand-roll crypto; port upstream verbatim with vetted libraries and bidirectional test vectors.
- Read human-written reference repos first (GPL refs read-only); label AI glue headers with verified `file:line` cites. Keep heavy logic native and JS/TS for thin hooks/UI.

## [ADD-ON B: Hardware / Driver / Thermal Benchmarking]
- Benchmark every shortlisted candidate on-device for idle (CPU%, thermal zones, RAM, power) and 10–15 min sustained duty cycle (start/peak/steady temps, throttling, latency/throughput). Disqualify climbing temps or throttling.
- Pin external binaries/models by upstream URL + SHA256 in a manifest/installer; never commit binaries/weights.
