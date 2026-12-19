<#
.SYNOPSIS
  Build, test, and package the CMF Navigator Rust watch application (.wp2app).
.DESCRIPTION
  1. Ensures watch/.sdk/cmf-watch-sdk is available.
  2. Runs host unit tests (protocol, formatting, Vietnamese font, UI framebuffer smoke tests).
  3. Generates the 96x96 app launcher icon (.wp2icon).
  4. Cross-compiles for thumbv7em-none-eabi (ARM Cortex-M4/M7).
  5. Extracts raw binary with llvm-objcopy and packs watch/target/cmf-navigator.wp2app.
#>
param(
    [switch]$SkipTests,
    [switch]$Sim,
    [switch]$NoBump
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$WatchDir = Join-Path $RepoRoot "watch"
$SdkDir   = Join-Path $WatchDir ".sdk\cmf-watch-sdk"
$TargetDir = Join-Path $WatchDir "target"

if (-not (Test-Path $SdkDir)) {
    Write-Host "Cloning fmctools/cmf-watch-sdk into $SdkDir..."
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $SdkDir) | Out-Null
    git clone --depth 1 https://github.com/fmctools/cmf-watch-sdk.git $SdkDir
    if ($LASTEXITCODE -ne 0) { throw "Failed to clone cmf-watch-sdk" }
}

New-Item -ItemType Directory -Force -Path $TargetDir | Out-Null

# 1. Host unit tests
if (-not $SkipTests) {
    Write-Host "`n=== 1. Running host unit tests ==="
    Push-Location $WatchDir
    try {
        cargo test --target x86_64-pc-windows-msvc -p cmf-navigator
        if ($LASTEXITCODE -ne 0) { throw "Unit tests failed" }
    } finally { Pop-Location }
}

# 2. Generate 96x96 navigation arrow PNG icon and convert to .wp2icon
$IconPng = Join-Path $TargetDir "cmf-navigator-icon.png"
$IconWp2 = Join-Path $TargetDir "cmf-navigator.wp2icon"
Write-Host "`n=== 2. Generating 96x96 .wp2icon ==="
python -c @"
import struct, zlib, math
w, h = 96, 96
rows = []
for y in range(h):
    row = bytearray([0])
    for x in range(w):
        dx, dy = x - 47.5, y - 47.5
        dist = math.hypot(dx, dy)
        if dist > 46.5:
            r, g, b, a = 0, 0, 0, 0
        else:
            # Flat Google Maps emerald circle (#188038) + crisp white navigation dart
            in_tri = (y >= 18 and y <= 76 and abs(dx) <= (y - 18) * 0.48)
            in_cut = (y > 58 and abs(dx) < (y - 58) * 1.45)
            if in_tri and not in_cut:
                if dx <= 0:
                    r, g, b, a = 255, 255, 255, 255
                else:
                    r, g, b, a = 232, 245, 233, 255
            else:
                r, g, b, a = 24, 128, 56, 255
            if dist > 45.2:
                a = max(0, min(255, int((46.5 - dist) / 1.3 * 255)))
        row.extend((r, g, b, a))
    rows.append(bytes(row))
def chunk(t, d):
    return struct.pack('>I', len(d)) + t + d + struct.pack('>I', zlib.crc32(t + d) & 0xffffffff)
png = b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 6, 0, 0, 0)) + chunk(b'IDAT', zlib.compress(b''.join(rows))) + chunk(b'IEND', b'')
open(r'$IconPng', 'wb').write(png)
"@
if ($LASTEXITCODE -ne 0) { throw "Failed to generate icon PNG" }

uv run --project $SdkDir python -m wp2apps.icon $IconPng $IconWp2
if ($LASTEXITCODE -ne 0) { throw "Failed to convert .wp2icon" }

$env:WP2_ICON = $IconWp2

if ($Sim) {
    Write-Host "`n=== Building & launching desktop simulator ==="
    Push-Location (Join-Path $SdkDir "sim")
    try {
        cargo build --release --target x86_64-pc-windows-msvc
        if ($LASTEXITCODE -ne 0) { throw "Sim build failed" }
    } finally { Pop-Location }

    $SimLibDir = Join-Path $SdkDir "sim\target\x86_64-pc-windows-msvc\release"
    $DllLib = Join-Path $SimLibDir "wp2_sim.dll.lib"
    $PlainLib = Join-Path $SimLibDir "wp2_sim.lib"
    if ((Test-Path $DllLib) -and (-not (Test-Path $PlainLib))) {
        Copy-Item $DllLib $PlainLib
    }
    $env:RUSTFLAGS = "--cfg wp2_sim -L native=$SimLibDir -l dylib=wp2_sim"
    $env:PATH = "$SimLibDir;$env:PATH"
    Push-Location $WatchDir
    try {
        cargo run --target x86_64-pc-windows-msvc -p cmf-navigator
    } finally { Pop-Location }
    return
}

# 3. Cross-compile for CMF Watch Pro 2 (thumbv7em-none-eabi)
Write-Host "`n=== 3. Cross-compiling for thumbv7em-none-eabi ==="
Push-Location $WatchDir
try {
    cargo build --release -p cmf-navigator
    if ($LASTEXITCODE -ne 0) { throw "ARM cross-compile failed" }
} finally { Pop-Location }

# 4. Extract raw binary via llvm-objcopy
$Sysroot = (rustc --print sysroot).Trim()
$Objcopy = Get-ChildItem -Path "$Sysroot\lib\rustlib\x86_64-pc-windows-msvc\bin" -Filter "llvm-objcopy*" | Select-Object -First 1 -ExpandProperty FullName
if (-not $Objcopy) { throw "llvm-objcopy not found. Run: rustup component add llvm-tools" }

$ElfPath = Join-Path $TargetDir "thumbv7em-none-eabi\release\cmf-navigator"
$BinPath = Join-Path $TargetDir "cmf-navigator.bin"
$Wp2Path = Join-Path $TargetDir "cmf-navigator.wp2app"

Write-Host "`n=== 4. Extracting raw binary ==="
& $Objcopy -O binary --set-section-flags .data=alloc,load,contents $ElfPath $BinPath
if ($LASTEXITCODE -ne 0) { throw "llvm-objcopy failed" }
$BinSize = (Get-Item $BinPath).Length
Write-Host "Raw binary size: $BinSize / 131072 bytes ($([math]::Round($BinSize / 1310.72, 1))% of 128 KiB limit)"

# 5. Auto-bump patch version in Cargo.toml & pack .wp2app
$CargoToml = Join-Path $WatchDir "cmf-navigator\Cargo.toml"
$TomlText = Get-Content -Path $CargoToml -Raw
if ($TomlText -match 'version\s*=\s*"(\d+)\.(\d+)\.(\d+)"') {
    $Major = [int]$Matches[1]
    $Minor = [int]$Matches[2]
    $Patch = [int]$Matches[3]
    if (-not $NoBump) {
        $Patch += 1
        $NewVerStr = "$Major.$Minor.$Patch"
        $TomlText = [regex]::Replace($TomlText, 'version\s*=\s*"\d+\.\d+\.\d+"', "version = `"$NewVerStr`"", 1)
        Set-Content -Path $CargoToml -Value $TomlText -NoNewline
    } else {
        $NewVerStr = "$Major.$Minor.$Patch"
    }
    $PackedVer = ($Major -shl 20) -bor ($Minor -shl 10) -bor $Patch
} else {
    throw "Could not parse version from $CargoToml"
}

Write-Host "`n=== 5. Packing cmf-navigator.wp2app (Navigation) v$NewVerStr (packed=$PackedVer) ==="
if (Test-Path $Wp2Path) { Remove-Item $Wp2Path -Force }
uv run --project $SdkDir wp2apps pack $BinPath --elf $ElfPath --name Navigation --version $PackedVer --output $Wp2Path
if ($LASTEXITCODE -ne 0) { throw "wp2apps pack failed" }

Write-Host "`n=== Package Verification ==="
uv run --project $SdkDir wp2apps info $Wp2Path
Write-Host "`nOutput: $Wp2Path"
