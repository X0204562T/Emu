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

1. The pinned firmware (1.4.2) loads the frame-gen ICD from `usr/lib/libGameScopeVK.so`. **Install engine**
   puts the new engine's bytes at that path (stock binary kept as `libGameScopeVK.so.bh_orig`). The launcher's ICD JSON
   and env stay untouched. The engine is **not bundled**: import your own `libGameScopeV2.so` from GameHub ORI
   (`files/usr/lib/`). It is validated (aarch64 ELF, Vulkan ICD, contains `GSFG 1.1`) before use.
2. The engine mmaps the file named by `GAMESCOPE_CONTROL_PATH` (PROT_READ, MAP_SHARED) and reads it live.
   While a game session is alive and GSFG is enabled, the `:pcengine` process rewrites those 11 bytes once a second
   from your settings. No restart is needed to change multiplier / flow scale.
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
3. In the game's stock settings, turn frame generation on once (so the launcher creates the control file).
4. Start the game. Verify: `logcat -s gamescope` should show `GSFG 1.1 interpolation multiplier set to 6x`.

Root one-liner if the app cannot read your copy (replace `<pkg>`):
`su -c 'mkdir -p /data/data/<pkg>/files/bh_gsfg && cat /sdcard/Download/libGameScopeV2.so > /data/data/<pkg>/files/bh_gsfg/libGameScopeV2.so && chmod 644 /data/data/<pkg>/files/bh_gsfg/libGameScopeV2.so'`

## Rollback

Dialog → **Restore stock**, or untick *Enable*. By hand:
`cp usr/lib/libGameScopeVK.so.bh_orig usr/lib/libGameScopeVK.so`.

## PanVK / custom Mali drivers

* The engine needs `shaderFloat16`, push descriptors, dma-buf / fd external memory and Android hardware-buffer
  support from the **host** driver. Test with the stock driver first, then PanVK.
* Adaptive mode needs GPU timestamp queries; on a driver without them use **Fixed**.
* `.adpkg.zip` (meta.json + `libvulkan_panfrost.so`) is recognised by Components as a GPU driver.

## Status / honesty

* Control-block encoding, settings, `/proc` scanning, live writes and the engine installer are unit-tested off-device
  (54 checks, incl. validation of a real `libGameScopeV2.so`). The Android UI glue is type-checked against stubs only.
* **Not yet run on a device.** Unknowns: whether the 6.3.1 launcher exports `GAMESCOPE_CONTROL_PATH` for its frame-gen path,
  and whether the new engine's X11 present path is compatible with the 6.3.1 X server. Run `gsfg_diag.sh` to check both.
