$ErrorActionPreference = 'Stop'
Push-Location $PSScriptRoot
try {
    $sources = @(Get-ChildItem -LiteralPath 'src/main/java/com/example/bank','zengin' -Filter '*.java' -File | ForEach-Object { $_.FullName })
    & javac --release 17 -encoding UTF-8 -d .build @sources
    if ($LASTEXITCODE -ne 0) { throw 'Java compilation failed' }

    $dataDir = if ($env:BANK_DATA_DIR) { $env:BANK_DATA_DIR } else { 'data' }
    $bankDbDir = Join-Path $dataDir 'zengin'
    $javaArgs = @('-cp', '.build', 'BankStartup')
    if ((Test-Path -LiteralPath $bankDbDir -PathType Container) -and
        (Get-ChildItem -LiteralPath $bankDbDir -Filter '*.db' -File | Where-Object Name -Match '^[0-9]{4}\.db$' | Select-Object -First 1)) {
        $sqliteVersion = '3.53.4.0'
        $sqliteName = "sqlite-jdbc-$sqliteVersion.jar"
        $sqliteJar = Join-Path '.deps' $sqliteName
        $sqliteSha256 = 'BCB1F51E36F940867E83342F9EFBF5968AC44A6BEF4D397BB4AF7B17B45CD2FB'
        if (!(Test-Path -LiteralPath $sqliteJar -PathType Leaf)) {
            New-Item -ItemType Directory -Path '.deps' -Force | Out-Null
            $download = Join-Path '.deps' "$sqliteName.$PID.part"
            try {
                Invoke-WebRequest -UseBasicParsing -TimeoutSec 60 -Uri "https://repo.maven.apache.org/maven2/org/xerial/sqlite-jdbc/$sqliteVersion/$sqliteName" -OutFile $download
                if ((Get-FileHash -LiteralPath $download -Algorithm SHA256).Hash -ne $sqliteSha256) {
                    throw 'Downloaded SQLite JDBC checksum mismatch'
                }
                Move-Item -LiteralPath $download -Destination $sqliteJar -Force
            } finally {
                if (Test-Path -LiteralPath $download) { Remove-Item -LiteralPath $download }
            }
        }
        if ((Get-FileHash -LiteralPath $sqliteJar -Algorithm SHA256).Hash -ne $sqliteSha256) {
            throw 'Cached SQLite JDBC checksum mismatch'
        }
        $javaArgs = @('--enable-native-access=ALL-UNNAMED', '-cp', ".build;$sqliteJar", 'BankStartup')
    }
    & java @javaArgs
    if ($LASTEXITCODE -ne 0) { throw 'Java API stopped with an error' }
} finally { Pop-Location }
