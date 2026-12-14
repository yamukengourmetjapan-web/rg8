param([Parameter(Mandatory=$true)][string]$ZigExe)
$ErrorActionPreference='Stop'
$projectRoot=(Resolve-Path (Join-Path $PSScriptRoot '../../../../../..')).Path
$cpp=(Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$destination=Join-Path $projectRoot 'work/gnss-rtklib-20261114/native'
New-Item -ItemType Directory -Path $destination -Force | Out-Null
@{passed=$false;status='running';deviceTestsRun=$false;fieldAccuracyValidated=$false} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $destination 'native-results.json')
$sources=@((Join-Path $PSScriptRoot 'test_native.c'),(Join-Path $cpp 'rg8_gnss.c'))
$sources+=@(Get-ChildItem (Join-Path $cpp 'rtklib') -Filter '*.c' | Where-Object Name -NE 'rcvraw.c' | ForEach-Object FullName)
# COFF resolves missing unused receiver dispatch symbols before garbage collection.
# Keep the exact upstream decoder prefix; omit only the unused raw receiver I/O tail.
$decoder=[IO.File]::ReadAllText((Join-Path $cpp 'rtklib/rcvraw.c'))
$cut=$decoder.IndexOf('/* initialize receiver raw data control')
if($cut -lt 0){throw 'Unexpected upstream decoder layout'}
$decoderPath=Join-Path $destination 'rcvraw_decode_only.c'
[IO.File]::WriteAllText($decoderPath,$decoder.Substring(0,$cut))
$sources+=$decoderPath
$executable=Join-Path $destination 'test_native_zig.exe'
& $ZigExe cc -target x86_64-windows-gnu -std=c17 -O2 -UNDEBUG -DWIN32 -DRG8_TEST_DIAGNOSTIC -ffunction-sections -fdata-sections ('-I'+(Join-Path $cpp 'rtklib')) $sources '-Wl,--gc-sections' -lwinmm -lws2_32 -o $executable
if($LASTEXITCODE -ne 0){throw 'Native test compilation failed'}
Push-Location $projectRoot
try {
    $raw=@(& $executable 2>&1)
    $testExit=$LASTEXITCODE
    $raw | Set-Content -LiteralPath (Join-Path $destination 'native-results.log')
    $raw | Write-Output
    if($testExit -ne 0){throw 'Native integration regression failed'}
    $text=$raw -join "`n"
    $metric=[regex]::Match($text,'lat=([-0-9.]+) lon=([-0-9.]+) h=([-0-9.]+), error-to-header=([0-9.]+)m, Hsigma=([0-9.]+) Usigma=([0-9.]+) ns=([0-9.]+)')
    if(!$metric.Success){throw 'Missing replay metrics'}
    $result=@{
        passed=$true; testedCompiler=(& $ZigExe version); compiler='Zig Clang, x86_64-windows-gnu -O2';
        upstreamCommit='755e6379ae600e71980b6b20d846d6d35ca8a1aa';
        adapterSha256=(Get-FileHash -LiteralPath (Join-Path $cpp 'rg8_gnss.c') -Algorithm SHA256).Hash.ToLower();
        decoder='Real recorded PRN18 GPS LNAV repacked to Android word slots; parity checked by Android caller';
        replay=@{latitude=[double]$metric.Groups[1].Value;longitude=[double]$metric.Groups[2].Value;ellipsoidMeters=[double]$metric.Groups[3].Value;errorToRinexApproxPositionMeters=[double]$metric.Groups[4].Value;horizontalFormalSigmaMeters=[double]$metric.Groups[5].Value;verticalFormalSigmaMeters=[double]$metric.Groups[6].Value;usedSatellites=[int]$metric.Groups[7].Value};
        guards=@('out-of-order and mismatched navigation','invalid message size and ID','missing/stale/unhealthy ephemeris','insufficient/duplicate satellites','cold start vs seed','1024-week era recovery','large residual rejection','geoid golden/boundary/invalid inputs');
        rawLog='work/gnss-rtklib-20261114/native/native-results.log';
        deviceTestsRun=$false; fieldAccuracyValidated=$false
    }
    $result | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $destination 'native-results.json')
} finally { Pop-Location }
