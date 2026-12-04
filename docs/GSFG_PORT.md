# GSFG 1.1 + x6 frame generation (private build notes)

Adds GameHub's **GSFG 1.1** engine (the newer `libGameScopeV2.so`) to BannerHub v6 (6.3.1 / firmware 1.4.2)
with fixed **x2–x6** or **adaptive** frame generation. Pure-Java extension code: no new smali anchors,
no manifest or resource changes, so it cannot break the existing patches.

## What changes

| Piece | File |
|---|---|
| Banner Tools tile **GSFG** (index 7) | `bannertools/BhBannerToolsMenuRowClick.java` |
| Settings / engine install / diagnostics dialog | `framegen/BhFrameGenMenus.java` |
| Settings file (cross-process safe) | `framegen/BhGsfgSettings.java` |
| Engine installer (validate, import, install, restore) | `framegen/BhGsfgEngine.java` |
| Session hooks + live control-file writer | `framegen/BhFrameGenController.java` |
| Control file finder (`/proc/<pid>/environ`, maps fallback) | `framegen/BhGsfgProcScan.java` |
| 11-byte control block codec | `framegen/BhGsfgControlBlock.java` |
| Session start/end hooks (reuses the existing perf-overlay hooks on `PcEnginePluginHostActivity`) | `perf/BhPerfOverlay.java` |
| Workflow: base APK from upstream, only the `Normal` variant | `.github/workflows/release.yml` |

## How it works

1. On-device capture (`gsfg_diag.sh`, map_files hash) showed that the 6.3.1 launcher points `VK_ICD_FILENAMES` at
   `usr/share/vulkan/GameScopeVK_icd.json`, so the game really loads **`usr/lib/libGameScopeV2.so`** (firmware 1.4.2's older
   engine); the legacy `libGameScopeVK.so` is still shipped. **Install engine** puts the new engine's bytes at BOTH paths
   (whichever exist); each stock binary is kept as `<name>.bh_orig`. The launcher's ICD JSON and env stay untouched
   (a `com.winemu` path in the JSON is redirected to the app's files dir by the launcher's VFS layer).
   The engine is **not bundled**: import your own `libGameScopeV2.so` from GameHub ORI (`files/usr/lib/`, 1673504 bytes
   for the build this was analysed on). It is validated (aarch64 ELF, Vulkan ICD, contains `GSFG 1.1`) before use.
2. The engine mmaps the file named by `GAMESCOPE_CONTROL_PATH` (PROT_READ, MAP_SHARED) and reads it live. The launcher's
   own sidebar is a poor controller for it: its slider stops at x4, and in an on-device capture only its FPS-limit change ever
   reached the file (enable / multiplier changes did not). So by default (**authoritative mode**) the BannerHub panel and
   dialog own every field and the `:pcengine` watcher (250 ms tick, cached /proc scan) keeps the 11 bytes equal to them.
   The in-game **"GSFG" chip** (left edge, same sub-window technique as the perf overlay) expands to: on/off, x2-x6 / Auto,
   flow preset (Eco 0.25 / Flow 0.35 / Bal 0.5 / Boost 0.6 / Clear 0.75 / Max 1.0) and FPS limit (Off/20/24/30/40/45/60).
   Optional **follow-sidebar mode** (dialog -> Control) merges instead (see `BhGsfgMerge`): in-game toggle, x2/x3 and FPS
   limit pass through, the in-game maximum (x4) becomes the configured multiplier. Both modes are idempotent.
3. With GSFG disabled the new code does nothing (stock behaviour).

### Control block (reverse-engineered from the engine's AArch64 code, little endian)

| Offset | Type | Meaning |
|---|---|---|
| 0 | u16 | source FPS limit (0 = unlimited) |
| 2 | u8 | interpolation enabled (non-zero) |
| 3 | f32 | flow scale; engine clamps to 0.2–1.0 (NaN/inf → 0.6); motion resolution = scale × 100 % |
| 7 | u8 | reserved (not read) |
| 8 | u8 | multiplier, clamped by the engine to **2..6**; `0` = adaptive |
| 9 | u16 | adaptive target FPS (used only when byte 8 is 0) |

Fixed mode always generates (N-1) frames. Adaptive mode picks the highest multiplier (up to 6) the GPU can sustain;
it measures GPU time with timestamp queries.

## Build (from a phone)

1. Fork `The412Banner/bannerhub-revanced`, branch `gamehub-631-build`.
2. Apply `gsfg-x6.patch` (Termux: `git apply gsfg-x6.patch`) or copy the changed files over, commit, push.
3. GitHub → Actions → **Release** → Run workflow: `version` = e.g. `1.0.2-631-gsfg1`, leave `stable` off.
4. Download artifact `apk-Normal`, install over `banner.hub` (same keystore, data is kept).

## Use

1. Put `libGameScopeV2.so` (GameHub ORI) in `/sdcard/Download/` or in the app's `Android/data/<pkg>/files/`.
2. Banner Tools → **GSFG** → Install engine → tick **Enable GSFG 1.1** → pick Fixed ×6 (or a preset).
3. In the game's stock settings, turn frame generation on once (so the launcher exports `GAMESCOPE_CONTROL_PATH`; confirmed on 6.3.1: `usr/etc/gamescope.control`).
4. Start the game. Use the GSFG chip to switch on/off, multiplier, flow preset and FPS limit live. Verify: `logcat -s gamescope` should show `GSFG 1.1 interpolation multiplier set to 6x`.

Prefer the app-specific folder shown in the dialog (`/sdcard/Android/data/<pkg>/files/`). If you copy into the app's private
folder as root, do NOT leave `bh_gsfg` owned by root (settings could not be saved): `chown -R <app uid>:<app uid>` it.

## Rollback

Dialog → **Restore stock**, or untick *Enable*. By hand, for each of `libGameScopeV2.so` / `libGameScopeVK.so`:
`cat usr/lib/<name>.bh_orig > usr/lib/<name>` (overwrites in place, keeps owner and SELinux label).

## PanVK / custom Mali drivers

* The engine needs `shaderFloat16`, push descriptors, dma-buf / fd external memory and Android hardware-buffer
  support from the **host** driver. Test with the stock driver first, then PanVK.
* Adaptive mode needs GPU timestamp queries; on a driver without them use **Fixed**.
* `.adpkg.zip` (meta.json + `libvulkan_panfrost.so`) is recognised by Components as a GPU driver.

## Built-in root diagnostics

GSFG dialog -> **Root diagnostics** (grant root to BannerHub in Magisk/KernelSU once). The diagnostics script
(`tools/gsfg_diag.sh`) is embedded in the app (`BhGsfgDiagScript`, regenerate with `python3 tools/gen_diag_class.py`
after editing it) and run through `su`:

* **Quick status of the running game** - is the new engine really loaded (content hash of the mapped library), which
  host driver, what the control file says (decoded), present-rate heartbeat of the X server, plain-language hints.
  Leave the game running in the background (Home, do not close) and open the dialog.
* **Full report**, **Start a capture while I play** (5 min, background), **Live findings**, **Stop the capture and pack .tar.gz**
  (output in `/sdcard/Download/gsfg_diag/`, newest 5 captures/archives kept).
* **Auto-capture every game session** (off by default): starts the 5-minute capture at each session start, no manual step.

## The flicker (black frames) - root cause found

The launcher's X server (`winemu-xserver`, host process) logs `build_ahb_entry:1530 pvkAllocateDescriptorSets(...) -> -12`
(VK_ERROR_FRAGMENTED_POOL) whenever it cannot build a descriptor set for an AHardwareBuffer frame produced by the engine.
In a x6 run on PanVK that was ~75 failures per second against ~134 presents per second (2145 in two minutes) - the same
fraction as the black frames measured in a screen recording (54 %). The host process uses the same custom driver
(PanVK's `mali-compiler` thread runs in `:pcengine`), and the old engine at x2 (60 presents/s) produced none. This cannot be
fixed from the extension; mitigations are a lower multiplier or the system driver. Quick status reports the failure count
(`XERR`) for the last 10 s, so each setting can be judged objectively.

## Choosing a multiplier (measured on a Dimensity 8200 / Mali-G610 with PanVK)

The host X server window runs at **120 Hz** (`host window config: ... framerate=120`), so output tops out near 115-120 fps.
At ×6 the game itself is therefore held to roughly 20 fps (observed: base 11-22 fps, output 105-118 fps, GPU 36-80 %,
i.e. the GPU waits on presents rather than being the limit). Pick the multiplier that lands near 120: about ×3 for a
36 fps game, ×6 only for a ~20 fps game, or use the **Adaptive 120** preset and let the engine choose.

## Status / honesty

* Control-block encoding, settings, `/proc` scanning, live writes and the engine installer are unit-tested off-device
  (54 checks, incl. validation of a real `libGameScopeV2.so`). The Android UI glue is type-checked against stubs only.
* Verified on a device: the launcher exports `GAMESCOPE_CONTROL_PATH` and the in-app writer keeps the 11 bytes as set.
  **Still unverified:** that the new engine's X11 present path works with the 6.3.1 X server (run `gsfg_diag.sh`; the
  engine's own log lines show up in logcat tag `gamescope` and/or `Android/data/<pkg>/files/logs`).
