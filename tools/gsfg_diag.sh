#!/system/bin/sh
# gsfg_diag.sh v2 - deep READ-ONLY diagnostics for GameHub ORI / BannerHub + GSFG 1.1 + Mali / PanVK.
# Run as ROOT. MT Manager: long-press the file -> Execute -> Run as root (terminal).
#
#   sh gsfg_diag.sh                 DEFAULT: static report (~30 s) and then a 10-minute background capture that
#                                   packs itself into /sdcard/Download/gsfg_diag/gsfg_diag_*.tar.gz  (just run it once)
#   sh gsfg_diag.sh static          only the static report (no background capture)
#   sh gsfg_diag.sh quick           2-second status of the RUNNING game: engine loaded?, driver, control bytes, present rate
#   sh gsfg_diag.sh watch [sec]     only the background capture (default 600 s)
#   sh gsfg_diag.sh stop            stop the capture early (it still packs)
#   sh gsfg_diag.sh pack            tar.gz what exists right now
#
# Writes ONLY to /sdcard/Download/gsfg_diag/ . Nothing on the system is modified.
VER="gsfg_diag 2.2"
PATH="$PATH:/system/bin:/system/xbin:/vendor/bin:/data/adb/magisk:/data/adb/ksu/bin:/sbin"
export PATH
OUT="${OUT:-/sdcard/Download/gsfg_diag}"
PROC="${PROC:-/proc}"
DATA="${DATA:-/data/data}"
SYSFS="${SYSFS:-/sys}"
ADATA="${ADATA:-/sdcard/Android/data}"
EXPECT_SHA="79c16959aaf59f55e6f6c2e896cbfe528f05a812c86d7f1d4f6d07c824eb6069"
EXPECT_SIZE="1673504"
REQ_EXT="VK_EXT_external_memory_dma_buf VK_KHR_external_memory_fd VK_KHR_external_semaphore_fd VK_KHR_external_fence_fd VK_KHR_push_descriptor VK_KHR_shader_float16_int8 VK_EXT_queue_family_foreign VK_KHR_dedicated_allocation VK_KHR_map_memory2 VK_EXT_extended_dynamic_state VK_KHR_shader_float_controls VK_ANDROID_external_memory_android_hardware_buffer VK_KHR_swapchain"
NEED_LIBS="libX11-xcb.so libX11.so libxcb.so libxcb-dri3.so libxcb-present.so"
case "$0" in /*) SELF="$0" ;; *) SELF="$(pwd)/$0" ;; esac

now()  { date '+%H:%M:%S'; }
have() { command -v "$1" >/dev/null 2>&1; }
sec()  { printf '\n==== %s ====\n' "$*"; }
cap()  { printf '$ %s\n' "$*"; if have timeout; then timeout 8 "$@" 2>&1; else "$@" 2>&1; fi; }
hx()   { if have xxd; then xxd -l "${2:-64}" "$1"; elif have hexdump; then hexdump -C -n "${2:-64}" "$1"; else od -A x -t x1z -v -N "${2:-64}" "$1"; fi; }
dec11(){ od -A n -t u1 -v -N 11 "$1" 2>/dev/null | tr -s ' ' | sed 's/^ //'; }
sha()  { sha256sum "$1" 2>/dev/null | cut -d' ' -f1; }
strs() { tr -c '[:print:]' '\n' < "$1" 2>/dev/null | grep -E '.{5,}'; }
say()  { printf '%s\n' "$*"; printf '%s\n' "$*" >> "$OUT/console.log" 2>/dev/null; }
find_()  { printf '%s\n' "* $*" >> "$SUM"; }

target_uids() {
  for d in "$DATA"/*; do
    [ -d "$d/files/usr" ] || continue
    ls "$d"/files/usr/lib/libGameScope* >/dev/null 2>&1 || continue
    stat -c %u "$d" 2>/dev/null
  done | sort -u | tr '\n' ' '
}

# ───────────────────────────── static report ─────────────────────────────
vk_report() {
  J="$OUT/vkjson.json"
  rm -f "$J"
  if have cmd; then cmd gpu vkjson > "$J" 2>/dev/null; fi
  if [ ! -s "$J" ] && have dumpsys; then dumpsys gpu --vkjson > "$J" 2>/dev/null; fi
  if [ ! -s "$J" ]; then echo "(no vkjson available on this ROM: cmd gpu vkjson / dumpsys gpu --vkjson empty)"; find_ "vkjson: NOT available"; return; fi
  echo "vkjson saved: $J ($(wc -c < "$J") bytes)"
  for k in deviceName apiVersion driverVersion vendorID deviceID; do
    echo "$k: $(grep -o "\"$k\":[^,}]*" "$J" | head -1)"
  done
  DN=$(grep -o '"deviceName":"[^"]*"' "$J" | head -1); find_ "Vulkan device (stock driver): ${DN:-unknown}"
  F16=$(grep -o '"shaderFloat16":[0-9]*' "$J" | head -1)
  echo "shaderFloat16: ${F16:-(key not found)}"
  find_ "GSFG needs shaderFloat16 -> stock driver: ${F16:-key not found}"
  TS=$(grep -o '"timestampValidBits":[0-9]*' "$J" | sort -u | tr '\n' ' ')
  echo "timestampValidBits: ${TS:-(not found)}"
  find_ "timestampValidBits (adaptive mode needs >0): ${TS:-not found}"
  echo "--- extensions GSFG 1.1 asks the HOST driver for (stock Mali HAL shown; PanVK must be checked separately) ---"
  MISS=""
  for e in $REQ_EXT; do
    if grep -q "\"extensionName\":\"$e\"" "$J"; then echo "  OK       $e"; else echo "  MISSING  $e"; MISS="$MISS $e"; fi
  done
  find_ "extensions missing on STOCK driver:${MISS:- none}"
}

gpu_report() {
  cap ls -lZ /dev/mali0 /dev/mali /dev/kbase /dev/dri
  echo "--- kernel modules that look like a Mali / GPU driver ---"
  for m in $(ls "$SYSFS/module" 2>/dev/null | grep -i -E 'mali|kbase|gpu|ged|gpufreq'); do
    echo "$m  version=$(cat "$SYSFS/module/$m/version" 2>/dev/null)"
    case "$m" in *kbase*) find_ "kernel Mali driver: $m version=$(cat "$SYSFS/module/$m/version" 2>/dev/null)" ;; esac
  done
  for d in "$SYSFS"/class/misc/mali* "$SYSFS"/devices/platform/*mali* "$SYSFS"/devices/platform/soc/*mali*; do
    [ -d "$d" ] || continue
    echo "--- $d"
    for f in gpuinfo gpu_id core_mask power_policy dvfs_period js_scheduling_period; do
      [ -r "$d/$f" ] && echo "$f: $(cat "$d/$f" 2>/dev/null | head -c 200)"
    done
    [ -r "$d/device/gpuinfo" ] && echo "device/gpuinfo: $(cat "$d/device/gpuinfo" | head -c 200)"
    [ -r "$d/gpuinfo" ] && find_ "GPU: $(cat "$d/gpuinfo" | head -c 120)"
    [ -r "$d/device/gpuinfo" ] && find_ "GPU: $(cat "$d/device/gpuinfo" | head -c 120)"
  done
  KB=$(dmesg 2>/dev/null | grep -i -E 'mali|kbase' | tail -n 12)
  echo "--- dmesg (mali/kbase, last 12) ---"; echo "${KB:-(dmesg empty/restricted)}"
  find_ "kbase/dmesg: $(echo "$KB" | head -1 | cut -c1-160)"
  echo "--- GPU clocks / load (MediaTek GED, devfreq) ---"
  for f in "$SYSFS/kernel/ged/hal/gpu_utilization" "$SYSFS/kernel/ged/hal/current_freqency" "$PROC/gpufreqv2/gpufreq_status"; do
    [ -r "$f" ] && { echo "-- $f"; if have timeout; then timeout 2 head -n 14 "$f"; else head -n 14 "$f"; fi; }
  done
  for f in "$SYSFS"/class/devfreq/*; do
    [ -d "$f" ] || continue
    echo "devfreq $(basename "$f"): cur=$(cat "$f/cur_freq" 2>/dev/null) min=$(cat "$f/min_freq" 2>/dev/null) max=$(cat "$f/max_freq" 2>/dev/null) gov=$(cat "$f/governor" 2>/dev/null)"
  done
  echo "--- SurfaceFlinger GLES line ---"
  have dumpsys && dumpsys SurfaceFlinger 2>/dev/null | grep -i -E 'GLES:|GL_RENDERER|vulkan' | head -3
  echo "--- display refresh ---"
  have dumpsys && dumpsys display 2>/dev/null | grep -i -E 'mActiveSfDisplayMode|refreshRate|activeMode' | head -4
}

thermal_report() {
  for z in "$SYSFS"/class/thermal/thermal_zone*; do
    [ -r "$z/type" ] || continue
    t=$(cat "$z/temp" 2>/dev/null)
    printf '%s %s\n' "$(cat "$z/type" 2>/dev/null)" "${t:-?}"
  done | head -n 40
}

lib_report() { # $1 = lib file
  L="$1"
  [ -f "$L" ] || return
  S=$(sha "$L"); Z=$(wc -c < "$L" | tr -d ' ')
  M=""; [ "$S" = "$EXPECT_SHA" ] && M="  <== SAME as the GSFG 1.1 engine you uploaded"
  echo "$(basename "$L"): $Z bytes sha=$S$M"
  echo "   ELF: $(hx "$L" 20 | head -2 | tr '\n' ' ' | cut -c1-110)"
  echo "   env vars read: $(strs "$L" | grep -E '^(GAMESCOPE|RESHADE|PERF|RDC)_[A-Z_]+$' | sort -u | tr '\n' ' ')"
  echo "   GSFG strings : $(strs "$L" | grep -c -i 'gsfg')"
  strs "$L" | grep -i -E 'gsfg|maximum [0-9]x|multiplier|control file|FPS limit|adaptive' | sort -u | head -12 | sed 's/^/     /'
  find_ "$(basename "$L") in $PKG: $Z bytes, sha $(echo "$S" | cut -c1-12)${M:+ (= uploaded GSFG engine)}"
}

pkg_report() { # $1 = package dir
  D="$1"; PKG=$(basename "$D")
  sec "APP $PKG  (owner uid $(stat -c %u "$D" 2>/dev/null))"
  have dumpsys && dumpsys package "$PKG" 2>/dev/null | grep -E 'versionName|versionCode|lastUpdateTime' | head -4
  ls -la "$D/files" 2>/dev/null | head -30
  U="$D/files/usr"; LIB="$U/lib"
  sec "$PKG: GameScope libs in imagefs"
  ls -l "$LIB"/libGameScope* 2>/dev/null
  for L in "$LIB"/libGameScope*; do lib_report "$L"; done
  sec "$PKG: libs the new engine links against"
  for l in $NEED_LIBS; do
    if [ -e "$LIB/$l" ]; then echo "  present  $l"; else echo "  MISSING  $l"; find_ "$PKG: imagefs lacks $l"; fi
  done
  sec "$PKG: GSFG app state (settings the BannerHub dialog saved + last control write)"
  ls -l "$D/files/bh_gsfg" 2>/dev/null
  if [ -f "$D/files/bh_gsfg/gsfg.properties" ]; then
    grep -v '^#' "$D/files/bh_gsfg/gsfg.properties" | tr '\n' ' '; echo
    find_ "$PKG GSFG settings: $(grep -v '^#' "$D/files/bh_gsfg/gsfg.properties" | tr '\n' ' ')"
  else
    echo "(no gsfg.properties yet)"
  fi
  [ -f "$D/files/bh_gsfg/status.txt" ] && { echo "--- status.txt (last control-file write by the app)"; cat "$D/files/bh_gsfg/status.txt"; }
  [ -f "$D/files/usr/etc/gamescope.control" ] && { echo "--- gamescope.control NOW: $(dec11 "$D/files/usr/etc/gamescope.control")"; find_ "$PKG gamescope.control NOW (dec): $(dec11 "$D/files/usr/etc/gamescope.control")   [0-1 srcLimit | 2 enable | 3-6 float | 7 | 8 multiplier | 9-10 target]"; }
  sec "$PKG: Vulkan ICD json files"
  find "$U" -maxdepth 8 -type f -iname '*.json' 2>/dev/null | grep -i -E 'gamescope|icd|vulkan' | head -12 | while read -r j; do
    echo "--- $j  ($(stat -c '%y %s bytes' "$j" 2>/dev/null))"
    head -c 700 "$j"; echo
    find_ "$PKG ICD $(basename "$j"): $(grep -o '"library_path"[^,}]*' "$j" | head -1)"
  done
  sec "$PKG: firmware / imagefs / plugin hints"
  find "$D/files" -maxdepth 3 -type f \( -iname '*version*' -o -iname '*imagefs*' -o -iname '*firmware*' \) -size -4k 2>/dev/null | head -10 | while read -r f; do
    echo "--- $f: $(head -c 160 "$f" | tr '\n' ' ')"
  done
  grep -h -i -E 'imagefs|firmware|plugin' "$D"/shared_prefs/*.xml 2>/dev/null | cut -c1-200 | head -20
  find "$D" -maxdepth 4 -type f \( -iname '*plugin*.apk' -o -iname '*pcengine*.apk' -o -iname '*.dex' \) -size +20k 2>/dev/null | head -8 | while read -r f; do
    echo "plugin-ish: $f $(wc -c < "$f") bytes sha=$(sha "$f" | cut -c1-16)"
  done
  sec "$PKG: installed components with meta.json (GPU drivers e.g. PanVK/Turnip)"
  find "$D/files" -maxdepth 9 -type f -name meta.json 2>/dev/null | head -20 | while read -r m; do
    echo "--- $m"; grep -E '"(name|libraryName|driverVersion|vendor|description|packageVersion)"' "$m" | head -6
    if grep -q -i -E 'panfrost|panvk' "$m"; then find_ "$PKG has a PanVK/panfrost driver component: $m"; fi
  done
  find "$D/files" -maxdepth 9 -type f -name 'libvulkan_*.so' 2>/dev/null | head -10 | while read -r f; do echo "driver lib: $f $(wc -c < "$f") bytes"; done
  sec "$PKG: launcher/guest logs (the engine may log here instead of logcat)"
  ls -lt "$ADATA/$PKG/files/logs" 2>/dev/null | head -6
  sec "$PKG: where the stock UI keeps frame-gen settings"
  grep -r -i -l -E 'framegen|frame_gen|frameGeneration|interpolat|gsfg|lsfg|frame_boost' "$D/shared_prefs" "$D/databases" "$D/files" --include='*.xml' --include='*.json' --include='*.db' --include='*.txt' 2>/dev/null | head -8 | while read -r f; do
    echo "--- $f"; grep -i -E 'framegen|frame_gen|frameGeneration|interpolat|gsfg|lsfg' "$f" 2>/dev/null | cut -c1-220 | head -8
  done
}

static_report() {
  echo "$VER  $(date)"
  sec "ROOT / ENV"
  cap id
  have getenforce && cap getenforce
  have magisk && cap magisk -v
  sec "DEVICE"
  for p in ro.product.manufacturer ro.product.model ro.product.device ro.board.platform ro.soc.manufacturer ro.soc.model ro.hardware ro.hardware.vulkan ro.hardware.egl ro.build.version.release ro.build.version.sdk ro.build.display.id; do
    echo "$p=$(getprop $p 2>/dev/null)"
  done
  cap uname -a
  find_ "device: $(getprop ro.product.model) / $(getprop ro.board.platform) / vulkan HAL=$(getprop ro.hardware.vulkan) / android $(getprop ro.build.version.release)"
  sec "GPU / KERNEL DRIVER (matters for PanVK: it talks to the mali_kbase driver directly)"
  gpu_report
  sec "VULKAN FEATURES OF THE STOCK DRIVER"
  vk_report
  sec "THERMAL ZONES (type temp)"
  thermal_report
  sec "GAMEHUB-ENGINE APPS FOUND UNDER $DATA (those having files/usr)"
  FOUND=0
  for d in "$DATA"/*; do
    [ -d "$d/files/usr" ] || continue
    ls "$d"/files/usr/lib/libGameScope* >/dev/null 2>&1 || continue
    FOUND=1
    pkg_report "$d"
  done
  [ "$FOUND" = 1 ] || { echo "none found under $DATA - is this really root?"; find_ "no GameHub-engine app found under $DATA (not root?)"; }
  sec "PanVK / custom driver packages lying around"
  find /sdcard/Download /sdcard "$DATA" -maxdepth 4 -type f \( -iname '*panvk*' -o -iname '*.adpkg.zip' -o -iname 'libvulkan_panfrost.so' \) 2>/dev/null | head -12 | while read -r f; do
    echo "--- $f ($(stat -c %s "$f" 2>/dev/null) bytes)"
    case "$f" in
      *.so) strs "$f" | grep -i -E 'mesa [0-9]|panvk|kbase' | sort -u | head -5 | sed 's/^/     /' ;;
      *.zip) have unzip && unzip -l "$f" 2>/dev/null | head -8 | sed 's/^/     /' ;;
    esac
    find_ "custom-driver file: $f"
  done
  sec "PROCESS MODEL (SELinux domains: same domain => same-uid /proc reads work for the in-app watcher)"
  if have ps; then ps -A -Z 2>/dev/null | grep -i -E 'banner|xiaoji|gamehub|wine|box64|fex|pcengine|winemu' | head -20; fi
  sec "RUNNING RIGHT NOW (if a game is open)"
  UIDS=$(target_uids)
  W="$OUT/static_live"; mkdir -p "$W"; rm -f "$W"/*.info "$W"/*.sig
  capture_procs "$W"
  for f in "$W"/*.info; do [ -f "$f" ] && { echo "### $f"; cat "$f"; }; done
  [ -f "$W/control_changes.txt" ] && { echo "### control file"; cat "$W/control_changes.txt"; }
}

# ───────────────────────────── live capture ─────────────────────────────
game_pids() {
  stat -c '%u %n' "$PROC"/[0-9]* 2>/dev/null | while read -r u p; do
    case " $UIDS " in *" $u "*) echo "${p##*/}" ;; esac
  done
}

small_shared_map() { # $1 pid -> prints first small shared file mapping (control-file heuristic)
  grep -E '^[0-9a-f]+-[0-9a-f]+ r[-w]-s' "$PROC/$1/maps" 2>/dev/null \
    | grep -v -E ' /dev/| /system/| /vendor/| /apex/| /proc/| /sys/|\(deleted\)' \
    | sed -E 's/^[^ ]+ +[^ ]+ +[^ ]+ +[^ ]+ +[^ ]+ +//' | while read -r f; do
      if [ -f "$f" ]; then
        s=$(stat -c %s "$f" 2>/dev/null)
        if [ "${s:-999}" -le 64 ]; then echo "$f"; break; fi
      fi
    done
}

capture_procs() { # $1 = dir to write into
  W="$1"
  for pid in $(game_pids); do
    tr '\0' '\n' < "$PROC/$pid/environ" 2>/dev/null | grep -q -E '^(GAMESCOPE_|VK_ICD_FILENAMES=.*GameScope)' || continue
    P="$W/p$pid"
    if [ ! -f "$P.info" ]; then
      {
        echo "pid=$pid first-seen=$(now)"
        echo "cmdline: $(tr '\0' ' ' < "$PROC/$pid/cmdline" 2>/dev/null)"
        echo "selinux: $(cat "$PROC/$pid/attr/current" 2>/dev/null)"
        echo "--- environ (filtered)"
        tr '\0' '\n' < "$PROC/$pid/environ" 2>/dev/null | grep -E '^(GAMESCOPE|RESHADE|PERF|RDC|VK_|VULKAN|MESA|PAN|LD_|WINE|BOX64|FEX|DXVK|VKD3D|ADRENO|MALI|TU_|XDG|DISPLAY)' | cut -c1-300
        echo "--- ICD json(s) this process was told to use (VK_ICD_FILENAMES), content NOW"
        tr '\0' '\n' < "$PROC/$pid/environ" 2>/dev/null | sed -n 's/^VK_ICD_FILENAMES=//p' | head -1 | tr ':' '\n' | while read -r j; do
          [ -n "$j" ] || continue
          echo "$j  ($(stat -c '%y %s bytes' "$j" 2>/dev/null))"; head -c 500 "$j" 2>/dev/null; echo
        done
        echo "--- mapped GameScope / Vulkan / driver libs"
        grep -E 'libGameScope|libvulkan|vulkan\.|panfrost|libGLES_mali|libOpenCL|adrenotools|libhook|libvk|libxserver|libwinemu' "$PROC/$pid/maps" 2>/dev/null | sed -E 's/^[^ ]+ +[^ ]+ +[^ ]+ +[^ ]+ +[^ ]+ +//' | sort -u | head -40
        echo "--- CONTENT hash of the mapped GameScope lib (via map_files: shows what REALLY got loaded, even through path redirects)"
        grep -E 'libGameScope' "$PROC/$pid/maps" 2>/dev/null | head -3 | while read -r range perms off dev ino path; do
          h=$(sha256sum "$PROC/$pid/map_files/$range" 2>/dev/null | cut -d' ' -f1)
          if [ -z "$h" ]; then echo "$path  sha=unreadable"
          elif [ "$h" = "$EXPECT_SHA" ]; then echo "$path  sha=$h  <== GSFG 1.1 ENGINE IS LOADED"
          else echo "$path  sha=$h  (NOT the GSFG 1.1 engine you uploaded)"; fi
        done | sort -u
        echo "--- small shared file mappings"
        grep -E '^[0-9a-f]+-[0-9a-f]+ r[-w]-s' "$PROC/$pid/maps" 2>/dev/null | grep -v -E ' /dev/| /system/| /vendor/| /apex/| /proc/| /sys/' | head -10
        echo "--- fds of interest"
        ls -l "$PROC/$pid/fd" 2>/dev/null | grep -i -E 'gamescope|control|memfd|ashmem|panfrost|vulkan|mali|kbase|\.json' | head -20
      } > "$P.info" 2>&1
      MAPPED=$(grep -E 'sha=' "$P.info" | sed -E 's#^.*/##' | sort -u | tr '\n' ' ')
      DRV=$(grep -E 'GAMESCOPE_DRIVER_PATH=' "$P.info" | head -1)
      find_ "LIVE pid $pid: engine lib(s) mapped: ${MAPPED:-none}; ${DRV:-no GAMESCOPE_DRIVER_PATH (stock HAL driver)}"
    fi
    CTL=$(tr '\0' '\n' < "$PROC/$pid/environ" 2>/dev/null | sed -n 's/^GAMESCOPE_CONTROL_PATH=//p' | head -1)
    HOW=env
    if [ -z "$CTL" ]; then CTL=$(small_shared_map "$pid"); HOW=maps; fi
    if [ -n "$CTL" ] && [ -f "$CTL" ]; then
      SIG=$(cksum < "$CTL" 2>/dev/null)
      if [ "$SIG" != "$(cat "$P.sig" 2>/dev/null)" ]; then
        echo "$SIG" > "$P.sig"
        K=$(ls "$W"/ctl_* 2>/dev/null | wc -l)
        [ "$K" -lt 400 ] || continue
        cp "$CTL" "$W/ctl_$(date +%H%M%S)_p$pid.bin" 2>/dev/null
        {
          echo "## $(now) pid=$pid via=$HOW path=$CTL"
          stat -c '%A %U:%G size=%s mtime=%y' "$CTL" 2>/dev/null
          ls -lZ "$CTL" 2>/dev/null
          echo "bytes(dec): $(dec11 "$CTL")   [0-1 srcFpsLimit | 2 enable | 3-6 float flow | 7 ? | 8 multiplier | 9-10 targetFps]"
          hx "$CTL" 32
          echo
        } >> "$W/control_changes.txt"
      fi
    fi
  done
}

grab_logs() { # $1 = dir ; copies the newest launcher log files and prints the key engine lines
  W="$1"
  for d in "$DATA"/*; do
    ls "$d"/files/usr/lib/libGameScope* >/dev/null 2>&1 || continue
    pkg=$(basename "$d"); LD="$ADATA/$pkg/files/logs"
    [ -d "$LD" ] || continue
    n=0
    for f in $(ls -t "$LD"/* 2>/dev/null | head -2); do
      n=$((n+1)); tail -n 800 "$f" > "$W/applog_${pkg}_$n.txt" 2>/dev/null
    done
  done
  cat "$W"/applog_*.txt 2>/dev/null | grep -a -i -E 'GSFG|gamescope|multiplier|interpol|requires|unsupported|Assert|vkCreateDevice' | tail -n 40
}

cpu_util() { # $1 = dir
  W="$1"; OUTL=""
  grep -E '^cpu[0-9]+ ' "$PROC/stat" > "$W/.cpu_now" 2>/dev/null || return
  while read -r n u ni s i io irq sirq st rest; do
    prev=$(grep "^$n " "$W/.cpu_prev" 2>/dev/null)
    if [ -n "$prev" ]; then
      set -- $prev
      busy=$(( (u-$2) + (ni-$3) + (s-$4) + (irq-$7) + (sirq-$8) + (${st:-0}-${9:-0}) ))
      idle=$(( (i-$5) + (io-$6) ))
      tot=$((busy+idle))
      [ "$tot" -gt 0 ] && OUTL="$OUTL $n:$((busy*100/tot))%"
    fi
  done < "$W/.cpu_now"
  cp "$W/.cpu_now" "$W/.cpu_prev"
  echo "cpu_util:$OUTL"
}

hw_sample() { # $1 = dir ; $2 = "full" to include top + thermal
  W="$1"
  {
    echo "## $(now)"
    for f in "$SYSFS/kernel/ged/hal/gpu_utilization" "$SYSFS/kernel/ged/hal/current_freqency"; do
      [ -r "$f" ] && echo "$(basename "$f"): $(head -c 160 "$f" 2>/dev/null | tr '\n' ' ')"
    done
    [ -r "$PROC/gpufreqv2/gpufreq_status" ] && head -n 10 "$PROC/gpufreqv2/gpufreq_status"
    for f in "$SYSFS"/class/devfreq/*/cur_freq; do [ -r "$f" ] && echo "$f: $(cat "$f" 2>/dev/null)"; done
    for f in "$SYSFS"/devices/system/cpu/cpufreq/policy*/scaling_cur_freq; do [ -r "$f" ] && echo "$(basename "$(dirname "$f")"): $(cat "$f" 2>/dev/null)"; done
    cpu_util "$W"
    if [ "$2" = full ]; then
      echo "-- thermal"; thermal_report | head -n 12
      echo "-- top threads"
      if have timeout; then timeout 5 top -b -n 1 -H -m 14 2>/dev/null | head -n 22; else top -b -n 1 -H -m 14 2>/dev/null | head -n 22; fi
    fi
  } >> "$W/hw.txt" 2>&1
}

worker() { # $1 seconds, $2 dir
  DUR="$1"; W="$2"
  END=$(( $(date +%s) + DUR ))
  UIDS=$(target_uids)
  echo "worker start $(now) uids=[$UIDS] dir=$W" > "$W/worker.log"
  SUM="$W/live_findings.txt"; : > "$SUM"
  LP=""; CP=""
  if have logcat; then
    logcat -c 2>/dev/null
    logcat -v threadtime > "$W/logcat_raw.txt" 2>/dev/null &
    LP=$!
    logcat -b crash -v threadtime > "$W/logcat_crash.txt" 2>/dev/null &
    CP=$!
  fi
  if have ps; then ps -A -Z 2>/dev/null | grep -i -E 'banner|xiaoji|gamehub|wine|box64|fex|pcengine|winemu' > "$W/ps_start.txt"; fi
  N=0
  while [ "$(date +%s)" -lt "$END" ] && [ ! -f "$OUT/.stop" ]; do
    capture_procs "$W"
    if [ $((N % 2)) -eq 0 ]; then
      if [ $((N % 8)) -eq 0 ]; then hw_sample "$W" full; else hw_sample "$W"; fi
    fi
    N=$((N+1))
    sleep 1
  done
  for p in $LP $CP; do kill "$p" 2>/dev/null; done
  if [ -f "$W/logcat_raw.txt" ]; then
    grep -i -E 'gamescope|GSFG|panvk|panfrost|adrenotools|BhGsfg|BhPerf|vulkan|AHardwareBuffer|dma.?buf|kbase|mali|winemu-xserver|x11vk|MESA' "$W/logcat_raw.txt" > "$W/logcat_filtered.txt" 2>/dev/null
    {
      echo "* X SERVER present path (output FPS ~= directPresents delta / seconds between heartbeats):"
      grep -a -E 'host window config|x11vk heartbeat' "$W/logcat_raw.txt" | sed -E 's/^(.{18}).*(x11vk heartbeat|host window config)/\1 \2/' | cut -c1-260 | tail -n 6 | sed 's/^/    /'
    } >> "$SUM"
    grep -i -E 'gamescope|GSFG' "$W/logcat_raw.txt" > "$W/logcat_gamescope.txt" 2>/dev/null
    tail -n 3000 "$W/logcat_raw.txt" > "$W/logcat_tail.txt" 2>/dev/null
    rm -f "$W/logcat_raw.txt"
  fi
  AL=$(grab_logs "$W")
  if [ -n "$AL" ]; then
    { echo "* LAUNCHER LOG (Android/data/<pkg>/files/logs) - key lines:"; echo "$AL" | sed 's/^/    /'; } >> "$SUM"
  fi
  if [ -f "$W/logcat_gamescope.txt" ]; then
    {
      echo "* ENGINE LOG (tag gamescope) - key lines:"
      grep -i -E 'GSFG|multiplier|adaptive|requires|disabled|Assert|Failed|unavailable|invalid' "$W/logcat_gamescope.txt" | sed 's/^/    /' | tail -n 40
    } >> "$SUM"
  fi
  echo "worker end $(now) iterations=$N" >> "$W/worker.log"
  PK=$(do_pack)
  echo "auto-packed: $PK" >> "$W/worker.log"
  rm -f "$OUT/.workerpid"
}

do_pack() {
  T="$OUT/gsfg_diag_$(date +%m%d_%H%M).tar.gz"
  L=""
  for f in report.txt summary.txt vkjson.json console.log static_live; do [ -e "$OUT/$f" ] && L="$L $f"; done
  for d in "$OUT"/watch_*; do [ -d "$d" ] && L="$L $(basename "$d")"; done
  ( cd "$OUT" && tar -czf "$T" $L 2>/dev/null )
  echo "$T"
}

watch_start() {
  DUR="${1:-600}"
  mkdir -p "$OUT"
  if [ -f "$OUT/.workerpid" ] && kill -0 "$(cat "$OUT/.workerpid" 2>/dev/null)" 2>/dev/null; then
    say "a capture is already running (pid $(cat "$OUT/.workerpid")) - not starting another"
    return
  fi
  # keep the newest 5 captures / archives only (auto-capture runs every session)
  ls -dt "$OUT"/watch_* 2>/dev/null | tail -n +6 | xargs rm -rf 2>/dev/null
  ls -t "$OUT"/*.tar.gz 2>/dev/null | tail -n +6 | xargs rm -f 2>/dev/null
  W="$OUT/watch_$(date +%m%d_%H%M%S)"
  mkdir -p "$W"
  rm -f "$OUT/.stop"
  RUNNER="$OUT/.gsfg_diag_run.sh"
  if [ -r "$SELF" ] && cat "$SELF" > "$RUNNER" 2>/dev/null; then
    if have setsid; then setsid nohup sh "$RUNNER" _worker "$DUR" "$W" >/dev/null 2>&1 &
    else nohup sh "$RUNNER" _worker "$DUR" "$W" >/dev/null 2>&1 &
    fi
  else
    ( trap '' HUP; worker "$DUR" "$W" ) >/dev/null 2>&1 &
  fi
  echo $! > "$OUT/.workerpid"
  say "capture started in background (pid $!) for ${DUR}s -> $W   (it packs itself when it ends)"
  say ">>> NOW: open the game (frame gen ON in the game's stock settings) and play 2-3 minutes."
  say "    Stop early: run this script again with 'stop'.  Result: $OUT/gsfg_diag_*.tar.gz"
}

quick_report() {
  echo "== QUICK STATUS $(date '+%H:%M:%S') =="
  found=0
  for pid in $(game_pids); do
    tr '\0' '\n' < "$PROC/$pid/environ" 2>/dev/null | grep -q -E '^(GAMESCOPE_|VK_ICD_FILENAMES=.*GameScope)' || continue
    grep -q libGameScope "$PROC/$pid/maps" 2>/dev/null || continue
    found=1
    echo "-- game pid $pid: $(tr '\0' ' ' < "$PROC/$pid/cmdline" 2>/dev/null | cut -c1-100)"
    grep -E 'libGameScope' "$PROC/$pid/maps" 2>/dev/null | head -2 | while read -r range perms off dev ino path; do
      h=$(sha256sum "$PROC/$pid/map_files/$range" 2>/dev/null | cut -d' ' -f1)
      if [ "$h" = "$EXPECT_SHA" ]; then echo "ENGINE: GSFG 1.1 (new) loaded: $path"
      else echo "ENGINE: NOT the new engine (sha $(echo "$h" | cut -c1-12)): $path"; fi
    done | sort -u
    drv=$(tr '\0' '\n' < "$PROC/$pid/environ" 2>/dev/null | sed -n 's/^GAMESCOPE_DRIVER_PATH=//p' | head -1)
    echo "DRIVER: ${drv:-system HAL (GAMESCOPE_DRIVER_PATH not set)}"
    ctl=$(tr '\0' '\n' < "$PROC/$pid/environ" 2>/dev/null | sed -n 's/^GAMESCOPE_CONTROL_PATH=//p' | head -1)
    if [ -n "$ctl" ] && [ -f "$ctl" ]; then echo "CTLHEX: $(od -A n -t x1 -v -N 11 "$ctl" 2>/dev/null | tr -s ' ' | sed 's/^ //')"; else echo "CTLHEX: (no control file)"; fi
  done
  [ "$found" = 1 ] || echo "NOGAME: no running game process with the GameScope engine (start the game, leave it running)"
  echo "-- X server present path (heartbeat = presents since the previous heartbeat)"
  if have logcat; then logcat -d 2>/dev/null | grep -a -E 'x11vk heartbeat|host window config' | tail -n 4 | cut -c1-250; fi
  if have logcat; then
    xt=$(logcat -d 2>/dev/null | grep -a -c 'pvkAllocateDescriptorSets')
    ts10=$(date -d "@$(( $(date +%s) - 10 ))" '+%m-%d %H:%M:%S.000' 2>/dev/null)
    if [ -n "$ts10" ]; then x10=$(logcat -d -t "$ts10" 2>/dev/null | grep -a -c 'pvkAllocateDescriptorSets'); else x10=-1; fi
    echo "XERR: total=$xt last10s=$x10  (X-server descriptor-set allocation failures; each one is a dropped/black frame)"
  fi
  for d in "$DATA"/*; do
    [ -d "$d/files/usr" ] || continue
    ls "$d"/files/usr/lib/libGameScope* >/dev/null 2>&1 || continue
    [ -f "$d/files/bh_gsfg/gsfg.properties" ] && echo "SETTINGS $(basename "$d"): $(grep -v '^#' "$d/files/bh_gsfg/gsfg.properties" | tr '\n' ' ')"
  done
}

# ───────────────────────────── entry ─────────────────────────────
mkdir -p "$OUT" 2>/dev/null
MODE="${1:-all}"
case "$MODE" in
  _worker) worker "$2" "$3" ;;
  watch)   watch_start "$2" ;;
  stop)    touch "$OUT/.stop"; say "stop requested (worker exits within ~2 s)" ;;
  pack)
    T=$(do_pack)
    say "packed: $T  ($(wc -c < "$T" 2>/dev/null) bytes) - send this one file" ;;
  quick)   UIDS=$(target_uids); quick_report ;;
  static|all|"")
    rm -f "$OUT/console.log"
    R="$OUT/report.txt"; SUM="$OUT/summary.txt"; : > "$SUM"
    say "$VER: collecting (about 20-60 s) ..."
    static_report > "$R" 2>&1
    say "full report : $R  ($(wc -c < "$R") bytes)"
    say "--------------- KEY FINDINGS ---------------"
    while read -r l; do say "$l"; done < "$SUM"
    say "--------------------------------------------"
    if [ "$MODE" != static ]; then watch_start 600; fi ;;
  *) echo "usage: sh $0 [all] | static | quick | watch [sec] | stop | pack" ;;
esac
