param(
    [string]$ApkPath = "",
    [switch]$RunAdbSmoke,
    [string]$DeviceSerial = ""
)

$ErrorActionPreference = "Stop"

$RepoRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($ApkPath)) {
    $ApkPath = Join-Path $RepoRoot "app\build\outputs\apk\debug\app-debug.apk"
}

Write-Host "=== ModLab Sandbox 16KB ELF Alignment & API 34+ Smoke Verification ===" -ForegroundColor Cyan
Write-Host "APK: $ApkPath"

if (-not (Test-Path $ApkPath)) {
    throw "APK not found at '$ApkPath'. Build it first via: .\gradlew.bat :app:assembleDebug"
}

$SdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$ReadElf = Get-ChildItem (Join-Path $SdkRoot "ndk") -Recurse -Filter "llvm-readelf.exe" -ErrorAction SilentlyContinue |
    Sort-Object FullName -Descending |
    Select-Object -First 1 -ExpandProperty FullName

if (-not $ReadElf) {
    throw "llvm-readelf.exe not found under '$SdkRoot\ndk'. Install Android NDK first."
}
Write-Host "llvm-readelf: $ReadElf"

$TempDir = Join-Path $env:TEMP ("modlab_16kb_check_" + [Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $TempDir | Out-Null

$FirstPartyLibs = @("libmodlab_io.so", "libmodlab_xposed.so")
$ForbiddenHostLibs = @("libbytehook.so", "libmodlab_guest_shadowhook_shim.so")
$ShimAssetEntryName = "assets/modlab_guest_shadowhook_shim.arm64.so"
$FirstPartyFailures = @()
$ForbiddenHostFound = @()
$ThirdPartyUnaligned = @()
$NonArm64Found = @()
$ShimAssetFound = $false
$ShimAssetAligned = $false
$ShimSonameOk = $false

try {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $Zip = [System.IO.Compression.ZipFile]::OpenRead($ApkPath)
    try {
        $SoEntries = $Zip.Entries | Where-Object { $_.FullName -like "lib/*.so" }
        foreach ($Entry in $SoEntries) {
            if (-not $Entry.FullName.StartsWith("lib/arm64-v8a/")) {
                $NonArm64Found += $Entry.FullName
                continue
            }
            if ($ForbiddenHostLibs -contains $Entry.Name) {
                $ForbiddenHostFound += $Entry.FullName
            }
            $OutPath = Join-Path $TempDir $Entry.Name
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($Entry, $OutPath, $true)
            $LoadLines = & $ReadElf -l $OutPath | Select-String "^\s*LOAD\s+"
            $AllAligned = $true
            $Aligns = @()
            foreach ($Line in $LoadLines) {
                $Tokens = ($Line.Line.Trim() -split "\s+")
                $AlignToken = $Tokens[-1]
                $Aligns += $AlignToken
                $AlignVal = [Convert]::ToInt64($AlignToken.Replace("0x", ""), 16)
                if ($AlignVal -lt 16384) {
                    $AllAligned = $false
                }
            }
            $StatusTag = if ($AllAligned) { "[16KB OK]" } else { "[4KB WARN]" }
            Write-Host ("  {0,-11} {1,-36} Align={2}" -f $StatusTag, $Entry.Name, ($Aligns -join ", "))
            if (-not $AllAligned) {
                if ($FirstPartyLibs -contains $Entry.Name) {
                    $FirstPartyFailures += $Entry.Name
                } else {
                    $ThirdPartyUnaligned += $Entry.Name
                }
            }
        }
        $ShimEntry = $Zip.Entries | Where-Object { $_.FullName -eq $ShimAssetEntryName } | Select-Object -First 1
        if ($ShimEntry) {
            $ShimAssetFound = $true
            $ShimPath = Join-Path $TempDir "modlab_guest_shadowhook_shim.arm64.so"
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($ShimEntry, $ShimPath, $true)
            $ShimLoadLines = & $ReadElf -l $ShimPath | Select-String "^\s*LOAD\s+"
            $ShimAllAligned = $true
            $ShimAligns = @()
            foreach ($Line in $ShimLoadLines) {
                $Tokens = ($Line.Line.Trim() -split "\s+")
                $AlignToken = $Tokens[-1]
                $ShimAligns += $AlignToken
                $AlignVal = [Convert]::ToInt64($AlignToken.Replace("0x", ""), 16)
                if ($AlignVal -lt 16384) {
                    $ShimAllAligned = $false
                }
            }
            $ShimAssetAligned = $ShimAllAligned
            $ShimDynLines = & $ReadElf -d $ShimPath | Select-String "SONAME"
            $ShimSonameOk = [bool]($ShimDynLines | Where-Object { $_.Line -match "\[libshadowhook\.so\]" })
            $ShimTag = if ($ShimAssetAligned -and $ShimSonameOk) { "[16KB OK]" } else { "[FAIL]" }
            Write-Host ("  {0,-11} {1,-36} Align={2} SONAME_OK={3}" -f $ShimTag, $ShimAssetEntryName, ($ShimAligns -join ", "), $ShimSonameOk)
        }
    } finally {
        $Zip.Dispose()
    }
} finally {
    if (Test-Path $TempDir) { Remove-Item -Recurse -Force $TempDir }
}

if ($NonArm64Found.Count -gt 0) {
    throw "Non-arm64-v8a native libraries detected (violates arm64-v8a-only redline): $($NonArm64Found -join ', ')"
}

if ($ForbiddenHostFound.Count -gt 0) {
    throw "Forbidden host native libraries detected in lib/: $($ForbiddenHostFound -join ', ')"
}

if ($FirstPartyFailures.Count -gt 0) {
    throw "First-party native libraries failed 16KB (0x4000) alignment check: $($FirstPartyFailures -join ', ')"
}

if (-not $ShimAssetFound) {
    throw "Missing required guest ShadowHook shim asset: $ShimAssetEntryName"
}

if (-not $ShimAssetAligned -or -not $ShimSonameOk) {
    throw "Guest ShadowHook shim failed check: aligned16k=$ShimAssetAligned sonameOk=$ShimSonameOk"
}

Write-Host "`nFirst-party native libraries + guest ShadowHook shim asset: ALL 16KB ALIGNED (0x4000), host lib/ clean." -ForegroundColor Green
if ($ThirdPartyUnaligned.Count -gt 0) {
    Write-Host "Notice - Third-party prebuilt libraries still at 4KB (0x1000): $($ThirdPartyUnaligned -join ', ')" -ForegroundColor Yellow
    Write-Host "  -> Prebuilt org.lsposed.lsplant:6.4 AARs ship 4KB liblsplant.so; upgrade NDK to r27+ and build LSPlant static target from source before 16KB hardware release." -ForegroundColor Yellow
}

$AdbArgs = if ([string]::IsNullOrWhiteSpace($DeviceSerial)) { "" } else { "-s $DeviceSerial " }
Write-Host "`n=== API 34+ Device / Emulator ADB Smoke Checklist ===" -ForegroundColor Cyan
Write-Host "1. Check device API level (>= 34) & page size:"
Write-Host "   adb ${AdbArgs}shell getprop ro.build.version.sdk && adb ${AdbArgs}shell getconf PAGE_SIZE"
Write-Host "2. Install debug APK:"
Write-Host "   adb ${AdbArgs}install -r `"$ApkPath`""
Write-Host "3. Clear logcat & launch ModLab host:"
Write-Host "   adb ${AdbArgs}logcat -c && adb ${AdbArgs}shell am start -n com.modlab.sandbox/.MainActivity"
Write-Host "4. Stream key engine bootstrap & Hook diagnostics:"
Write-Host "   adb ${AdbArgs}logcat -v time ModLabApplication:I ModLabNativeIo:I ModLabPltByteHook:I ModLabXposed:I ModLabElfResolver:I ModLabShadowHook:I GuestBootstrapper:I GuestSlotRuntime:I SandboxHostIpc:I ModLabGuestDemo:I ModLabXposedDemo:I *:S"

if ($RunAdbSmoke) {
    Write-Host "`nRunning automated ADB smoke install & launch..." -ForegroundColor Cyan
    $SdkVer = (& adb $AdbArgs.Split(" ", [StringSplitOptions]::RemoveEmptyEntries) shell getprop ro.build.version.sdk).Trim()
    Write-Host "Connected device API level: $SdkVer"
    if ([int]$SdkVer -lt 34) {
        throw "Connected device API level ($SdkVer) is below minSdk=34."
    }
    & adb $AdbArgs.Split(" ", [StringSplitOptions]::RemoveEmptyEntries) install -r $ApkPath
    & adb $AdbArgs.Split(" ", [StringSplitOptions]::RemoveEmptyEntries) logcat -c
    & adb $AdbArgs.Split(" ", [StringSplitOptions]::RemoveEmptyEntries) shell am start -n com.modlab.sandbox/.MainActivity
    Start-Sleep -Seconds 3
    & adb $AdbArgs.Split(" ", [StringSplitOptions]::RemoveEmptyEntries) logcat -d -v time ModLabApplication:I ModLabNativeIo:I ModLabPltByteHook:I ModLabXposed:I ModLabElfResolver:I ModLabShadowHook:I GuestBootstrapper:I GuestSlotRuntime:I SandboxHostIpc:I ModLabGuestDemo:I ModLabXposedDemo:I *:S
}
