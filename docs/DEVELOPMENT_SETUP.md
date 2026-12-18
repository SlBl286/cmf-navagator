# Development Setup, Build & Watch Installation Guide

Every command in this guide has been verified on Windows (PowerShell 5.1) with Rust `1.100.1` and `uv`.

---

## 1. Prerequisites

### Watch Application (Rust `.wp2app`)
1. **Git** (`git --version`)
2. **Python 3.12+** and **`uv`** (`uv --version`) — used to run `cmf-watch-sdk`'s `wp2apps` icon/packager/BLE installer CLI.
3. **Rust toolchain + ARM Cortex-M target + LLVM tools:**
   ```powershell
   rustup toolchain install stable --profile minimal --target thumbv7em-none-eabi --component llvm-tools
   rustup default stable
   ```

### Android Companion (Phase 3)
- Android Studio (with JDK 17, Android SDK 36, `minSdk 31`, `adb`).

---

## 2. Building & Testing the CMF Navigator Watch App

The helper script [scripts/build-watch.ps1](file:///e:/Code/cmf-navagator/scripts/build-watch.ps1) automates SDK setup, host unit tests, icon generation, ARM cross-compilation, `llvm-objcopy`, and `.wp2app` packaging:

```powershell
# Full pipeline: unit tests + icon + ARM release build + .wp2app pack & verify
.\scripts\build-watch.ps1
```

Output artifact: `watch/target/cmf-navigator.wp2app` (verified at **48,352 bytes**, 36.9% of the 128 KiB limit).

### Manual Commands (Step-by-Step)
If you prefer running each step directly:

```powershell
# 1. Clone FMC Watch SDK into watch/.sdk/cmf-watch-sdk (gitignored)
git clone --depth 1 https://github.com/fmctools/cmf-watch-sdk.git watch\.sdk\cmf-watch-sdk

# 2. Run host unit tests (protocol, Vietnamese font, UI framebuffer smoke tests)
cd watch
cargo test --target x86_64-pc-windows-msvc -p cmf-navigator

# 3. Convert 96x96 PNG icon to .wp2icon
uv run --project .sdk\cmf-watch-sdk python -m wp2apps.icon target\cmf-navigator-icon.png target\cmf-navigator.wp2icon

# 4. Cross-compile for CMF Watch Pro 2 (ARM Cortex-M4/M7 soft-float)
$env:WP2_ICON = "$PWD\target\cmf-navigator.wp2icon"
cargo build --release -p cmf-navigator

# 5. Extract raw binary image (bakes .bss zeros as required by wp2-loader)
$sysroot = (rustc --print sysroot).Trim()
& "$sysroot\lib\rustlib\x86_64-pc-windows-msvc\bin\llvm-objcopy.exe" `
    -O binary --set-section-flags .data=alloc,load,contents `
    target\thumbv7em-none-eabi\release\cmf-navigator `
    target\cmf-navigator.bin

# 6. Pack & verify .wp2app (version 0.1.0 = (0 << 20) | (1 << 10) | 0 = 1024)
uv run --project .sdk\cmf-watch-sdk wp2apps pack target\cmf-navigator.bin `
    --elf target\thumbv7em-none-eabi\release\cmf-navigator `
    --name cmf-navigator --version 1024 --output target\cmf-navigator.wp2app

uv run --project .sdk\cmf-watch-sdk wp2apps info target\cmf-navigator.wp2app
```

---

## 3. Running in the Desktop Simulator (Windows / Linux / macOS)

Canvas apps (including `cmf-navigator`) run natively in `cmf-watch-sdk`'s desktop simulator without requiring QEMU or a watch NOR dump:

```powershell
.\scripts\build-watch.ps1 -Sim
```

Controls in the simulator:
- **Click screen:** Cycle through the 5 Hanoi mock navigation steps (with Vietnamese street names).
- **Mouse wheel / Crown:** Switch between **Turn-by-Turn**, **Overview**, and **Connection Status** screens.
- **Button / Esc:** Exit app cleanly.

*(For full QEMU firmware emulation on Windows using `cmf-watch-utils`, MSYS2 `qemu-system-arm`, and Android `netsimd`, refer to `watch/.sdk/cmf-watch-sdk/docs/emulator-windows.md`.)*

---

## 4. Installing `.wp2app` on a Physical CMF Watch Pro 2

### Firmware Prerequisites
- **Hardware:** CMF Watch Pro 2 (`JX402`).
- **Base Firmware:** Stock **`1.0.0.73`** with the FMC **App Stub** (`wp2-stub`, ABI `1.3`) and **App Loader** (`loader.wp2app` in slot `0xFF`) already installed.
- **Safety Note:** CMF Navigator does **not** patch stock firmware or perform OTA flashing.

### Method A: Command Line over BLE (`wp2apps`)
```powershell
# 1. Scan for your watch's BLE address
uv run --project watch\.sdk\cmf-watch-sdk wp2apps scan

# 2. Install cmf-navigator.wp2app into a free app slot (0..15)
uv run --project watch\.sdk\cmf-watch-sdk wp2apps install watch\target\cmf-navigator.wp2app --address <WATCH_BLE_ADDRESS>

# 3. Verify installed apps
uv run --project watch\.sdk\cmf-watch-sdk wp2apps list --address <WATCH_BLE_ADDRESS>
```

### Method B: FMC Web Store Developer Panel (Web Bluetooth)
1. Open the FMC web app (`fmc.tools`) in Chrome/Edge on desktop or Android.
2. Connect to your CMF Watch Pro 2 over Web Bluetooth.
3. Open the **Developer** panel and select `watch/target/cmf-navigator.wp2app` from disk to install directly to the watch.
