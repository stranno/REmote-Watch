#requires -Version 5.0
# Read-only ADB diagnostics. Collect only Bluetooth module code and build metadata.
param(
    [string]$Watch = (Read-Host 'IP:puerto del Galaxy Watch7'),
    [string]$Destination = 'D:\'
)
$ErrorActionPreference = 'Stop'
if ([string]::IsNullOrWhiteSpace($Watch)) { throw 'Falta el identificador ADB.' }
$Watch = $Watch.Trim()
$state = & adb -s $Watch get-state
if ($LASTEXITCODE -ne 0 -or $state -ne 'device') { throw 'Conecta el reloj por ADB antes de continuar.' }
Add-Type -AssemblyName System.IO.Compression.FileSystem
$work = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $work
$report = Join-Path $work 'report.txt'
$archive = Join-Path $Destination ('Watch7-Bluetooth-' + (Get-Date -Format 'yyyyMMdd-HHmmss') + '.zip')
try {
    foreach ($key in 'ro.product.model','ro.build.version.sdk','ro.build.version.release','ro.build.version.oneui','ro.build.PDA','ro.build.version.incremental') {
        $value = & adb -s $Watch shell getprop $key
        "$key=$value" | Add-Content -Encoding UTF8 $report
    }
    $boot = & adb -s $Watch shell printenv BOOTCLASSPATH
    $jars = @(($boot -join ':') -split ':' | Where-Object { $_ -match '(bluetooth|/btservices/|/com\.android\.bt/)' })
    $jars += @(& adb -s $Watch shell 'ls /apex/com.android.bt*/javalib/*.jar /system/framework/*bluetooth*.jar /system_ext/framework/*bluetooth*.jar 2>/dev/null')
    $apk = @(& adb -s $Watch shell pm path com.android.bluetooth | ForEach-Object { $_ -replace '^package:', '' })
    $modules = @(($jars + $apk) | ForEach-Object { "$_".Trim() } | Where-Object {
        $_ -match '^/(apex|system|system_ext|product|vendor|data/app)/[a-zA-Z0-9._+/=~-]+\.(jar|apk)$' -and
        $_ -notmatch '(^|/)\.\.(/|$)|/split_[^/]+\.apk$'
    } | Select-Object -Unique)
    $count = 0
    foreach ($remote in $modules) {
        $count++
        "module$count=$remote" | Add-Content -Encoding UTF8 $report
        $local = Join-Path $work "module$count.bin"
        & adb -s $Watch pull $remote $local | Out-Host
        if ($LASTEXITCODE -ne 0) { "pull failed" | Add-Content -Encoding UTF8 $report; continue }
        try {
            $inputZip = [IO.Compression.ZipFile]::OpenRead($local)
            try {
                foreach ($entry in $inputZip.Entries) {
                    if ($entry.FullName -cnotmatch '^classes[0-9]*\.dex$') { continue }
                    $name = "module$count-" + $entry.FullName
                    [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, (Join-Path $work $name))
                    "$name $($entry.Length) bytes" | Add-Content -Encoding UTF8 $report
                }
            } finally { $inputZip.Dispose() }
        } catch { "DEX unavailable" | Add-Content -Encoding UTF8 $report }
    }
    if ($count -eq 0) { 'No Bluetooth modules located' | Add-Content -Encoding UTF8 $report }
    $outputZip = [IO.Compression.ZipFile]::Open($archive, [IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($file in Get-ChildItem -LiteralPath $work -File) {
            if ($file.Extension -in '.dex','.txt') {
                $null = [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($outputZip, $file.FullName, $file.Name)
            }
        }
    } finally { $outputZip.Dispose() }
    Get-Content -LiteralPath $report
    if ((Get-Item -LiteralPath $archive).Length -gt 31MB) {
        $part = 0
        $buffer = New-Object byte[] (24MB)
        $stream = [IO.File]::OpenRead($archive)
        try {
            while (($length = $stream.Read($buffer, 0, $buffer.Length)) -gt 0) {
                $part++
                $path = "$archive.part$part"
                $out = [IO.File]::Open($path, [IO.FileMode]::CreateNew)
                try { $out.Write($buffer, 0, $length) } finally { $out.Dispose() }
                Write-Host "Enviar $path"
            }
        } finally { $stream.Dispose() }
    } else { Write-Host "Enviar $archive" }
} finally {
    # Only the per-run temporary directory on this PC.
    Remove-Item -LiteralPath $work -Recurse -Force
}
